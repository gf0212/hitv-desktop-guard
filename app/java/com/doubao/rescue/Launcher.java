package com.doubao.rescue;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;

import java.util.HashMap;

/**
 * 统一的「起应用」入口：优先 HOME Activity，再退 LAUNCHER 入口。
 * 结果按包名缓存（ComponentName），避免每次拉起都去枚举 PackageManager。
 */
public final class Launcher {

    private static final HashMap<String, ComponentName> CACHE = new HashMap<String, ComponentName>();

    private Launcher() {
    }

    /** 清掉缓存（装/卸应用、或解析结果失效时用） */
    public static void invalidate(String pkg) {
        if (pkg == null) CACHE.clear();
        else CACHE.remove(pkg);
    }

    public static Intent intentFor(Context c, String pkg) {
        if (c == null || pkg == null || pkg.length() == 0) return null;
        Intent q;
        try {
            ComponentName hit = CACHE.get(pkg);
            if (hit != null) {
                q = new Intent(Intent.ACTION_MAIN);
                q.setComponent(hit);
                return q;
            }
            q = new Intent(Intent.ACTION_MAIN);
            q.addCategory(Intent.CATEGORY_HOME);
            java.util.List<ResolveInfo> ris = c.getPackageManager().queryIntentActivities(q, 0);
            if (ris != null) {
                for (int i = 0; i < ris.size(); i++) {
                    ResolveInfo ri = ris.get(i);
                    if (ri == null || ri.activityInfo == null) continue;
                    if (!pkg.equals(ri.activityInfo.packageName)) continue;
                    ComponentName cn = new ComponentName(ri.activityInfo.packageName,
                            ri.activityInfo.name);
                    CACHE.put(pkg, cn);
                    q = new Intent(Intent.ACTION_MAIN);
                    q.setComponent(cn);
                    return q;
                }
            }
        } catch (Throwable t) {
        }
        try {
            Intent i = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                if (i.getComponent() != null) CACHE.put(pkg, i.getComponent());
                return i;
            }
        } catch (Throwable t) {
        }
        return null;
    }

    /**
     * 直接起。返回是否真的发出去了。
     * newTask=true 时加 FLAG_ACTIVITY_NEW_TASK（Service/BroadcastReceiver 里必须加）。
     */
    public static boolean start(Context c, String pkg, boolean newTask) {
        try {
            Intent i = intentFor(c, pkg);
            if (i == null) return false;
            if (newTask) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 这个包现在装没装（缓存里没有也会再解析一次） */
    public static boolean installed(Context c, String pkg) {
        if (c == null || pkg == null || pkg.length() == 0) return false;
        if (CACHE.containsKey(pkg)) return true;
        return intentFor(c, pkg) != null;
    }
}
