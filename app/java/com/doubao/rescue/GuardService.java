package com.doubao.rescue;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.view.KeyEvent;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

public class GuardService extends AccessibilityService {

    public static final String ORIGIN = "com.huawei.acp.hitvvideo";
    public static final String SELF = "com.doubao.rescue";
    public static final String SELF_SERVICE = "com.doubao.rescue/com.doubao.rescue.GuardService";
    public static final String RESCUE = "com.doubao.rescue";

    private static final String TAG = "DoubaoGuard";
    /** 讯飞那两个无障碍插件会吞掉遥控按键（只留电源键能用），一律从列表里摘掉 */
    private static final String IF_PREFIX = "com.iflytek.xiri";
    /** 清洗节流：固件/讯飞自己会把条目写回来，但别跟它对写到发热 */
    private static final long PURGE_GAP_MS = 10000L;
    private static final int MODE_ONCE = 0;
    private static final int MODE_ALWAYS = 1;

    /** 轮询间隔：看前台是哪个包 */
    private static final long POLL_MS = 1000L;
    /** 灭屏（待机）时完全停轮询，亮屏再接着跑 */
    private boolean screenOn = true;
    private BroadcastReceiver screenRx = null;
    /** 仅开机一次模式：开跑多久后停止轮询 */
    private static final long ONCE_STOP_AFTER_MS = 45000L;
    /** 可用内存低于这个值就当作可能卡死，先修复再拉起 */
    private static final long MEM_TIGHT_BYTES = 300L * 1024L * 1024L;
    /** 修复后等多久再重新拉起目标桌面 */
    private static final long REPAIR_WAIT_MS = 3000L;
    /** 同一个原厂桌面反复出现时的最短重试间隔，防抖 */
    private static final long DEBOUNCE_MS = 1500L;

