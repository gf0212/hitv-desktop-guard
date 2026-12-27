package com.doubao.rescue;

import android.app.Service;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

/**
 * 开机自愈：开机后延时重写 enabled_accessibility_services（值不变）触发无障碍管理器重新绑定，
 * 并在原厂桌面稳定后兜底拉起目标桌面。跑完即停，不常驻。
 */
public class BootService extends Service {

    private static final String TAG = "DoubaoGuard";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private int step = 0;
    private int launchCount = 0;

    private final Runnable loop = new Runnable() {
        public void run() {
            try {
                tick();
            } catch (Throwable t) {
                Log.w(TAG, "boot tick error", t);
            }
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Log.i(TAG, "boot service start");
        handler.removeCallbacks(loop);
        step = 0;
        launchCount = 0;
        handler.postDelayed(loop, 3000L);
        return START_NOT_STICKY;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("guard", MODE_PRIVATE);
    }

    private void tick() {
        if (prefs().getInt("enable", 1) != 1) {
            stopSelf();
            return;
        }
        int delay = prefs().getInt("delay", 20);
        long now = System.currentTimeMillis();

        if (step == 0) {
            nudge();
            step = 1;
            handler.postDelayed(loop, 7000L);
            return;
        }
        if (step == 1) {
            if (!serviceAlive(now)) {
                Log.w(TAG, "accessibility not bound yet, nudge again");
                nudge();
            }
            step = 2;
            handler.postDelayed(loop, Math.max(3000L, delay * 1000L - 7000L));
            return;
        }
        if (step == 2) {
            if (!serviceAlive(now)) nudge();
            launchTarget();
            step = 3;
            handler.postDelayed(loop, 15000L);
            return;
        }
        if (step == 3) {
            if (!serviceAlive(now) && launchCount < 2) {
                nudge();
                launchTarget();
            }
            step = 4;
            handler.postDelayed(loop, 10000L);
            return;
        }
        Log.i(TAG, "boot service done");
        stopSelf();
    }

    private boolean serviceAlive(long now) {
        long at = prefs().getLong("aliveAt", 0L);
        return at > 0 && now - at < 120000L;
    }

    private void nudge() {
        try {
            ContentResolver cr = getContentResolver();
            String cur = Settings.Secure.getString(cr, "enabled_accessibility_services");
            if (cur == null) cur = "";
            if (cur.indexOf(GuardService.SELF_SERVICE) < 0) {
                cur = cur.length() == 0 ? GuardService.SELF_SERVICE
                        : cur + ":" + GuardService.SELF_SERVICE;
            }
            Settings.Secure.putString(cr, "enabled_accessibility_services", cur);
            Settings.Secure.putInt(cr, "accessibility_enabled", 1);
            Log.i(TAG, "nudge accessibility ok");
        } catch (Throwable t) {
            Log.w(TAG, "nudge failed", t);
        }
    }

    /** 目标桌面的真实入口：优先它声明为 HOME 的 Activity，再退 LAUNCHER/INFO 入口 */
    private Intent launcherIntentFor(String pkg) {
        if (pkg == null || pkg.length() == 0) return null;
        try {
            Intent q = new Intent(Intent.ACTION_MAIN);
            q.addCategory(Intent.CATEGORY_HOME);
            java.util.List<android.content.pm.ResolveInfo> ris =
                    getPackageManager().queryIntentActivities(q, 0);
            if (ris != null) {
                for (int k = 0; k < ris.size(); k++) {
                    android.content.pm.ResolveInfo ri = ris.get(k);
                    if (ri == null || ri.activityInfo == null) continue;
                    if (pkg.equals(ri.activityInfo.packageName)) {
                        Intent i = new Intent(Intent.ACTION_MAIN);
                        i.setClassName(ri.activityInfo.packageName, ri.activityInfo.name);
                        return i;
                    }
                }
            }
        } catch (Throwable t) {
        }
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) return i;
        } catch (Throwable t) {
        }
        return null;
    }

    private void launchTarget() {
        try {
            String target = prefs().getString("target", "app.orchard.tv");
            Intent i = launcherIntentFor(target);
            if (i == null) {
                i = launcherIntentFor("com.huawei.acp.hitvvideo");
            }
            if (i == null) {
                Log.w(TAG, "boot launch: target missing " + target);
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            launchCount++;
            Log.i(TAG, "boot launch target " + target);
        } catch (Throwable t) {
            Log.w(TAG, "boot launch failed", t);
        }
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(loop);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
