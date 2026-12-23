package com.eslam.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;
import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * تحميل تحديث التطبيق كخدمة مقدمة:
 * يكمل التحميل والشاشة مقفولة أو التطبيق في الخلفية،
 * ويستأنف من حيث توقف (Range) لو قطع الإنترنت أو أُغلق التطبيق،
 * مع إشعار يوضح نسبة التقدم. الملف في التخزين الخاص بالتطبيق فقط.
 */
public class UpdateDownloadService extends Service {

    public interface Listener {
        void onProgress(int pct, long done, long total);
        void onDone(File apk);
        void onError(String message);
    }

    private static volatile Listener listener;
    private static volatile boolean running = false;

    public static void setListener(Listener l) { listener = l; }
    public static boolean isRunning() { return running; }

    static final String CHANNEL_ID = "eslam_update_channel";
    static final int FG_ID = 7002;
    private static final String PREFS = "eslam_update_dl";

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private Thread worker;

    public static void start(Context ctx, String url, String version) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, MODE_PRIVATE);
        String oldVer = p.getString("version", "");
        if (!version.equals(oldVer)) {
            // إصدار مختلف: امسح أي تحميل جزئي قديم
            partFile(ctx).delete();
            apkFile(ctx).delete();
        }
        p.edit().putString("url", url).putString("version", version).apply();
        Intent i = new Intent(ctx, UpdateDownloadService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "update");
        if (!d.exists()) d.mkdirs();
        return d;
    }
    static File partFile(Context ctx) { return new File(dir(ctx), "Eleslam-update.apk.part"); }
    static File apkFile(Context ctx) { return new File(dir(ctx), "Eleslam-update.apk"); }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        createChannel();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(FG_ID, buildNotification(0, "جارٍ تحميل التحديث..."),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(FG_ID, buildNotification(0, "جارٍ تحميل التحديث..."));
            }
        } catch (Exception ignored) { }
        if (running) return START_STICKY;
        running = true;
        acquireLocks();
        worker = new Thread(this::downloadLoop, "eslam-update-download");
        worker.start();
        return START_STICKY;
    }

    private void downloadLoop() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        String url = p.getString("url", "");
        if (url.isEmpty()) { finishWithError("لا يوجد رابط تحديث."); return; }
        File part = partFile(this);
        int attempts = 0;
        while (attempts < 60) {
            attempts++;
            try {
                long have = part.exists() ? part.length() : 0;
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(20000);
                c.setReadTimeout(60000);
                c.setRequestProperty("User-Agent", "EleslamApp-Updater");
                if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
                int code = c.getResponseCode();
                boolean append;
                long total;
                if (code == HttpURLConnection.HTTP_PARTIAL) {
                    append = true;
                    long remaining = c.getContentLengthLong();
                    total = remaining > 0 ? have + remaining : p.getLong("total", -1);
                } else if (code == HttpURLConnection.HTTP_OK) {
                    append = false;
                    have = 0;
                    total = c.getContentLengthLong();
                } else if (code == 416) { // الملف مكتمل أصلًا
                    total = have;
                    complete(part, total);
                    return;
                } else {
                    throw new Exception("HTTP " + code);
                }
                if (total > 0) p.edit().putLong("total", total).apply();
                long done = have;
                long lastUi = 0;
                try (InputStream in = c.getInputStream();
                     FileOutputStream os = new FileOutputStream(part, append)) {
                    byte[] buf = new byte[256 * 1024];
                    int r;
                    while ((r = in.read(buf)) != -1) {
                        os.write(buf, 0, r);
                        done += r;
                        long now = System.currentTimeMillis();
                        if (now - lastUi >= 700) {
                            lastUi = now;
                            report(done, total);
                        }
                    }
                    os.flush();
                }
                if (total > 0 && done < total) {
                    // انقطع قبل الاكتمال: استأنف تلقائيًا
                    sleepQuiet(3000);
                    continue;
                }
                report(done, total);
                complete(part, done);
                return;
            } catch (Exception e) {
                // انقطاع شبكة أو غيره: انتظر ثم استأنف من حيث توقف
                sleepQuiet(Math.min(30000, 3000L * attempts));
            }
        }
        finishWithError("تعذر إكمال تحميل التحديث؛ تحقق من الإنترنت وحاول لاحقًا، وسيستأنف من حيث توقف.");
    }

    private void complete(File part, long size) {
        File apk = apkFile(this);
        apk.delete();
        if (!part.renameTo(apk)) {
            finishWithError("تعذر تجهيز ملف التحديث.");
            return;
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().clear().apply();
        notifyDone(apk);
        Listener l = listener;
        running = false;
        releaseLocks();
        stopForeground(true);
        stopSelf();
        if (l != null) l.onDone(apk);
    }

    private void finishWithError(String msg) {
        Listener l = listener;
        running = false;
        releaseLocks();
        stopForeground(true);
        stopSelf();
        if (l != null) l.onError(msg);
    }

    private void report(long done, long total) {
        int pct = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            try {
                nm.notify(FG_ID, buildNotification(pct,
                        "جارٍ تحميل التحديث... " + pct + "% (يكمل حتى لو قفلت الشاشة)"));
            } catch (Exception ignored) { }
        }
        Listener l = listener;
        if (l != null) l.onProgress(pct, done, total);
    }

    private void notifyDone(File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(this, 7003, i,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification n = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("اكتمل تحميل التحديث")
                    .setContentText("اضغط هنا لتثبيت تحديث تطبيق الإسلام")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(7004, n);
        } catch (Exception ignored) { }
    }

    private Notification buildNotification(int pct, String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 7005, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("تحديث تطبيق الإسلام")
                .setContentText(text)
                .setProgress(100, pct, pct == 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .build();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        CHANNEL_ID, "تحميل التحديثات", NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "eslam:update-download");
                wakeLock.acquire(6 * 60 * 60 * 1000L);
            }
        } catch (Exception ignored) { }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "eslam:update-download");
                wifiLock.acquire();
            }
        } catch (Exception ignored) { }
    }

    private void releaseLocks() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) { }
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Exception ignored) { }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        running = false;
        releaseLocks();
        super.onDestroy();
    }
}
