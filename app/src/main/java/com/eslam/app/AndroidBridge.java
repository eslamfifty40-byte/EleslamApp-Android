package com.eslam.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.Calendar;

public class AndroidBridge implements SensorEventListener {

    static final String CHANNEL_ID = "eslam_prayer_channel";

    private final Activity activity;
    private final WebView webView;
    private final SensorManager sensorManager;
    private final Sensor rotationSensor;
    private final Sensor accelSensor;
    private final Sensor magSensor;
    private final float[] rotMatrix = new float[9];
    private final float[] adjMatrix = new float[9];
    private final float[] orientation = new float[3];
    private final float[] gravity = new float[3];
    private final float[] geomagnetic = new float[3];
    private boolean haveGravity = false;
    private boolean haveMag = false;
    private boolean compassOn = false;
    private boolean compassWanted = false;
    private float filteredHeading = Float.NaN;
    private float lastSentHeading = Float.NaN;
    private long lastSentMs = 0L;

    private float declination = 0f;

    public AndroidBridge(Activity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
        this.sensorManager = (SensorManager) activity.getSystemService(Context.SENSOR_SERVICE);
        this.rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        this.accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        this.magSensor = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
        createChannel();
    }

    // ---------- البوصلة (حساس الجهاز مباشرة، بدون أي إذن من المتصفح) ----------
    // مصدر الاتجاه الوحيد في التطبيق كله: Rotation Vector، وعند غيابه دمج
    // التسارع + المغناطيسية. النتيجة تُرسل إلى window.onNativeCompass فقط.

    @JavascriptInterface
    public boolean hasCompass() {
        return rotationSensor != null || (accelSensor != null && magSensor != null);
    }

    @JavascriptInterface
    public void startCompass() {
        compassWanted = true;
        registerCompass();
    }

