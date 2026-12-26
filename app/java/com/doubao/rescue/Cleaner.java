package com.doubao.rescue;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.List;

/**
 * 回桌面后清后台：把除「目标桌面 / 原厂桌面 / 系统应用 / 自己」之外的第三方应用进程干掉。
 * 起因：有的播放器（NTV）吞掉 HOME 后不会自己停，声音一直在后台放，还会占着音频焦点把别的 App 也弄哑。
 * 用 ActivityManager.killBackgroundProcesses（KILL_BACKGROUND_PROCESSES 是普通权限，装包即得）。
 */
public class Cleaner {

    private static final String TAG = "DoubaoGuard";

    private static int forced = 0;

    /** 优先用隐藏 API forceStopPackage（要 FORCE_STOP_PACKAGES 权限），不行退回 killBackgroundProcesses */
    private static void killOne(ActivityManager am, String p) {
        try {
            Method m = ActivityManager.class.getMethod("forceStopPackage", String.class);
            m.invoke(am, p);
            forced++;
            return;
        } catch (Throwable t) {
            // 没权限或方法不存在，走普通杀后台
        }
        try {
            am.killBackgroundProcesses(p);
        } catch (Throwable t) {
        }
    }

    public static void killOthers(Context ctx, String keepPkg) {
        forced = 0;
        try {
            PackageManager pm = ctx.getPackageManager();
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            if (apps == null) return;
            String self = ctx.getPackageName();
            int n = 0;
            StringBuilder killed = new StringBuilder();
            for (int i = 0; i < apps.size(); i++) {
                ApplicationInfo ai = apps.get(i);
                if (ai == null || ai.packageName == null) continue;
                String p = ai.packageName;
                if (p.equals(self)) continue;
                if (keepPkg != null && p.equals(keepPkg)) continue;
                if (GuardService.ORIGIN.equals(p)) continue;
                // 系统应用、预装应用不动
                if ((ai.flags & (ApplicationInfo.FLAG_SYSTEM
                        | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) continue;
                killOne(am, p);
                n++;
                if (killed.length() < 120) {
                    if (killed.length() > 0) killed.append(',');
                    killed.append(p);
                }
            }
            Log.i(TAG, "clean sweep: kill " + n + " -> " + killed
                    + " forceStop=" + forced);
        } catch (Throwable t) {
            Log.w(TAG, "clean sweep failed", t);
        }
    }
}
