package com.doubao.rescue;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "DoubaoGuard";

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String a = intent == null ? "" : String.valueOf(intent.getAction());
            Log.i(TAG, "boot receiver: " + a);
            if (context.getSharedPreferences("guard", Context.MODE_PRIVATE)
                    .getInt("enable", 1) != 1) {
                Log.i(TAG, "rescue disabled, skip boot self-heal");
                return;
            }
            // 记下本次开机的标记：自启动应用靠它判断「这是新一轮开机」，看门狗重绑不会重复触发
            context.getSharedPreferences("guard", Context.MODE_PRIVATE).edit()
                    .putLong("bootAt", System.currentTimeMillis())
                    .apply();
            // 不再排一串开机补拉：看门狗自己就是「单心跳判活」，绑定没成功它会在下一跳重绑并拉起，
            // 省掉 5/9/30/34/70 秒那五个一次性闹钟
            GuardService.scheduleWatchdog(context);
            Log.i(TAG, "boot alarms scheduled");
        } catch (Throwable t) {
            Log.w(TAG, "boot receiver failed", t);
        }
    }
}
