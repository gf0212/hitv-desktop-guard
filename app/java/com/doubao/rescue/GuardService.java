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

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

public class GuardService extends AccessibilityService {

    public static final String ORIGIN = "com.huawei.acp.hitvvideo";
    public static final String SELF = "com.doubao.rescue";
    public static final String SELF_SERVICE = "com.doubao.rescue/com.doubao.rescue.GuardService";

    private static final String TAG = "DoubaoGuard";
    /** 最近一次看到的前台包名：给闹钟看门狗等「不在无障碍服务里」的组件复用，省一次 IPC */
    private static volatile String lastFgPkg = null;
    /** 最近一个「非急救自己」的前台应用：急救退出时用它判断能不能退回原应用 */
    private static volatile String lastAppPkg = null;
    /** 无障碍事件里带过来的前台包名，2 秒内有效（比主动读节点树便宜得多） */
    private static volatile String evPkg = null;
    private static volatile long evAt = 0L;
    /** 最近一次「主动读树 / 事件」得到的前台包名 + 时间：稳定状态下复用 1.5 秒，省掉一秒一读树 */
    private static volatile String readPkg = null;
    private static volatile long readAt = 0L;

    public static String lastApp() {
        return lastAppPkg;
    }

    public static String lastFg() {
        return lastFgPkg;
    }

    /** 服务对象本身：界面和闹钟都在同一个进程里，直接看这个字段最准，也比问系统省一次 IPC */
    private static volatile GuardService inst = null;

    /** 守护现在是不是真的绑着（无障碍没掉、服务对象还在） */
    public static boolean isBound() {
        return inst != null;
    }

    /** 讯飞那两个无障碍插件会吞掉遥控按键（只留电源键能用），一律从列表里摘掉 */
    private static final String IF_PREFIX = "com.iflytek.xiri";
    /** 清洗节流：固件/讯飞自己会把条目写回来，但别跟它对写到发热 */
    private static final long PURGE_GAP_MS = 10000L;
    private static final int MODE_ONCE = 0;
    private static final int MODE_ALWAYS = 1;

    /** 轮询间隔：看前台是哪个包 */
    private static final long POLL_MS = 1000L;
    /** 刚亮屏/刚绑定的头一段用快节拍扫前台，别让「发现原厂桌面」白等最多 1 秒 */
    private static final long POLL_FAST_MS = 300L;
    private static final long WAKE_FAST_MS = 15000L;
    /** 灭屏（待机）时完全停轮询，亮屏再接着跑 */
    private boolean screenOn = true;
    /** 快节拍窗口的截止时间（只在亮屏/唤醒后的一小段时间内有效） */
    private long wakeFastUntil = 0L;
    /** 记录「上一次是灭屏」，用来区分真正的待机唤醒和普通亮屏 */
    private boolean wasScreenOff = false;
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
                // 亮屏 1 秒一跳；灭屏就不再起床（靠 SCREEN_ON 广播叫醒），
                // 只有「灭屏但还在放声音」才保持 5 秒慢速压声音
                if (screenOn) {
                    handler.postDelayed(this, fastPolling() ? POLL_FAST_MS : POLL_MS);
                } else if (musicActive()) {
                    handler.postDelayed(this, 5000L);
                } else if (armed) {
                    // 自启动这一轮还没走完，灭屏也继续（用户可能刚开机就把电视关了）
                    handler.postDelayed(this, POLL_MS);
                }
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

    // ---------- 开机 / 待机唤醒 后自动打开应用 ----------
    // 只有这两个时机会「武装」一轮；按 HOME、退出应用、切桌面等一律不触发。

    private static final long APP_ARM_TIMEOUT_MS = 40000L;
    private static final long APP_PROBE_MS = 500L;
    private static final long APP_AFTER_DESK_MS = 800L;
    private static final long APP_VERIFY_MS = 6000L;

    private boolean armed = false;
    /** 目标桌面连续被看到几次（500ms 一次），2 次算「绘制完成、稳住了」 */
    private int deskHits = 0;
    private int appTries = 0;
    private long armedAt = 0L;
    private boolean launchPosted = false;

    private final Runnable appProbe = new Runnable() {
        public void run() {
            try {
                checkAppRound();
            } catch (Throwable t) {
                Log.w(TAG, "app probe error", t);
            }
        }
    };

    private final Runnable appLaunchRun = new Runnable() {
        public void run() {
            try {
                launchAppNow();
            } catch (Throwable t) {
                Log.w(TAG, "app launch error", t);
            }
        }
    };

    private final Runnable appVerify = new Runnable() {
        public void run() {
            try {
                verifyApp();
            } catch (Throwable t) {
                Log.w(TAG, "app verify error", t);
            }
        }
    };

    /** 现在是不是处在「快节拍」窗口：刚亮屏那几秒 */
    private boolean fastPolling() {
        return wakeFastUntil > 0L && System.currentTimeMillis() < wakeFastUntil;
    }

    /** 打开快节拍窗口（亮屏 / 刚绑定都用一下），过一会儿自动回落成 1 秒 */
    private void openFastWindow() {
        wakeFastUntil = System.currentTimeMillis() + WAKE_FAST_MS;
    }

