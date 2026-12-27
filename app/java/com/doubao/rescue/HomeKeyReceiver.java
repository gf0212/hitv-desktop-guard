package com.doubao.rescue;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * 按 HOME 键时系统会广播 CLOSE_SYSTEM_DIALOGS，reason = homekey。
 * 这个广播能叫醒被杀掉的进程，所以哪怕守护已经被固件清掉，也还能把三方桌面拉回来。
 * 延迟 800ms 再拉起：等固件「kill no need app」那一刀先砍完。
 */
public class HomeKeyReceiver extends BroadcastReceiver {

    private static final String TAG = "DoubaoGuard";
    private static final String ACTION_CLOSE_SYSTEM_DIALOGS =
            "android.intent.action.CLOSE_SYSTEM_DIALOGS";
    /** 等固件清理跑完再拉起 */
    private static final long HOME_WAIT_MS = 300L;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null) return;
        if (ctx.getSharedPreferences("guard", Context.MODE_PRIVATE)
                .getInt("enable", 1) != 1) {
            Log.i(TAG, "rescue disabled, ignore " + intent.getAction());
            return;
        }
        String action = intent.getAction();
        if ("com.doubao.rescue.CLEAN".equals(action)) {
            // 手动清后台（调试/备用入口）：adb shell am broadcast -a com.doubao.rescue.CLEAN
            String t = ctx.getSharedPreferences("guard", Context.MODE_PRIVATE)
                    .getString("target", "app.orchard.tv");
            Log.i(TAG, "manual clean sweep");
            Cleaner.killOthers(ctx, t);
            return;
        }
        if (!ACTION_CLOSE_SYSTEM_DIALOGS.equals(action)) return;
        String reason = intent.getStringExtra("reason");
        Log.i(TAG, "dialog close broadcast reason=" + reason);
        if (reason != null && !"homekey".equals(reason)) return;
        try {
            String target = ctx.getSharedPreferences("guard", Context.MODE_PRIVATE)
                    .getString("target", "app.orchard.tv");
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(ctx, AlarmReceiver.class);
            i.putExtra("step", AlarmReceiver.STEP_HOME);
            i.putExtra("target", target);
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 121, i,
                    PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + HOME_WAIT_MS, pi);
            Log.i(TAG, "homekey -> relaunch " + target + " in " + HOME_WAIT_MS + "ms");
        } catch (Throwable t) {
            Log.w(TAG, "homekey schedule failed", t);
        }
    }
}
