package com.eslam.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;

// خدمة تشغيل الأذان في المقدمة: تُشغّل ملف الأذان المحلي الذي اختاره المستخدم
// لكل صلاة حتى لو كان التطبيق مغلقًا والشاشة مقفلة، مع إشعار وسائط فيه زر إيقاف.
// إن تعذّر بدء خدمة المقدمة (قيود الخلفية) نتراجع لتشغيل مباشر بنفس الإشعار.
public class AdhanService extends Service {

    public static final String ACTION_PLAY = "com.eslam.app.ADHAN_PLAY";
    public static final String ACTION_STOP = "com.eslam.app.ADHAN_STOP";
    static final String ADHAN_CHANNEL_ID = "eslam_adhan_channel";
    static final int FG_ID = 7001;

    private MediaPlayer player;
    private PowerManager.WakeLock wakeLock;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;

    private static MediaPlayer fallbackPlayer;
    private static PowerManager.WakeLock fallbackLock;
    private static volatile boolean playing = false;

    public static boolean isPlaying() { return playing; }

    // يُستدعى من مستقبِل منبّه الصلاة عند حلول وقتها
    public static void start(Context ctx, String prayerKey, String prayerName, String fileSpec, String muezzinName) {
        Intent i = new Intent(ctx, AdhanService.class)
                .setAction(ACTION_PLAY)
                .putExtra("prayer", prayerKey)
                .putExtra("prayerName", prayerName)
                .putExtra("file", fileSpec)
                .putExtra("muezzin", muezzinName);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception e) {
            // قيود بدء خدمة المقدمة من الخلفية: شغّل مباشرة بنفس الإشعار وزر الإيقاف
            playFallback(ctx, prayerName, fileSpec, muezzinName);
        }
    }

    public static void stopAll(Context ctx) {
        stopFallback(ctx);
        try { ctx.stopService(new Intent(ctx, AdhanService.class)); } catch (Exception ignored) { }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopPlayback();
            stopSelf();
            return START_NOT_STICKY;
        }
        String prayerName = intent.getStringExtra("prayerName");
        String fileSpec = intent.getStringExtra("file");
        String muezzin = intent.getStringExtra("muezzin");
        if (fileSpec == null) { stopSelf(); return START_NOT_STICKY; }

        stopPlayback();
        stopFallback(this);
        try {
            startForeground(FG_ID, buildNotification(this, prayerName, muezzin));
        } catch (Exception e) {
            stopSelf();
            playFallback(this, prayerName, fileSpec, muezzin);
            return START_NOT_STICKY;
        }
        play(fileSpec, true);
        return START_NOT_STICKY;
    }

    private void play(String fileSpec, boolean inService) {
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            if (fileSpec.startsWith("asset:")) {
                AssetFileDescriptor afd = getAssets().openFd(fileSpec.substring("asset:".length()));
                player.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
                afd.close();
            } else if (fileSpec.startsWith("file:")) {
                player.setDataSource(fileSpec.substring("file:".length()));
            } else {
                stopSelf();
                return;
            }
            player.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            acquireLock();
            requestFocus();
            player.setOnCompletionListener(mp -> { stopPlayback(); stopSelf(); });
            player.setOnErrorListener((mp, what, extra) -> { stopPlayback(); stopSelf(); return true; });
            player.prepare();
            player.start();
            playing = true;
        } catch (Exception e) {
            stopPlayback();
            if (inService) stopSelf();
        }
    }

    private void acquireLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "eslam:adhan");
                wakeLock.acquire(15 * 60 * 1000L);
            }
        } catch (Exception ignored) { }
    }

    private void requestFocus() {
        try {
            audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (audioManager == null) return;
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            if (Build.VERSION.SDK_INT >= 26) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(attrs)
                        .build();
                audioManager.requestAudioFocus(focusRequest);
            } else {
                audioManager.requestAudioFocus(null, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            }
        } catch (Exception ignored) { }
    }

    private void stopPlayback() {
        playing = false;
        if (player != null) {
            try { if (player.isPlaying()) player.stop(); } catch (Exception ignored) { }
            try { player.release(); } catch (Exception ignored) { }
            player = null;
        }
        if (wakeLock != null) {
            try { if (wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) { }
            wakeLock = null;
        }
        if (audioManager != null) {
            try {
                if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest);
                else audioManager.abandonAudioFocus(null);
            } catch (Exception ignored) { }
        }
    }

    @Override
    public void onDestroy() {
        stopPlayback();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    // ---------- التشغيل الاحتياطي المباشر (دون خدمة مقدمة) ----------

    private static void playFallback(Context ctx, String prayerName, String fileSpec, String muezzin) {
        stopFallback(ctx);
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            if (fileSpec.startsWith("asset:")) {
                AssetFileDescriptor afd = ctx.getAssets().openFd(fileSpec.substring("asset:".length()));
                mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
                afd.close();
            } else if (fileSpec.startsWith("file:")) {
                mp.setDataSource(fileSpec.substring("file:".length()));
            } else return;
            mp.setWakeMode(ctx.getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                fallbackLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "eslam:adhan-fallback");
                fallbackLock.acquire(15 * 60 * 1000L);
            }
            mp.setOnCompletionListener(p -> stopFallback(ctx));
            mp.setOnErrorListener((p, w, e) -> { stopFallback(ctx); return true; });
            mp.prepare();
            mp.start();
            fallbackPlayer = mp;
            playing = true;
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(FG_ID, buildNotification(ctx, prayerName, muezzin));
        } catch (Exception ignored) { }
    }

    private static void stopFallback(Context ctx) {
        boolean wasFallback = fallbackPlayer != null;
        if (fallbackPlayer != null) {
            try { if (fallbackPlayer.isPlaying()) fallbackPlayer.stop(); } catch (Exception ignored) { }
            try { fallbackPlayer.release(); } catch (Exception ignored) { }
            fallbackPlayer = null;
        }
        if (fallbackLock != null) {
            try { if (fallbackLock.isHeld()) fallbackLock.release(); } catch (Exception ignored) { }
            fallbackLock = null;
        }
        if (wasFallback) {
            playing = false;
            try {
                NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(FG_ID);
            } catch (Exception ignored) { }
        }
    }

    // ---------- إشعار التشغيل (فيه زر إيقاف الأذان) ----------

    static Notification buildNotification(Context ctx, String prayerName, String muezzin) {
        createAdhanChannel(ctx);
        Intent open = new Intent(ctx, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(ctx, FG_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(ctx, AdhanControlReceiver.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getBroadcast(ctx, FG_ID + 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String title = "حان الآن موعد صلاة " + (prayerName == null ? "" : prayerName);
        String text = muezzin == null || muezzin.isEmpty() ? "الأذان" : "الأذان — " + muezzin;
        return new NotificationCompat.Builder(ctx, ADHAN_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(false)
                .setOngoing(true)
                .setContentIntent(tap)
                .addAction(0, "إيقاف الأذان", stopPi)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .build();
    }

    static void createAdhanChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(ADHAN_CHANNEL_ID, "الأذان", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("تشغيل صوت الأذان عند دخول وقت الصلاة");
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    // يُستخدم من الواجهة لمعرفة هل الأذان يُشغَّل الآن أصلًا (حتى لا يتكرر من داخل الصفحة)
    public static boolean isAdhanPlaying() { return playing; }
}