    private static final int ST_IDLE = 0;
    private static final int ST_GUARD = 2;
    private static final int ST_STOP = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());

    private int state = ST_IDLE;
    private boolean pending = false;
    private long firstOriginAt = 0L;
    private long lastLaunchAt = 0L;
    private long startedAt = 0L;
    private long lastBeatAt = 0L;
    private long lastPurgeAt = 0L;
    /**
     * 刚绑定成功 / 刚切换无障碍开关的这几秒里，焦点窗口还在切、包名可能读到错的，
     * 这时一律不下手，否则会出现「点一下开关，急救界面被自己的桌面顶掉」。
     */
    private static final long SUPPRESS_MS = 3000L;
    private long suppressAt = 0L;

    private long suppressUntil() {
        long a = suppressAt;
        long b = 0L;
        try {
            b = prefs().getLong("suppressUntil", 0L);
        } catch (Throwable t) {
        }
        return a > b ? a : b;
    }
    /** 心跳间隔：闹钟看门狗靠它判断服务是否还活着 */
    private static final long BEAT_MS = 15000L;

    private final Runnable loop = new Runnable() {
        public void run() {
            try {
                tick();
            } catch (Throwable t) {
                Log.w(TAG, "tick error", t);
            }
            if (state != ST_STOP) {
                // 亮屏 1 秒一跳；灭屏但还在放声音就 5 秒一跳（只为了压住声音）
                handler.postDelayed(this, screenOn ? POLL_MS : 5000L);
            }
        }
    };

    /** 看到原厂桌面后，延迟到期执行 */
    private final Runnable launchRun = new Runnable() {
        public void run() {
            pending = false;
            try {
                doLaunch();
            } catch (Throwable t) {
                Log.w(TAG, "launch run failed", t);
            }
        }
    };

    /** 吞掉 HOME 之后的动作：全部脱离按键回调执行 */
    private final Runnable homeSwallow = new Runnable() {
        public void run() {
            try {
                if (prefs().getInt("enable", 1) != 1) return;
                String target = prefs().getString("target", "app.orchard.tv");
                Log.i(TAG, "HOME swallowed -> launch " + target);
                // 吞掉 HOME 后视频 App 会继续在后台放声音，抢一下音频焦点让它停
                AudioHold.hold(GuardService.this);
                launchTarget(target);
                scheduleClean(GuardService.this, target);
                scheduleAudioCheck(GuardService.this, target);
                scheduleVerify(GuardService.this, target);
            } catch (Throwable t) {
                Log.w(TAG, "home swallow failed", t);
            }
        }
    };

    /**
     * 白名单化：列表里只留自研守护，其它任何无障碍服务一律摘掉。
     * 这个固件（5.1.1 / CIBN）上，只要有一个「能吞按键」的服务绑着（讯飞插件、Halo 的
     * LiteHomeGuard 都算），真实遥控按键就会被它吃掉，只剩电源键能用；adb 注入不受影响，
     * 所以看起来像"遥控坏了"。我们自己只吞 HOME，是安全的。
     */
    public static boolean enforceSelfOnly(Context ctx) {
        try {
            if (ctx.getSharedPreferences("guard", Context.MODE_PRIVATE).getInt("enable", 1) != 1) {
                return false;
            }
            android.content.ContentResolver cr = ctx.getContentResolver();
            String cur = android.provider.Settings.Secure.getString(cr,
                    "enabled_accessibility_services");
            if (cur == null) cur = "";
            if (cur.trim().equals(SELF_SERVICE)) return false;
            android.provider.Settings.Secure.putString(cr,
                    "enabled_accessibility_services", SELF_SERVICE);
            android.provider.Settings.Secure.putInt(cr, "accessibility_enabled", 1);
            Log.i(TAG, "whitelist accessibility (was " + cur + ")");
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "whitelist failed", t);
            return false;
        }
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("guard", MODE_PRIVATE);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        Log.i(TAG, "service connected");
        try {
            prefs().edit().putLong("aliveAt", System.currentTimeMillis()).apply();
        } catch (Throwable t) {
        }
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info != null) {
                info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
                setServiceInfo(info);
                Log.i(TAG, "filter key events requested");
                prefs().edit().putInt("filterOn", 1).apply();
            }
        } catch (Throwable t) {
            Log.w(TAG, "request filter key failed", t);
            try {
                prefs().edit().putInt("filterOn", 0).apply();
            } catch (Throwable t2) {
            }
        }
        if (enforceSelfOnly(this)) OpLog.add(this, "清理其它无障碍");
        OpLog.add(this, "守护已绑定");
        state = ST_GUARD;
        pending = false;
        firstOriginAt = 0L;
        startedAt = System.currentTimeMillis();
        lastBeatAt = startedAt;
        suppressAt = startedAt + SUPPRESS_MS;
        scheduleWatchdog(this);
        handler.removeCallbacks(loop);
        handler.removeCallbacks(launchRun);
        watchScreen();
        if (screenOn) handler.postDelayed(loop, 400L);
        else Log.i(TAG, "screen off at bind, polling paused");
    }

    /** 盯着亮灭屏：灭屏停轮询，亮屏恢复（待机期间只有看门狗闹钟在走） */
    private void watchScreen() {
        if (screenRx != null) return;
        try {
            screenOn = isScreenOn(this);
            screenRx = new BroadcastReceiver() {
                public void onReceive(Context c, Intent i) {
                    if (i == null || i.getAction() == null) return;
                    boolean on = Intent.ACTION_SCREEN_ON.equals(i.getAction());
                    screenOn = on;
                    handler.removeCallbacks(loop);
                    if (!on && musicActive()) {
                        Log.i(TAG, "screen off but audio playing, keep polling slow");
                        handler.postDelayed(loop, 5000L);
                        return;
                    }
                    if (on) {
                        Log.i(TAG, "screen on, resume polling");
                        // 亮屏立刻把看门狗拉回 2 秒节奏：待机期掉的无障碍绑定要尽快补回来
                        GuardService.scheduleWatchdog(GuardService.this);
                        handler.postDelayed(loop, 600L);
                    } else {
                        Log.i(TAG, "screen off, pause polling");
                    }
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            registerReceiver(screenRx, f);
        } catch (Throwable t) {
            Log.w(TAG, "watchScreen failed", t);
        }
    }

    /** 现在有没有音频在播（灭屏后还在放声音的话不能完全停工） */
    private boolean musicActive() {
        return musicActive(this);
    }

    public static boolean musicActive(Context c) {
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    c.getSystemService(Context.AUDIO_SERVICE);
            return am != null && am.isMusicActive();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isScreenOn(Context c) {
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    c.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return true;
            return pm.isScreenOn();
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 吞掉 HOME 键：直接回三方桌面，不让系统把原厂桌面切到前台
     * （原厂桌面一进前台，固件就会执行 kill no need app，把我们和三方桌面一起清掉）
     */
    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event == null || state == ST_STOP) return false;
        if (prefs().getInt("enable", 1) != 1) return false;
        if (event.getKeyCode() != KeyEvent.KEYCODE_HOME) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN) return true;
        if (event.getAction() == KeyEvent.ACTION_UP) {
            // 只在这里吞键并立刻返回：过滤按键的回调一旦拖住，整条输入链都会卡，
            // 所以抢音频、起 Activity、排闹钟全部丢到主线程队列里做
            lastLaunchAt = System.currentTimeMillis();
            handler.post(homeSwallow);
            return true;
        }
        return false;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (state == ST_STOP) return;
        if (event != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            try {
                tick();
            } catch (Throwable t) {
                Log.w(TAG, "event tick error", t);
            }
        }
    }

    /**
     * 只判断一件事：前台是不是原厂桌面。是就等 delay 秒后拉起目标桌面。
     * 不再要求「桌面稳定 N 次」，看到就计时。
     */
    private void tick() {
        if (state == ST_STOP) return;
        if (prefs().getInt("enable", 1) != 1) {
            // 急救总开关关掉：只维持心跳，什么都不做
            beat();
            return;
        }
        beat();
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastPurgeAt > PURGE_GAP_MS) {
            lastPurgeAt = nowMs;
            if (enforceSelfOnly(this)) OpLog.add(this, "清理其它无障碍");
        }
        if (prefs().getInt("mode", MODE_ALWAYS) == MODE_ONCE
                && System.currentTimeMillis() - startedAt > ONCE_STOP_AFTER_MS) {
            Log.i(TAG, "once mode finished, stop polling");
            state = ST_STOP;
            handler.removeCallbacks(loop);
            return;
        }

        // 待机且没声音：什么都不判定；待机但还有声音在放，继续跑（压声音用）
        if (!screenOn && !musicActive()) return;
        String pkg = foregroundPackage();
        if (pkg == null || SELF.equals(pkg)) return;
        // 刚绑定 / 刚改开关的抑制期内只看不干，避免把急救界面顶掉
        if (System.currentTimeMillis() < suppressUntil()) return;

        String target = prefs().getString("target", "app.orchard.tv");
        if (target == null || target.length() == 0 || target.equals(SELF)) return;
        // 目标被设成原厂桌面时啥也不干：否则会把原厂桌面自己反复拉起，形成死循环
        if (ORIGIN.equals(target)) return;

        if (ORIGIN.equals(pkg)) {
            if (firstOriginAt == 0L) {
                firstOriginAt = System.currentTimeMillis();
                Log.i(TAG, "origin desktop appeared (+" + (firstOriginAt - startedAt) + "ms)");
            }
            if (!pending && System.currentTimeMillis() - lastLaunchAt > DEBOUNCE_MS) {
                int delay = prefs().getInt("delay", 2);
                if (delay < 0) delay = 0;
                pending = true;
                Log.i(TAG, "schedule launch in " + delay + "s");
                handler.postDelayed(launchRun, delay * 1000L);
            }
            return;
        }

        if (target.equals(pkg)) {
            // 已经在三方桌面：继续压住后台播放的声音
            AudioHold.hold(this);
        } else if (!ORIGIN.equals(pkg)) {
            // 用户主动打开了别的 App（播放器等），把焦点还回去
            AudioHold.release();
        }

        if (target.equals(pkg) && firstOriginAt > 0L) {
            long cost = System.currentTimeMillis() - firstOriginAt;
            prefs().edit().putLong("lastBootMs", cost).apply();
            Log.i(TAG, "target reached, origin->target " + cost + "ms");
            firstOriginAt = 0L;
        }
    }

    /** 延迟到期：确认还在原厂桌面，内存正常就直接拉起，吃紧就先修复再拉 */
    private void doLaunch() {
        String fg = foregroundPackage();
        if (fg == null || !ORIGIN.equals(fg)) {
            Log.i(TAG, "skip launch, foreground now " + fg);
            return;
        }
        String target = prefs().getString("target", "app.orchard.tv");
        long avail = availMemBytes();
        if (prefs().getBoolean("storm", true) && avail > 0 && avail < MEM_TIGHT_BYTES) {
            int delay = prefs().getInt("delay", 2);
            int next = Math.min(delay + 2, 15);
            prefs().edit().putInt("delay", next).apply();
            Log.w(TAG, "mem tight avail=" + (avail / 1048576) + "MB -> repair, delay "
                    + delay + "s -> " + next + "s");
            repairThenRelaunch(target);
            return;
        }
        lastLaunchAt = System.currentTimeMillis();
        OpLog.add(this, "原厂→拉起桌面");
        launchTarget(target);
        scheduleVerify(this, target);
    }

    /** 内存吃紧：走闹钟做「重绑无障碍 + 3 秒后重新拉起」，本进程被杀也不丢 */
    private void repairThenRelaunch(String target) {
        try {
            android.app.AlarmManager am =
                    (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
            Intent i = new Intent(this, AlarmReceiver.class);
            i.putExtra("step", 9);
            i.putExtra("target", target);
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(this, 91, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(android.app.AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + REPAIR_WAIT_MS, pi);
            Log.i(TAG, "repair alarm set, relaunch in " + (REPAIR_WAIT_MS / 1000L) + "s");
        } catch (Throwable t) {
            Log.w(TAG, "repair alarm failed", t);
            lastLaunchAt = System.currentTimeMillis();
            launchTarget(target);
        }
    }

    /** 掉线立刻清零心跳，看门狗下一轮就能发现 */
    private void clearBeat() {
        try {
            prefs().edit().putLong("aliveAt", 0L).putInt("filterOn", 0).apply();
        } catch (Throwable t) {
        }
    }

    private void beat() {
        long now = System.currentTimeMillis();
        if (now - lastBeatAt < BEAT_MS) return;
        lastBeatAt = now;
        try {
            prefs().edit().putLong("aliveAt", now).apply();
        } catch (Throwable t) {
        }
    }

    /** 回桌面 2.5 秒后看一眼还有没有声音在放（有的播放器不认音频焦点） */
    public static void scheduleAudioCheck(android.content.Context ctx, String target) {
        try {
            android.app.AlarmManager am =
                    (android.app.AlarmManager) ctx.getSystemService(ALARM_SERVICE);
            Intent i = new Intent(ctx, AlarmReceiver.class);
            i.putExtra("step", AlarmReceiver.STEP_AUDIO_CHECK);
            i.putExtra("target", target);
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, 141, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(android.app.AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + 2500L, pi);
        } catch (Throwable t) {
            Log.w(TAG, "audio check alarm failed", t);
        }
    }

    /** 回桌面后 800ms 清一遍后台（等刚才那个 App 真正退到后台，才好杀） */
    public static void scheduleClean(android.content.Context ctx, String target) {
        try {
            android.app.AlarmManager am =
                    (android.app.AlarmManager) ctx.getSystemService(ALARM_SERVICE);
            Intent i = new Intent(ctx, AlarmReceiver.class);
            i.putExtra("step", AlarmReceiver.STEP_CLEAN);
            i.putExtra("target", target);
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, 131, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(android.app.AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + 800L, pi);
        } catch (Throwable t) {
            Log.w(TAG, "clean alarm failed", t);
        }
    }

    /** 拉起后 6 秒复核：原厂桌面自己会清后台，把我们刚拉起的桌面一起杀掉，靠闹钟再补一刀 */
    public static void scheduleVerify(android.content.Context ctx, String target) {
        try {
            android.app.AlarmManager am =
                    (android.app.AlarmManager) ctx.getSystemService(ALARM_SERVICE);
            Intent i = new Intent(ctx, AlarmReceiver.class);
            i.putExtra("step", 11);
            i.putExtra("target", target);
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, 111, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(android.app.AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + 6000L, pi);
        } catch (Throwable t) {
            Log.w(TAG, "verify alarm failed", t);
        }
    }

    /** 挂一个 2 分钟一次的看门狗；服务被系统杀掉后靠它自动重绑 */
    public static void scheduleWatchdog(android.content.Context ctx) {
        try {
            android.app.AlarmManager am =
                    (android.app.AlarmManager) ctx.getSystemService(ALARM_SERVICE);
            Intent i = new Intent(ctx, AlarmReceiver.class);
            i.putExtra("step", AlarmReceiver.STEP_WATCHDOG);
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, 200, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            // 单发，触发后由 AlarmReceiver 自己续下一次
            am.set(android.app.AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + 2000L, pi);
        } catch (Throwable t) {
            Log.w(TAG, "watchdog schedule failed", t);
        }
    }

    private long availMemBytes() {
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi =
                    new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.availMem;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private String foregroundPackage() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return null;
            String pkg = root.getPackageName() == null ? null : root.getPackageName().toString();
            root.recycle();
            return pkg;
        } catch (Throwable t) {
            return null;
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

    private void launchTarget(String target) {
        try {
            Intent i = launcherIntentFor(target);
            if (i == null) {
                // 目标桌面入口找不到（可能被卸载或只声明 HOME），退回原厂桌面
                i = launcherIntentFor(ORIGIN);
            }
            if (i == null) {
                Log.w(TAG, "target not installed: " + target);
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            Log.i(TAG, "launch " + target);
        } catch (Throwable t) {
            Log.w(TAG, "launch failed", t);
        }
    }

    /** 风暴刹车：停轮询、关闭自身无障碍、拉起急救 */
    private void brake() {
        state = ST_STOP;
        Log.w(TAG, "STORM detected -> brake");
        try {
            SharedPreferences p = prefs();
            p.edit().putBoolean("stormHit", true).apply();
        } catch (Throwable t) {
        }
        disableSelf();
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(RESCUE);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            }
        } catch (Throwable t) {
            Log.w(TAG, "rescue start failed", t);
        }
        try {
            Toast.makeText(this, "检测到桌面争抢，守护已自动停止", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
        }
    }

    private void disableSelf() {
        try {
            ContentResolver cr = getContentResolver();
            String cur = Settings.Secure.getString(cr, "enabled_accessibility_services");
            if (cur == null) return;
            String[] parts = cur.split(":");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                String p = parts[i];
                if (p == null || p.length() == 0) continue;
                if (p.equals(SELF_SERVICE)) continue;
                if (sb.length() > 0) sb.append(':');
                sb.append(p);
            }
            Settings.Secure.putString(cr, "enabled_accessibility_services", sb.toString());
        } catch (Throwable t) {
            Log.w(TAG, "disableSelf failed", t);
        }
    }

    @Override
    public void onInterrupt() {
        state = ST_STOP;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        state = ST_STOP;
        clearBeat();
        handler.removeCallbacks(loop);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        state = ST_STOP;
        clearBeat();
        handler.removeCallbacks(loop);
        try {
            if (screenRx != null) unregisterReceiver(screenRx);
        } catch (Throwable t) {
        }
        screenRx = null;
        super.onDestroy();
    }
}
