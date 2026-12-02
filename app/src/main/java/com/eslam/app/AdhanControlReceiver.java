package com.eslam.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

// زر «إيقاف الأذان» في إشعار التشغيل يصل إلى هنا فيوقف الخدمة والتشغيل الاحتياطي معًا.
public class AdhanControlReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent != null && AdhanService.ACTION_STOP.equals(intent.getAction())) {
            AdhanService.stopAll(ctx);
        }
    }
}