    /** 武装一轮。只在开机时调用（待机唤醒触发已按用户要求去掉） */
    private void armAppRound() {
        try {
            String app = prefs().getString("atApp", "");
            if (app == null || app.length() == 0) return;
            if (!Launcher.installed(this, app)) {
                OpLog.add(this, "自启动应用不见了，跳过");
                Launcher.invalidate(app);
                return;
            }
            armed = true;
            deskHits = 0;
            appTries = 0;
            launchPosted = false;
            armedAt = System.currentTimeMillis();
            handler.removeCallbacks(appProbe);
            handler.postDelayed(appProbe, APP_PROBE_MS);
            Log.i(TAG, "auto app armed " + app);
            OpLog.add(this, "开机自启动 已就绪");
        } catch (Throwable t) {
        }
    }

    private void disarmAppRound() {
        armed = false;
        deskHits = 0;
        launchPosted = false;
        handler.removeCallbacks(appProbe);
        handler.removeCallbacks(appLaunchRun);
        handler.removeCallbacks(appVerify);
    }

    /** 500ms 看一眼：目标桌面稳住了就在 800ms 后开应用；25 秒没等到就放弃 */
    private void checkAppRound() {
        if (!armed) return;
        long now = System.currentTimeMillis();
        if (now - armedAt > APP_ARM_TIMEOUT_MS) {
            Log.i(TAG, "auto app timeout");
            OpLog.add(this, "自启动超时放弃");
            disarmAppRound();
            return;
        }
        String app = prefs().getString("atApp", "");
        String target = prefs().getString("target", "app.orchard.tv");
        if (app == null || app.length() == 0) {
            disarmAppRound();
            return;
        }
        String fg = foregroundPackage();
        if (app.equals(fg)) {
            Log.i(TAG, "auto app already in front");
            disarmAppRound();
            return;
        }
        if (target.equals(fg)) {
            deskHits++;
            if (deskHits >= 2 && !launchPosted) {
                launchPosted = true;
                handler.postDelayed(appLaunchRun, APP_AFTER_DESK_MS);
                return;
            }
        } else if (deskHits > 0) {
            // 唤醒时固件会在原厂桌面和三方桌面之间来回抢前台，一次没对上就清零会永远等不到；
            // 改成衰减：短暂被抢就等它回来，长时间不在桌面才归零
            deskHits--;
        }
        handler.postDelayed(appProbe, APP_PROBE_MS);
    }

    private void launchAppNow() {
        if (!armed) return;
        String app = prefs().getString("atApp", "");
        String target = prefs().getString("target", "app.orchard.tv");
        if (app == null || app.length() == 0) {
            disarmAppRound();
            return;
        }
        String fg = foregroundPackage();
        if (app.equals(fg)) {
            disarmAppRound();
            return;
        }
        // 只在「桌面在前台」时下手：绝不把用户正在用的应用顶掉
        if (!target.equals(fg)) {
            launchPosted = false;
            deskHits = 0;
            handler.postDelayed(appProbe, APP_PROBE_MS);
            return;
        }
        appTries++;
        boolean ok = Launcher.start(this, app, true);
        Log.i(TAG, "auto app launch #" + appTries + " " + app + " ok=" + ok);
        if (!ok) {
            OpLog.add(this, "自启动拉起失败");
            disarmAppRound();
            return;
        }
        OpLog.add(this, "开机自启动 " + appName(app));
        handler.postDelayed(appVerify, APP_VERIFY_MS);
    }

    /** 6 秒后确认：没进前台就再拉一次，总共最多两次 */
    private void verifyApp() {
        if (!armed) return;
        String app = prefs().getString("atApp", "");
        if (app == null || app.length() == 0) {
            disarmAppRound();
            return;
        }
        String fg = foregroundPackage();
        if (SELF.equals(fg)) {
            // 用户已经进急救了：别再拉起应用抢他的前台
            Log.i(TAG, "auto app verify skipped, rescue ui foreground");
            disarmAppRound();
            return;
        }
        if (app.equals(fg)) {
            disarmAppRound();
            return;
        }
        if (appTries >= 2) {
            Log.i(TAG, "auto app retry exhausted");
            disarmAppRound();
            return;
        }
        launchPosted = false;
        deskHits = 0;
        handler.postDelayed(appProbe, APP_PROBE_MS);
    }

    /** 包名换成给人看的名字（日志用） */
    static String appName(Context c, String pkg) {
        try {
            android.content.pm.ApplicationInfo ai = c.getPackageManager().getApplicationInfo(pkg, 0);
            CharSequence l = c.getPackageManager().getApplicationLabel(ai);
            if (l != null && l.length() > 0) return l.toString();
        } catch (Throwable t) {
        }
        return pkg;
    }

