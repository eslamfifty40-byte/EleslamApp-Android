package com.eslam.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

// يستقبل تنبيه الصلاة/الورد، يعرض الإشعار، ثم يعيد جدولته لنفس الساعة في اليوم التالي
// عبر المسار الآمن نفسه (منبّه دقيق عند توفر الإذن، وإلا نافذة زمنية — دون أي انهيار).
public class PrayerReceiver extends BroadcastReceiver {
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
    }
}
