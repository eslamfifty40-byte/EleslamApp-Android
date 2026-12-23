package com.eslam.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * تحديث التطبيق من داخله:
 * عند فتح التطبيق يفحص أحدث إصدار منشور على GitHub Releases لنفس المشروع.
 * إن وُجد إصدار أحدث تظهر نافذة داخل التطبيق، وعند الموافقة يُنزَّل ملف الـ APK
 * داخل التطبيق مع شريط تقدّم حتى 100%، ثم تُفتح شاشة تثبيت أندرويد مباشرة.
 * عند غياب الإنترنت أو عدم وجود تحديث لا يظهر أي شيء ولا أي خطأ.
 * (هذه هي اللحظة الوحيدة التي يحتاج فيها التطبيق للإنترنت؛ كل المحتوى محلي.)
 */
public class AppUpdater {

    private static final String LATEST_URL =
            "https://api.github.com/repos/eslamfifty40-byte/EleslamApp-Android/releases/latest";
    private static final String APK_NAME = "Eleslam.apk";

    private final Activity activity;
    private boolean checked = false;
    private boolean dialogShown = false;
    private File pendingApk = null;
    private boolean settingsOpenedForPending = false;

    public AppUpdater(Activity activity) {
        this.activity = activity;
    }

    public void checkOnLaunch() {
        if (checked) return;
        checked = true;
        new Thread(this::checkLatest, "eslam-update-check").start();
    }

    private void checkLatest() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(LATEST_URL).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "EleslamApp-Updater");
            c.setRequestProperty("Accept", "application/vnd.github+json");
            if (c.getResponseCode() != HttpURLConnection.HTTP_OK) return;
            String body = readAll(c.getInputStream());
            JSONObject j = new JSONObject(body);
            String newVersion = versionFromTag(j.optString("tag_name", ""));
            if (newVersion.isEmpty()) return;
            String apkUrl = null;
            JSONArray assets = j.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    if (APK_NAME.equals(a.optString("name"))) {
                        apkUrl = a.optString("browser_download_url");
                        break;
                    }
                }
            }
            if (apkUrl == null || apkUrl.isEmpty()) return;
            if (compareVersions(newVersion, currentVersionName()) <= 0) return;
            final String url = apkUrl;
            final String ver = newVersion;
            activity.runOnUiThread(() -> promptUpdate(ver, url));
        } catch (Exception ignored) {
            // لا إنترنت أو أي فشل: يفتح التطبيق طبيعيًا دون إظهار أي خطأ.
        }
    }

    private void promptUpdate(String newVersion, String apkUrl) {
        if (dialogShown || activity.isFinishing()) return;
        dialogShown = true;
        new AlertDialog.Builder(activity)
                .setTitle("يوجد تحديث جديد")
                .setMessage("يتوفر إصدار جديد من تطبيق الإسلام (" + newVersion + ").\n"
                        + "اضغط «تحديث الآن» وسيتم تنزيل التحديث داخل التطبيق ثم تثبيته مباشرة.")
                .setPositiveButton("تحديث الآن", (d, w) -> downloadApk(newVersion, apkUrl))
                .setNegativeButton("لاحقًا", null)
                .show();
    }

    private void downloadApk(String newVersion, String apkUrl) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, pad / 2);
        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        TextView label = new TextView(activity);
        label.setText("0%\nتقدر تقفل الشاشة أو تخرج من التطبيق، التحميل هيكمل في الخلفية، ولو قطع هيستأنف من حيث وقف.");
        label.setPadding(0, pad / 2, 0, 0);
        box.addView(bar);
        box.addView(label);
        AlertDialog dlg = new AlertDialog.Builder(activity)
                .setTitle("جارٍ تحميل التحديث...")
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("إخفاء (التحميل يكمل)", null)
                .create();
        dlg.show();

        UpdateDownloadService.setListener(new UpdateDownloadService.Listener() {
            @Override public void onProgress(int pct, long done, long total) {
                activity.runOnUiThread(() -> {
                    if (!dlg.isShowing()) return;
                    bar.setProgress(pct);
                    String size = total > 0
                            ? " (" + (done / 1048576) + " من " + (total / 1048576) + " ميجا)" : "";
                    label.setText(pct + "%" + size
                            + "\nتقدر تقفل الشاشة أو تخرج من التطبيق، التحميل هيكمل في الخلفية، ولو قطع هيستأنف من حيث وقف.");
                });
            }
            @Override public void onDone(File apk) {
                UpdateDownloadService.setListener(null);
                pendingApk = apk;
                settingsOpenedForPending = false;
                activity.runOnUiThread(() -> {
                    if (dlg.isShowing()) dlg.dismiss();
                    if (!activity.isFinishing()) installPending();
                });
            }
            @Override public void onError(String message) {
                UpdateDownloadService.setListener(null);
                activity.runOnUiThread(() -> {
                    if (dlg.isShowing()) dlg.dismiss();
                    Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
                });
            }
        });
        UpdateDownloadService.start(activity, apkUrl, newVersion);
    }

    /** يُستدعى من onResume: إن كان هناك APK مُنزَّل بانتظار إذن التثبيت، يُستكمل تثبيته. */
    public void onResume() {
        if (pendingApk != null && settingsOpenedForPending) installPending();
    }

    private void installPending() {
        if (pendingApk == null || !pendingApk.exists()) {
            pendingApk = null;
            return;
        }
        if (Build.VERSION.SDK_INT >= 26
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            if (!settingsOpenedForPending) {
                settingsOpenedForPending = true;
                Toast.makeText(activity,
                        "لإتمام التثبيت فعّل «السماح بالتثبيت» لتطبيق الإسلام ثم ارجع هنا، وسيبدأ التثبيت مباشرة.",
                        Toast.LENGTH_LONG).show();
                try {
                    activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + activity.getPackageName())));
                } catch (Exception ignored) { }
            }
            return;
        }
        File f = pendingApk;
        pendingApk = null;
        settingsOpenedForPending = false;
        try {
            Uri uri = FileProvider.getUriForFile(activity,
                    activity.getPackageName() + ".fileprovider", f);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        } catch (Exception ignored) { }
    }

    private String currentVersionName() {
        try {
            PackageInfo pi = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0);
            return pi.versionName == null ? "0" : pi.versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** "v1.67-offline" -> "1.67" */
    static String versionFromTag(String tag) {
        if (tag == null) return "";
        String t = tag.trim();
        if (t.startsWith("v") || t.startsWith("V")) t = t.substring(1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if ((ch >= '0' && ch <= '9') || ch == '.') sb.append(ch);
            else break;
        }
        return sb.toString();
    }

    /** مقارنة إصدارات رقمية مفصولة بنقاط: موجب = الأول أحدث */
    static int compareVersions(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? parseNum(pa[i]) : 0;
            int vb = i < pb.length ? parseNum(pb[i]) : 0;
            if (va != vb) return va - vb;
        }
        return 0;
    }

    private static int parseNum(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; }
    }

    private static String readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int r;
        while ((r = in.read(buf)) != -1) bos.write(buf, 0, r);
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
