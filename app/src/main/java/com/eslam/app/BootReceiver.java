package com.eslam.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import java.util.Map;

// بعد إعادة تشغيل الهاتف (أو تحديث التطبيق) يمسح أندرويد كل المنبّهات؛
// هذا المستقبِل يعيد جدولة كل التنبيهات المحفوظة (الصلوات الخمس + التذكيرات + الورد اليومي).
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        SharedPreferences prefs = ctx.getSharedPreferences(AndroidBridge.ALARM_PREFS, Context.MODE_PRIVATE);
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            String key = e.getKey();
            if (!key.startsWith("alarm_") || !(e.getValue() instanceof String)) continue;
            try {
                int id = Integer.parseInt(key.substring("alarm_".length()));
                String[] parts = ((String) e.getValue()).split("\\|", 4);
                int hour = Integer.parseInt(parts[0]);
                int minute = Integer.parseInt(parts[1]);
                String title = parts.length > 2 ? parts[2] : "الإسلام";
                String body = parts.length > 3 ? parts[3] : "";
                AndroidBridge.scheduleDaily(ctx, id, hour, minute, title, body);
            } catch (Exception ignored) { }
        }
    }
}