    private void registerCompass() {
        if (compassOn || !compassWanted) return;
        if (rotationSensor != null) {
            sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_UI);
            compassOn = true;
        } else if (accelSensor != null && magSensor != null) {
            sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_UI);
            sensorManager.registerListener(this, magSensor, SensorManager.SENSOR_DELAY_UI);
            compassOn = true;
        }
    }

    // إيقاف مؤقت عند إخفاء التطبيق (onPause) مع تذكّر أن البوصلة مطلوبة،
    // حتى تعود للعمل تلقائيًا عند الرجوع (onResume) — خصوصًا بعد نوافذ الأذونات
    // والموقع التي كانت توقف البوصلة نهائيًا في النسخ السابقة.
    public void pauseCompass() {
        if (!compassOn) return;
        sensorManager.unregisterListener(this);
        compassOn = false;
    }

    public void resumeCompass() {
        registerCompass();
    }

    public void stopCompass() {
        compassWanted = false;
        pauseCompass();
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        boolean ready = false;
        if (rotationSensor != null && event.sensor == rotationSensor) {
            SensorManager.getRotationMatrixFromVector(rotMatrix, event.values);
            ready = true;
        } else if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            System.arraycopy(event.values, 0, gravity, 0, 3);
            haveGravity = true;
        } else if (event.sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) {
            System.arraycopy(event.values, 0, geomagnetic, 0, 3);
            haveMag = true;
        }
        if (!ready && haveGravity && haveMag) {
            ready = SensorManager.getRotationMatrix(rotMatrix, null, gravity, geomagnetic);
        }
        if (!ready) return;

        // إعادة تعيين المحاور حسب دوران الشاشة الحالي حتى يبقى الشمال صحيحًا.
        float[] use = rotMatrix;
        try {
            int rotation = activity.getWindowManager().getDefaultDisplay().getRotation();
            if (rotation == android.view.Surface.ROTATION_90) {
                SensorManager.remapCoordinateSystem(rotMatrix, SensorManager.AXIS_Z, SensorManager.AXIS_MINUS_X, adjMatrix);
                use = adjMatrix;
            } else if (rotation == android.view.Surface.ROTATION_180) {
                SensorManager.remapCoordinateSystem(rotMatrix, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Z, adjMatrix);
                use = adjMatrix;
            } else if (rotation == android.view.Surface.ROTATION_270) {
                SensorManager.remapCoordinateSystem(rotMatrix, SensorManager.AXIS_MINUS_Z, SensorManager.AXIS_X, adjMatrix);
                use = adjMatrix;
            }
        } catch (Exception ignored) { }

        SensorManager.getOrientation(use, orientation);
        float heading = (float) Math.toDegrees(orientation[0]);
        heading = (heading + declination + 360f) % 360f;

        // تنعيم دائري (low-pass) حتى لا يهتز السهم
        if (Float.isNaN(filteredHeading)) filteredHeading = heading;
        float delta = ((heading - filteredHeading + 540f) % 360f) - 180f;
        filteredHeading = (filteredHeading + delta * 0.2f + 360f) % 360f;

        // إرسال مُقنّن: بحد أقصى كل 50ms وعند تغيّر محسوس فقط
        long now = System.currentTimeMillis();
        float change = Float.isNaN(lastSentHeading) ? 999f
                : Math.abs(((filteredHeading - lastSentHeading + 540f) % 360f) - 180f);
        if (now - lastSentMs < 50L || change < 0.2f) return;
        lastSentMs = now;
        lastSentHeading = filteredHeading;
        final String js = "window.onNativeCompass && window.onNativeCompass(" + filteredHeading + ")";
        activity.runOnUiThread(() -> webView.evaluateJavascript(js, null));
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) { }

    // ---------- الموقع (من GPS/Network الجهاز مباشرة) ----------

    @JavascriptInterface
    public boolean hasLocationPermission() {
        return ContextCompat.checkSelfPermission(activity, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(activity, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    // يرجع "lat,lng" أو "" لو مفيش موقع محفوظ
    @JavascriptInterface
    public String getLastLocation() {
        if (!hasLocationPermission()) return "";
        LocationManager lm = (LocationManager) activity.getSystemService(Context.LOCATION_SERVICE);
        Location best = null;
        for (String p : lm.getProviders(true)) {
            Location l = lm.getLastKnownLocation(p);
            if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
        }
        if (best != null) {
            // تحديث الانحراف المغناطيسي من آخر موقع معروف حتى يشير السهم للشمال الحقيقي مباشرة
            declination = new android.hardware.GeomagneticField((float) best.getLatitude(),
                    (float) best.getLongitude(), 0f, System.currentTimeMillis()).getDeclination();
        }
        return best == null ? "" : best.getLatitude() + "," + best.getLongitude();
    }

    // يطلب الإذن أول مرة، وبعدين يجيب موقع جديد ويبعته للصفحة
    @JavascriptInterface
    public void requestLocation() {
        if (!hasLocationPermission()) {
            ActivityCompat.requestPermissions(activity,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                    MainActivity.REQ_LOCATION);
            return;
        }
        fetchFreshLocation();
    }

    void onPermissionResult(int[] results) {
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            fetchFreshLocation();
        } else {
            sendJs("window.onNativeLocationError && window.onNativeLocationError(1)");
        }
    }

    @SuppressWarnings("MissingPermission")
    private void fetchFreshLocation() {
        LocationManager lm = (LocationManager) activity.getSystemService(Context.LOCATION_SERVICE);
        String provider = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                ? LocationManager.GPS_PROVIDER : LocationManager.NETWORK_PROVIDER;
        LocationListener once = new LocationListener() {
            @Override public void onLocationChanged(Location loc) {
                declination = new android.hardware.GeomagneticField((float) loc.getLatitude(), (float) loc.getLongitude(), 0f, System.currentTimeMillis()).getDeclination();
                sendJs("window.onNativeLocation && window.onNativeLocation(" + loc.getLatitude() + "," + loc.getLongitude() + ")");
                lm.removeUpdates(this);
            }
            @Override public void onProviderDisabled(String p) { }
            @Override public void onProviderEnabled(String p) { }
        };
        try {
            lm.requestSingleUpdate(provider, once, Looper.getMainLooper());
        } catch (Exception e) {
            sendJs("window.onNativeLocationError && window.onNativeLocationError(2)");
        }
    }

    // ---------- الإشعارات وتنبيهات الأذان (AlarmManager، بدون Firebase) ----------

    @JavascriptInterface
    public void notify(String title, String body) {
        showNotification(activity, (int) (System.currentTimeMillis() % 100000), title, body);
    }

    // يجدول تنبيه يومي للصلاة في الساعة والدقيقة المطلوبين
    @JavascriptInterface
    public void schedulePrayer(int id, int hour, int minute, String title, String body) {
        // حفظ الجدول محليًا حتى يعيده BootReceiver بعد إعادة تشغيل الهاتف
        activity.getSharedPreferences(ALARM_PREFS, Context.MODE_PRIVATE).edit()
                .putString("alarm_" + id, hour + "|" + minute + "|" + title + "|" + body)
                .apply();
        scheduleDaily(activity, id, hour, minute, title, body);
    }

    // الجدولة الفعلية: منبّه دقيق يوقظ الجهاز، وعند غياب إذن المنبّهات الدقيقة
    // (أندرويد 12+) نتراجع لنافذة زمنية بدل أن ينهار التطبيق أو يضيع التنبيه.
    static void scheduleDaily(Context ctx, int id, int hour, int minute, String title, String body) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_MONTH, 1);

        Intent i = new Intent(ctx, PrayerReceiver.class)
                .putExtra("id", id).putExtra("title", title).putExtra("body", body)
                .putExtra("hour", hour).putExtra("minute", minute);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, id, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        long t = c.getTimeInMillis();
        try {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setWindow(AlarmManager.RTC_WAKEUP, t, 10 * 60 * 1000L, pi);
            } else if (Build.VERSION.SDK_INT >= 23) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, t, pi);
            }
        } catch (SecurityException e) {
            try { am.setWindow(AlarmManager.RTC_WAKEUP, t, 10 * 60 * 1000L, pi); } catch (Exception ignored) { }
        }
    }

    static final String ALARM_PREFS = "eslam_alarms";

    // ---------- اختيارات الأذان الصوتي (تُزامَن من الواجهة لتعمل عند إغلاق التطبيق) ----------
    // الواجهة تخزّن اختيار المستخدم في IndexedDB الذي لا تستطيع الشيفرة الأصلية قراءته،
    // لذلك تُمرَّر الاختيارات هنا وتُحفظ في تفضيلات أصلية يقرأها مستقبِل المنبّه مباشرة.

    static final String ADHAN_PREFS = "eslam_adhan";
    // الحد الأقصى لملف أذان خاص يُنسخ من الواجهة (بصيغة Base64) إلى ملفات التطبيق
    private static final int MAX_CUSTOM_ADHAN_BYTES = 10 * 1024 * 1024;

    private android.content.SharedPreferences adhanPrefs() {
        return activity.getSharedPreferences(ADHAN_PREFS, Context.MODE_PRIVATE);
    }

    @JavascriptInterface
    public void setAdhanEnabled(String prayer, boolean enabled) {
        adhanPrefs().edit().putBoolean("enabled_" + prayer, enabled).apply();
    }

    @JavascriptInterface
    public void setAdhanBuiltin(String prayer, String assetPath, String name) {
        adhanPrefs().edit()
                .putString("file_" + prayer, "asset:" + assetPath)
                .putString("name_" + prayer, name == null ? "" : name)
                .apply();
    }

    // ملف أذان خاص رفعه المستخدم: يُفكّ ترميزه ويُحفظ داخل ملفات التطبيق الخاصة
    @JavascriptInterface
    public boolean setAdhanCustom(String prayer, String name, String base64) {
        try {
            if (base64 == null || base64.length() > (MAX_CUSTOM_ADHAN_BYTES * 4 / 3 + 1024)) return false;
            byte[] data = android.util.Base64.decode(base64, android.util.Base64.DEFAULT);
            if (data.length == 0 || data.length > MAX_CUSTOM_ADHAN_BYTES) return false;
            java.io.File out = new java.io.File(activity.getFilesDir(), "adhan_custom_" + prayer + ".mp3");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
            fos.write(data);
            fos.close();
            adhanPrefs().edit()
                    .putString("file_" + prayer, "file:" + out.getAbsolutePath())
                    .putString("name_" + prayer, name == null ? "" : name)
                    .apply();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @JavascriptInterface
    public void clearAdhan(String prayer) {
        adhanPrefs().edit().remove("file_" + prayer).remove("name_" + prayer).apply();
        try {
            java.io.File f = new java.io.File(activity.getFilesDir(), "adhan_custom_" + prayer + ".mp3");
            if (f.exists()) f.delete();
        } catch (Exception ignored) { }
    }

    @JavascriptInterface
    public boolean isAdhanPlaying() { return AdhanService.isAdhanPlaying(); }

    @JavascriptInterface
    public void stopAdhan() { AdhanService.stopAll(activity); }

    static boolean adhanEnabledFor(Context ctx, String prayer) {
        return ctx.getSharedPreferences(ADHAN_PREFS, Context.MODE_PRIVATE)
                .getBoolean("enabled_" + prayer, true);
    }

    static String adhanFileFor(Context ctx, String prayer) {
        return ctx.getSharedPreferences(ADHAN_PREFS, Context.MODE_PRIVATE)
                .getString("file_" + prayer, null);
    }

    static String adhanNameFor(Context ctx, String prayer) {
        return ctx.getSharedPreferences(ADHAN_PREFS, Context.MODE_PRIVATE)
                .getString("name_" + prayer, "");
    }

    // ---------- تنزيل تلاوات القراء للاستماع دون إنترنت (مساحة التطبيق الخاصة) ----------

    @JavascriptInterface
    public void startReciterDownload(String key, String baseUrl, String name, String surahListCsv) {
        if (key == null || baseUrl == null) return;
        ReciterDownloadManager.start(activity, key, baseUrl, name, surahListCsv);
    }

    @JavascriptInterface
    public void cancelReciterDownload(String key) {
        if (key != null) ReciterDownloadManager.cancel(key);
    }

    @JavascriptInterface
    public void deleteReciterDownload(String key) {
        if (key != null) ReciterDownloadManager.delete(activity, key);
    }

    @JavascriptInterface
    public String getReciterDownloadState(String key) {
        return key == null ? "{}" : ReciterDownloadManager.stateJson(activity, key);
    }

    @JavascriptInterface
    public String getDownloadedReciters() {
        return ReciterDownloadManager.downloadedJson(activity);
    }

    // ---------- إذن المنبّهات الدقيقة واستثناء البطارية (أندرويد 12+) ----------

    @JavascriptInterface
    public boolean canScheduleExactAlarms() {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) activity.getSystemService(Context.ALARM_SERVICE);
        return am != null && am.canScheduleExactAlarms();
    }

    @JavascriptInterface
    public void openExactAlarmSettings() {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
            i.setData(android.net.Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                i.setData(android.net.Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(i);
            } catch (Exception ignored) { }
        }
    }

    @JavascriptInterface
    public boolean isBatteryOptimizationExempt() {
        if (Build.VERSION.SDK_INT < 23) return true;
        android.os.PowerManager pm = (android.os.PowerManager) activity.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(activity.getPackageName());
    }

    @JavascriptInterface
    public void requestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(android.net.Uri.parse("package:" + activity.getPackageName()));
            activity.startActivity(i);
        } catch (Exception ignored) { }
    }

    public static void showNotification(Context ctx, int id, String title, String body) {
        createChannel(ctx);
        // الضغط على الإشعار يفتح التطبيق
        Intent open = new Intent(ctx, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent tap = PendingIntent.getActivity(ctx, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(tap)
                .setPriority(NotificationCompat.PRIORITY_HIGH);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(id, b.build());
    }

    private void createChannel() { createChannel(activity); }

    static void createChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "مواقيت الصلاة", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("تنبيهات الأذان والأذكار");
        nm.createNotificationChannel(ch);
    }

    // ---------- زر التثبيت: إضافة أيقونة التطبيق للشاشة الرئيسية ----------

    @JavascriptInterface
    public boolean addHomeShortcut() { if (true) return false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false;
        ShortcutManager sm = activity.getSystemService(ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) return false;
        Intent i = new Intent(activity, MainActivity.class).setAction(Intent.ACTION_MAIN);
        ShortcutInfo info = new ShortcutInfo.Builder(activity, "eslam_home")
                .setShortLabel("الإسلام")
                .setLongLabel("تطبيق الإسلام")
                .setIcon(Icon.createWithResource(activity, R.mipmap.ic_launcher))
                .setIntent(i)
                .build();
        return sm.requestPinShortcut(info, null);
    }

    @JavascriptInterface
    public String appVersion() { return "native-1"; }

    private void sendJs(String js) {
        activity.runOnUiThread(() -> webView.evaluateJavascript(js, null));
    }

    // ---------- إعدادات الموقع: لو الـ GPS مقفول يفتح شاشة تفعيله من الأندرويد ----------

    @JavascriptInterface
    public boolean isLocationEnabled() {
        LocationManager lm = (LocationManager) activity.getSystemService(Context.LOCATION_SERVICE);
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
    }

    @JavascriptInterface
    public void openLocationSettings() {
        activity.startActivity(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS));
    }

    @JavascriptInterface
    public boolean hasNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return true;
        return ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private android.speech.tts.TextToSpeech tts;
    private boolean ttsReady = false;
    private String pendingSpeak = null;

    private void ensureTts() {
        if (tts != null) return;
        tts = new android.speech.tts.TextToSpeech(activity, status -> {
            if (status == android.speech.tts.TextToSpeech.SUCCESS) {
                int r = tts.setLanguage(new java.util.Locale("ar"));
                if (r == android.speech.tts.TextToSpeech.LANG_MISSING_DATA
                        || r == android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(java.util.Locale.getDefault());
                }
                ttsReady = true;
                if (pendingSpeak != null) {
                    tts.speak(pendingSpeak, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "p");
                    pendingSpeak = null;
                }
            }
        });
    }

    @JavascriptInterface
    public void speak(String text) {
        ensureTts();
        if (ttsReady) tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "q");
        else pendingSpeak = text;
    }

    @JavascriptInterface
    public void stopSpeak() { if (tts != null) tts.stop(); }
}