    private String appName(String pkg) {
        return appName(this, pkg);
    }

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
        inst = this;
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
        // 开机首次绑定：武装「开机自启动」这一轮。
        // 用 bootAt 去重，看门狗后续的重绑不会再触发一次
        try {
            SharedPreferences p = prefs();
            long bootAt = p.getLong("bootAt", 0L);
            long doneFor = p.getLong("appRoundFor", 0L);
            if (bootAt > 0L && bootAt != doneFor) {
                p.edit().putLong("appRoundFor", bootAt).apply();
                armAppRound();
            }
        } catch (Throwable t) {
        }
        handler.removeCallbacks(loop);
        handler.removeCallbacks(launchRun);
        watchScreen();
        openFastWindow();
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
                    handleScreenChange(on);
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

    /**
     * 亮灭屏统一入口：广播和看门狗校对都走这里。
     * 广播是动态注册的，进程被杀就收不到，所以看门狗每跳会主动核对一次状态再喂进来，
     * 这样「广播丢了导致永远停在停工」这个死角就不存在了。
     */
    private void handleScreenChange(boolean on) {
        if (on == screenOn) return;
        screenOn = on;
        handler.removeCallbacks(loop);
        if (!on && musicActive()) {
            Log.i(TAG, "screen off but audio playing, keep polling slow");
            handler.postDelayed(loop, 5000L);
            return;
        }
        if (on) {
            Log.i(TAG, "screen on, resume polling");
            // 亮屏立刻把看门狗拉回正常节奏：待机期掉的无障碍绑定要尽快补回来
            GuardService.scheduleWatchdog(this);
            handler.postDelayed(loop, 600L);
            openFastWindow();
            wasScreenOff = false;
        } else {
            wasScreenOff = true;
            Log.i(TAG, "screen off, pause polling");
        }
    }

    /** 给闹钟看门狗用：它每跳自己核对一次亮灭屏，广播丢了也不会一直停工 */
    public static void notifyScreenState(boolean on) {
        GuardService s = inst;
        if (s == null) return;
        try {
            s.handleScreenChange(on);
        } catch (Throwable t) {
            Log.w(TAG, "sync screen failed", t);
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
            // 顺手把前台包名缓存下来：后面 1 秒一跳的判定直接读缓存，不必再构建节点树
            try {
                CharSequence p = event.getPackageName();
                if (p != null) {
                    evPkg = p.toString();
                    evAt = System.currentTimeMillis();
                    lastFgPkg = evPkg;
                    if (!SELF.equals(evPkg)) lastAppPkg = evPkg;
                }
            } catch (Throwable t) {
            }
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
        lastFgPkg = pkg;
        if (pkg == null || SELF.equals(pkg)) return;
        lastAppPkg = pkg;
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
                // 唤醒是热启动：固件已经把原厂桌面画完了，不用像冷开机那样等满；
                // 压到 1 秒，被固件清掉的话 2.6 秒那一下复核会立刻补拉
                if (fastPolling() && delay > 1) delay = 1;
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

    /**
     * 拉起后复核：原厂桌面会清一次后台，把我们刚拉起的桌面一起杀掉。
     * 原来是 6 秒后才补一刀，屏幕就白等 6 秒；改成 2.6 秒先查一次（桌面没起来就立刻补拉），
     * 7 秒再查一次兜底。
     */
    public static void scheduleVerify(android.content.Context ctx, String target) {
        scheduleVerifyAt(ctx, target, 2600L, 111);
        scheduleVerifyAt(ctx, target, 7000L, 112);
    }

    private static void scheduleVerifyAt(android.content.Context ctx, String target,
                                        long afterMs, int req) {
        try {
            android.app.AlarmManager am =
                    (android.app.AlarmManager) ctx.getSystemService(ALARM_SERVICE);
            Intent i = new Intent(ctx, AlarmReceiver.class);
            i.putExtra("step", 11);
            i.putExtra("target", target);
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, req, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(android.app.AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + afterMs, pi);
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
        // 无障碍事件刚带过来的包名（2 秒内有效）直接复用，省掉一次读节点树的跨进程开销；
        // 超过 2 秒或没收到事件时才主动读一次兜底
        long now = System.currentTimeMillis();
        String ev = evPkg;
        if (ev != null && now - evAt < 2000L) {
            readPkg = ev;
            readAt = now;
            return ev;
        }
        // 兜底读树是最贵的一步：快节拍窗口（开机/唤醒那十几秒）每次都读，保证发现原厂桌面够快；
        // 稳定状态下 1.5 秒内的结果直接复用，切窗口主要靠上面的事件，不会漏
        if (!fastPolling() && readPkg != null && now - readAt < 1500L) return readPkg;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return null;
            String pkg = root.getPackageName() == null ? null : root.getPackageName().toString();
            root.recycle();
            readPkg = pkg;
            readAt = now;
            return pkg;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 目标桌面的真实入口：优先它声明为 HOME 的 Activity，再退 LAUNCHER/INFO 入口 */
    private Intent launcherIntentFor(String pkg) {
        return Launcher.intentFor(this, pkg);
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

    @Override
    public void onInterrupt() {
        state = ST_STOP;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        state = ST_STOP;
        inst = null;
        clearBeat();
        handler.removeCallbacks(loop);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        state = ST_STOP;
        inst = null;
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
