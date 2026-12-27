package com.doubao.rescue;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "DoubaoGuard";

    // 开机后按顺序执行：移除 -> 恢复(触发重新绑定) -> 再移除 -> 再恢复并拉起 -> 兜底拉起
    private static final int[] DELAYS = new int[] { 5, 9, 30, 34, 70 };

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
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            long now = System.currentTimeMillis();
            for (int i = 0; i < DELAYS.length; i++) {
                Intent it = new Intent(context, AlarmReceiver.class);
                it.putExtra("step", i + 1);
                PendingIntent pi = PendingIntent.getBroadcast(context, 100 + i, it,
                        PendingIntent.FLAG_UPDATE_CURRENT);
                am.set(AlarmManager.RTC_WAKEUP, now + DELAYS[i] * 1000L, pi);
            }
            GuardService.scheduleWatchdog(context);
            Log.i(TAG, "boot alarms scheduled");
        } catch (Throwable t) {
            Log.w(TAG, "boot receiver failed", t);
        }
    }
}
