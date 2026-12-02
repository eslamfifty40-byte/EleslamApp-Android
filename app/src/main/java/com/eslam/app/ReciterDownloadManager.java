package com.eslam.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// تنزيل تلاوات القراء للاستماع دون إنترنت: يُنزّل سور القارئ/الرواية مرة واحدة
// إلى مساحة التطبيق الخاصة (getExternalFilesDir — لا تظهر في مجلد التنزيلات العام
// وتبقى بعد تحديث التطبيق)، ملفًا ملفًا، مع استكمال تلقائي من آخر نقطة عند أي انقطاع:
// كل سورة تُكتب إلى ‎.part ثم تُعاد تسميتها عند اكتمالها، والحالة كلها مستنتجة من القرص.
public class ReciterDownloadManager {

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final Map<String, DlState> RUNNING = new ConcurrentHashMap<>();
    private static final Set<String> CANCELLED = ConcurrentHashMap.newKeySet();

    static class DlState {
        volatile boolean running = false;
        volatile int current = 0;          // رقم السورة الجاري تنزيلها
        volatile long currentBytes = 0;    // بايتات الملف الحالي (تشمل المستكمل)
        volatile long currentTotal = -1;   // الحجم الكلي للملف الحالي إن عُرف
        volatile String error = null;
    }

