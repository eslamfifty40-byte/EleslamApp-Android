package com.eslam.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

// يستقبل تنبيه الصلاة/الورد، يعرض الإشعار، ثم يعيد جدولته لنفس الساعة في اليوم التالي
// عبر المسار الآمن نفسه (منبّه دقيق عند توفر الإذن، وإلا نافذة زمنية — دون أي انهيار).
// لتنبيهات الصلوات الخمس (100–104) يُشغّل أيضًا صوت الأذان المحلي الذي اختاره
// المستخدم لتلك الصلاة، إن كان مفعّلًا ومحفوظًا — حتى لو كان التطبيق مغلقًا.
public class PrayerReceiver extends BroadcastReceiver {

    // ترتيب المنبّهات 100–104 مطابق لترتيب الجدولة في الواجهة
    private static final String[] PRAYER_KEYS = {"fajr", "dhuhr", "asr", "maghrib", "isha"};
    private static final String[] PRAYER_NAMES = {"الفجر", "الظهر", "العصر", "المغرب", "العشاء"};

    @Override
    public void onReceive(Context ctx, Intent intent) {
        int id = intent.getIntExtra("id", 0);
        String title = intent.getStringExtra("title");
        String body = intent.getStringExtra("body");
        AndroidBridge.showNotification(ctx, id, title == null ? "الإسلام" : title, body == null ? "" : body);

        int hour = intent.getIntExtra("hour", 0);
        int minute = intent.getIntExtra("minute", 0);
        // scheduleDaily يحسب أول موعد قادم في هذه الساعة (غدًا لأن موعد اليوم مرّ الآن)
        AndroidBridge.scheduleDaily(ctx, id, hour, minute,
                title == null ? "الإسلام" : title, body == null ? "" : body);

        // تشغيل صوت الأذان للصلوات الخمس فقط (لا للتذكيرات القبلية 200+ ولا للورد 300)
        int idx = id - 100;
        if (idx >= 0 && idx < PRAYER_KEYS.length) {
            String prayer = PRAYER_KEYS[idx];
            try {
                if (AndroidBridge.adhanEnabledFor(ctx, prayer)) {
                    String file = AndroidBridge.adhanFileFor(ctx, prayer);
                    if (file != null && !file.isEmpty()) {
                        AdhanService.start(ctx, prayer, PRAYER_NAMES[idx], file,
                                AndroidBridge.adhanNameFor(ctx, prayer));
                    }
                }
            } catch (Exception ignored) { }
        }
    }
}