    static File root(Context ctx) {
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        File dir = new File(base, "reciters");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    static String sanitizeKey(String key) {
        if (key == null) return "k_unknown";
        String k = key.replaceAll("[^A-Za-z0-9_-]", "_");
        return k.length() > 64 ? k.substring(0, 64) : k;
    }

    private static File dirFor(Context ctx, String key) {
        return new File(root(ctx), sanitizeKey(key));
    }

    private static Set<Integer> expectedSet(String surahListCsv) {
        Set<Integer> set = new HashSet<>();
        if (surahListCsv != null && !surahListCsv.trim().isEmpty()) {
            for (String s : surahListCsv.split(",")) {
                try {
                    int n = Integer.parseInt(s.trim());
                    if (n >= 1 && n <= 114) set.add(n);
                } catch (Exception ignored) { }
            }
        }
        if (set.isEmpty()) for (int i = 1; i <= 114; i++) set.add(i);
        return set;
    }

    public static void start(Context ctx, String key, String baseUrl, String name, String surahListCsv) {
        final Context app = ctx.getApplicationContext();
        final String k = sanitizeKey(key);
        if (RUNNING.containsKey(k) && RUNNING.get(k).running) return;
        CANCELLED.remove(k);
        DlState st = new DlState();
        st.running = true;
        RUNNING.put(k, st);
        final String base = baseUrl.endsWith("/") ? baseUrl : baseUrl + "/";
        EXEC.execute(() -> {
            try {
                File dir = dirFor(app, k);
                if (!dir.exists()) dir.mkdirs();
                // بيانات وصفية تُستخدم لعرض «محمّل ✓» وربط الرابط المحلي بالقارئ
                try {
                    JSONObject meta = new JSONObject();
                    meta.put("key", k);
                    meta.put("base", base);
                    meta.put("name", name == null ? "" : name);
                    meta.put("surahList", surahListCsv == null ? "" : surahListCsv);
                    FileOutputStream mf = new FileOutputStream(new File(dir, "meta.json"));
                    mf.write(meta.toString().getBytes("UTF-8"));
                    mf.close();
                } catch (Exception ignored) { }
                Set<Integer> expected = expectedSet(surahListCsv);
                for (int n = 1; n <= 114; n++) {
                    if (CANCELLED.contains(k)) break;
                    if (!expected.contains(n)) continue;
                    File target = new File(dir, String.format(java.util.Locale.US, "%03d.mp3", n));
                    if (target.exists() && target.length() > 0) continue;
                    st.current = n;
                    boolean ok = downloadOne(base + String.format(java.util.Locale.US, "%03d.mp3", n), target, st, k);
                    if (!ok) {
                        if (!CANCELLED.contains(k) && st.error == null) st.error = "تعذر تنزيل سورة " + n;
                        break;
                    }
                }
            } catch (Exception e) {
                st.error = "خطأ أثناء التنزيل";
            } finally {
                st.running = false;
                RUNNING.remove(k);
                CANCELLED.remove(k);
            }
        });
    }

    private static boolean downloadOne(String urlStr, File target, DlState st, String key) {
        File part = new File(target.getParentFile(), target.getName() + ".part");
        HttpURLConnection conn = null;
        try {
            long have = part.exists() ? part.length() : 0;
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) EleslamApp");
            if (have > 0) conn.setRequestProperty("Range", "bytes=" + have + "-");
            int code = conn.getResponseCode();
            boolean append = false;
            if (code == HttpURLConnection.HTTP_PARTIAL) {
                append = true;
            } else if (code == HttpURLConnection.HTTP_OK) {
                have = 0; // الخادم تجاهل الاستكمال: نبدأ الملف من جديد
            } else {
                st.error = "الخادم ردّ بـ " + code;
                return false;
            }
            long len = conn.getContentLength();
            st.currentTotal = len >= 0 ? len + have : -1;
            st.currentBytes = have;
            InputStream in = conn.getInputStream();
            FileOutputStream out = new FileOutputStream(part, append);
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) {
                if (CANCELLED.contains(key)) {
                    out.close();
                    in.close();
                    return false;
                }
                out.write(buf, 0, r);
                st.currentBytes += r;
            }
            out.close();
            in.close();
            if (st.currentTotal > 0 && part.length() != st.currentTotal) {
                // ملف ناقص رغم انتهاء البث: نبقي ‎.part ليُستكمل لاحقًا
                st.error = "انقطع تنزيل سورة";
                return false;
            }
            if (!part.renameTo(target)) {
                st.error = "تعذر حفظ سورة";
                return false;
            }
            st.currentBytes = 0;
            st.currentTotal = -1;
            return true;
        } catch (Exception e) {
            // يبقى ‎.part على القرص: المحاولة التالية تستكمل منه
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static void cancel(String key) {
        CANCELLED.add(sanitizeKey(key));
    }

    public static void delete(Context ctx, String key) {
        cancel(key);
        File dir = dirFor(ctx, key);
        deleteRec(dir);
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    // الحالة مستنتجة من القرص + حالة التشغيل في الذاكرة
    public static String stateJson(Context ctx, String key) {
        String k = sanitizeKey(key);
        JSONObject o = new JSONObject();
        try {
            File dir = dirFor(ctx, k);
            Set<Integer> expected = expectedSet(readMetaSurahList(dir));
            int files = 0;
            long bytes = 0;
            if (dir.exists()) {
                for (int n : expected) {
                    File f = new File(dir, String.format(java.util.Locale.US, "%03d.mp3", n));
                    if (f.exists()) { files++; bytes += f.length(); }
                }
                File[] parts = dir.listFiles((d, name) -> name.endsWith(".part"));
                if (parts != null) for (File p : parts) bytes += p.length();
            }
            DlState st = RUNNING.get(k);
            boolean running = st != null && st.running;
            o.put("key", k);
            o.put("files", files);
            o.put("total", expected.size());
            o.put("bytes", bytes);
            o.put("running", running);
            if (running) {
                o.put("current", st.current);
                o.put("currentBytes", st.currentBytes);
                o.put("currentTotal", st.currentTotal);
                double frac = files + (st.currentTotal > 0 ? Math.min(1.0, (double) st.currentBytes / st.currentTotal) : 0);
                o.put("percent", Math.floor(frac / Math.max(1, expected.size()) * 1000) / 10.0);
            } else {
                o.put("percent", expected.isEmpty() ? 0 : Math.floor(files * 1000.0 / expected.size()) / 10.0);
            }
            if (st != null && st.error != null) o.put("error", st.error);
            o.put("state", running ? "downloading" : (files >= expected.size() && expected.size() > 0 ? "done" : (files > 0 ? "partial" : "none")));
        } catch (Exception ignored) { }
        return o.toString();
    }

    private static String readMetaSurahList(File dir) {
        try {
            File m = new File(dir, "meta.json");
            if (!m.exists()) return "";
            byte[] data = new byte[(int) m.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(m);
            int off = 0;
            while (off < data.length) {
                int r = in.read(data, off, data.length - off);
                if (r < 0) break;
                off += r;
            }
            in.close();
            return new JSONObject(new String(data, "UTF-8")).optString("surahList", "");
        } catch (Exception e) {
            return "";
        }
    }

    // كل القراء المكتمل تنزيلهم — لربط روابطهم بالملفات المحلية في المشغّل
    public static String downloadedJson(Context ctx) {
        JSONArray arr = new JSONArray();
        try {
            File rootDir = root(ctx);
            File[] dirs = rootDir.listFiles();
            if (dirs != null) {
                for (File d : dirs) {
                    if (!d.isDirectory()) continue;
                    File m = new File(d, "meta.json");
                    if (!m.exists()) continue;
                    try {
                        byte[] data = new byte[(int) m.length()];
                        java.io.FileInputStream in = new java.io.FileInputStream(m);
                        int off = 0;
                        while (off < data.length) {
                            int r = in.read(data, off, data.length - off);
                            if (r < 0) break;
                            off += r;
                        }
                        in.close();
                        JSONObject meta = new JSONObject(new String(data, "UTF-8"));
                        Set<Integer> expected = expectedSet(meta.optString("surahList", ""));
                        boolean complete = expected.size() > 0;
                        for (int n : expected) {
                            if (!new File(d, String.format(java.util.Locale.US, "%03d.mp3", n)).exists()) { complete = false; break; }
                        }
                        if (complete) arr.put(meta);
                    } catch (Exception ignored) { }
                }
            }
        } catch (Exception ignored) { }
        return arr.toString();
    }
}
