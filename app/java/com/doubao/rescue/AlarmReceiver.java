package com.doubao.rescue;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.util.Log;

/**
 * 开机自愈的执行端。用闹钟串起来，进程被杀也不会丢后续动作。
 * step1 移除本服务 -> step2 加回（触发无障碍管理器重新绑定）
 * step3/4 同样再来一轮并在 step4 拉起目标桌面 -> step5 兜底拉起
 */
public class AlarmReceiver extends BroadcastReceiver {

    private static final String TAG = "DoubaoGuard";
    /** 看门狗：服务心跳断了就重绑无障碍并拉起目标桌面 */
    public static final int STEP_WATCHDOG = 20;
    /** 按 HOME 键后补拉：直接拉起目标桌面，不重绑（避免抖动） */
    public static final int STEP_HOME = 12;
    /** 回桌面后清后台第三方应用 */
    public static final int STEP_CLEAN = 13;
    /** 回桌面 2.5 秒后检查还有没有声音在放 */
    public static final int STEP_AUDIO_CHECK = 14;

    /**
     * 待机时看门狗的间隔：待机期间没活要干，这里只是「保命网」——
     * 万一进程连着无障碍绑定一起被系统清掉，靠它把闹钟链接上。
     * 亮屏广播是动态注册的，服务死了就收不到，所以这张网不能没有。
     */
    // 灭屏期间的保命跳：不能取消（进程被杀要靠它复活），但也没必要 10 分钟才醒一次——
    // 亮屏广播在进程已死时收不到，这一段就是「亮屏后最迟多久恢复」的上限
    private static final long SCREEN_OFF_WD_MS = 180000L;
    /** 看门狗最近一跳的时刻与计数：只放内存，界面直接读，避免每 2 秒写一次盘 */
    public static volatile long lastWdAt = 0L;
    public static volatile int lastWdSeq = 0;
    /** 最近一次补绑/修复的时刻：之后 1 分钟看门狗上紧到 3 秒，稳定后再回 5 秒 */
    private static long lastRepairAt = 0L;
    /** 讯飞无障碍清洗节流（看门狗 2 秒一跳，别每次都读系统设置） */
    private static long lastPurgeAt = 0L;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        int step = intent == null ? 0 : intent.getIntExtra("step", 0);
        try {
            SharedPreferences p = ctx.getSharedPreferences("guard", Context.MODE_PRIVATE);
            if (p.getInt("enable", 1) != 1) {
                // 急救总开关关掉：闹钟链一律不干活，也不续看门狗
                Log.i(TAG, "rescue disabled, skip step " + step);
                return;
            }
            String target = p.getString("target", "app.orchard.tv");
            Log.i(TAG, "alarm step " + step);
            // 待机（灭屏）时除了看门狗续命什么都不做，亮屏后自然恢复
            // 亮屏状态只问一次系统，后面直接用（原来这一跳要问两次，白搭一次 IPC）
            boolean onScreen = GuardService.isScreenOn(ctx);
            boolean screenOn = onScreen || GuardService.musicActive(ctx);   // 灭屏但还在放声音，照常干活
            if (!screenOn && step != STEP_WATCHDOG) {
                // 灭屏期间的开机/回桌面/清后台一类动作全部留到亮屏再做
                Log.i(TAG, "screen off, skip step " + step);
                return;
            }
            switch (step) {
                case STEP_WATCHDOG:
                    lastWdAt = System.currentTimeMillis();
                    if (++lastWdSeq > 100) lastWdSeq = 0;
                    // 每跳自己核对一次亮灭屏并喂给守护：广播丢了也不会一直停工
                    // （亮灭屏上面已经问过一次系统，这里直接复用，不多花一次 IPC）
                    boolean nowOn = onScreen;
                    GuardService.notifyScreenState(nowOn);
                    if (!screenOn) {
                        rearmWatchdog(ctx, SCREEN_OFF_WD_MS);
                        break;
                    }
                    if (lastWdAt - lastPurgeAt > 10000L) {
                        lastPurgeAt = lastWdAt;
                        if (GuardService.enforceSelfOnly(ctx)) OpLog.add(ctx, "清理其它无障碍");
                    }
                    // 急救界面正在前台，或者刚改过无障碍（维护窗口）：这一轮什么都别做，
                    // 否则重绑 / 拉桌面会把急救顶到后台，用户看到的就是「闪退」
                    if (selfUiActive(p) || maintain(p)) {
                        rearmWatchdog(ctx, 3000L);
                        break;
                    }
                    // 服务对象在同一个进程里，先看它最准；没有服务对象时才问系统兜底，
                    // 进程被固件 SIGKILL 时也能立刻发现并重绑 + 拉回三方桌面
                    if (!GuardService.isBound() && !guardRunning(ctx)) {
                        // 刚开机的前 12 秒只补绑、不抢拉桌面：固件在原厂桌面绘制完成那一刻会
                        // 清一次后台，这时候拉三方桌面会被杀掉再重拉，画面抖。桌面交给守护自己的开机链
                        long bootAt = p.getLong("bootAt", 0L);
                        if (bootAt > 0L && System.currentTimeMillis() - bootAt < 12000L) {
                            Log.w(TAG, "watchdog: boot grace, rebind only");
                            OpLog.add(ctx, "看门狗重绑");
                            setMine(ctx, true);
                            rearmWatchdog(ctx, 3000L);
                            break;
                        }
                        Log.w(TAG, "watchdog: guard dead, rebind + relaunch");
                        OpLog.add(ctx, "看门狗重绑");
                        setMine(ctx, true);
                        launch(ctx, target);
                    } else if (!alive(p) && !GuardService.isBound()) {
                        Log.w(TAG, "watchdog: heartbeat stale, rebind + relaunch");
                        OpLog.add(ctx, "看门狗重绑");
                        setMine(ctx, true);
                        launch(ctx, target);
                    } else {
                        Log.i(TAG, "watchdog: guard alive");
                    }
                    // 稳定态 5 秒一跳就够（卡死最迟 5 秒内被发现），刚补绑过的那 1 分钟里
                    // 上紧回 3 秒——修完往往还会再被清一次，这段才是真需要快的时候
                    rearmWatchdog(ctx, System.currentTimeMillis() - lastRepairAt < 60000L ? 3000L : 5000L);
                    break;
                case 11:
                    // 原厂桌面自带「清后台」：刚拉起的桌面常被一起杀掉，这里补一次。
                    // 但只有「前台还停在原厂桌面或读不到」时才补——否则桌面已经起来了，
                    // 再 START 一次会让它重建，画面反而抖
                    if (intent != null && intent.getStringExtra("target") != null) {
                        target = intent.getStringExtra("target");
                    }
                    if (!alive(p)) setMine(ctx, true);
                    String vfg = GuardService.lastFg();
                    if (vfg != null && !GuardService.ORIGIN.equals(vfg)
                            && !GuardService.SELF.equals(vfg)) {
                        Log.i(TAG, "verify skip, foreground " + vfg);
                        break;
                    }
                    launch(ctx, target);
                    Log.i(TAG, "verify relaunch " + target);
                    break;
                case STEP_HOME:
                    if (intent != null && intent.getStringExtra("target") != null) {
                        target = intent.getStringExtra("target");
                    }
                    launch(ctx, target);
                    Cleaner.killOthers(ctx, target);
                    if (!alive(p)) {
                        Log.w(TAG, "home relaunch: guard dead, rebind");
                        setMine(ctx, true);
                    }
                    break;
                case STEP_CLEAN:
                    if (intent != null && intent.getStringExtra("target") != null) {
                        target = intent.getStringExtra("target");
                    }
                    Cleaner.killOthers(ctx, target);
                    break;
                case STEP_AUDIO_CHECK:
                    if (intent != null && intent.getStringExtra("target") != null) {
                        target = intent.getStringExtra("target");
                    }
                    if (musicPlaying(ctx)) {
                        Log.w(TAG, "audio still playing -> borrow origin desktop sweep");
                        OpLog.add(ctx, "有声音→借原厂清");
                        launch(ctx, GuardService.ORIGIN);
                        rearm(ctx, STEP_HOME, target, 1200L, 122);
                    } else {
                        Log.i(TAG, "audio check: nothing playing");
                    }
                    break;
                case 9:
                    // 卡死自修：重绑无障碍，再拉起目标桌面（闹钟触发，进程被杀也不丢）
                    if (intent != null && intent.getStringExtra("target") != null) {
                        target = intent.getStringExtra("target");
                    }
                    setMine(ctx, true);
                    launch(ctx, target);
                    break;
                default:
                    break;
            }
        } catch (Throwable t) {
            Log.w(TAG, "alarm step " + step + " failed", t);
        }
    }

    /** 目标桌面的真实入口：优先它声明为 HOME 的 Activity，再退 LAUNCHER/INFO 入口 */
    private Intent launcherIntentFor(Context ctx, String pkg) {
        return Launcher.intentFor(ctx, pkg);
    }

    /** 单发闹钟串起来当看门狗：setRepeating 的间隔会被系统钳到 60 秒 */
    private void rearmWatchdog(Context ctx, long delayMs) {
        try {
            android.app.AlarmManager am = (android.app.AlarmManager)
                    ctx.getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(ctx, AlarmReceiver.class);
            i.putExtra("step", STEP_WATCHDOG);
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, 200, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(android.app.AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + delayMs, pi);
        } catch (Throwable t) {
            Log.w(TAG, "rearm watchdog failed", t);
        }
    }

    /** 我们自己这个 app 的 GuardService 现在是否真的在运行（只有本 app 的服务会被返回） */
    private boolean guardRunning(Context ctx) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            java.util.List<android.app.ActivityManager.RunningServiceInfo> list =
                    am.getRunningServices(60);
            if (list == null) return false;
            for (int i = 0; i < list.size(); i++) {
                android.app.ActivityManager.RunningServiceInfo si = list.get(i);
                if (si == null || si.service == null) continue;
                if (GuardService.class.getName().equals(si.service.getClassName())) return true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "guardRunning check failed", t);
        }
        return false;
    }

    private boolean musicPlaying(Context ctx) {
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    ctx.getSystemService(Context.AUDIO_SERVICE);
            return am != null && am.isMusicActive();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 通用：挂一个单发闹钟 */
    private void rearm(Context ctx, int step, String target, long delayMs, int req) {
        try {
            android.app.AlarmManager am = (android.app.AlarmManager)
                    ctx.getSystemService(Context.ALARM_SERVICE);
            Intent i = new Intent(ctx, AlarmReceiver.class);
            i.putExtra("step", step);
            i.putExtra("target", target);
            android.app.PendingIntent pi = android.app.PendingIntent.getBroadcast(ctx, req, i,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(android.app.AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + delayMs, pi);
        } catch (Throwable t) {
            Log.w(TAG, "rearm step " + step + " failed", t);
        }
    }

    private boolean alive(SharedPreferences p) {
        long at = p.getLong("aliveAt", 0L);
        return at > 0 && System.currentTimeMillis() - at < 35000L;
    }

    /** 急救界面是不是刚在前台（界面在的时候每 4 秒写一次时间戳） */
    private boolean selfUiActive(SharedPreferences p) {
        long at = p.getLong("selfUiAt", 0L);
        return at > 0 && System.currentTimeMillis() - at < 15000L;
    }

    /** 刚改过无障碍的抑制窗口：这几秒里别重绑、别拉桌面 */
    private boolean maintain(SharedPreferences p) {
        return System.currentTimeMillis() < p.getLong("suppressUntil", 0L);
    }

    private void setMine(Context ctx, boolean on) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            String cur = Settings.Secure.getString(cr, "enabled_accessibility_services");
            if (cur == null) cur = "";
            StringBuilder sb = new StringBuilder();
            String[] parts = cur.split(":");
            for (int i = 0; i < parts.length; i++) {
                String s = parts[i];
                if (s == null || s.length() == 0) continue;
                if (s.equals(GuardService.SELF_SERVICE)) continue;
                if (sb.length() > 0) sb.append(':');
                sb.append(s);
            }
            String val;
            if (on) {
                // 白名单：只留自己，别人（讯飞/Halo 守护）都摘掉，否则真实遥控按键会被吞
                sb.setLength(0);
                val = GuardService.SELF_SERVICE;
            } else {
                val = sb.toString();
            }
            Settings.Secure.putString(cr, "enabled_accessibility_services", val);
            Settings.Secure.putInt(cr, "accessibility_enabled", val.length() > 0 ? 1 : 0);
            if (on) {
                lastRepairAt = System.currentTimeMillis();
                rebind(cr);
            }
            Log.i(TAG, "setMine " + on + " -> " + val);
        } catch (Throwable t) {
            Log.w(TAG, "setMine failed", t);
        }
    }

    /** 5.1 上只写 enabled_accessibility_services 不会重新绑定，必须把总开关 0->1 抖一下 */
    private void rebind(ContentResolver cr) {
        try {
            Settings.Secure.putInt(cr, "accessibility_enabled", 0);
            Thread.sleep(400L);
            Settings.Secure.putInt(cr, "accessibility_enabled", 1);
            Log.i(TAG, "rebind toggled accessibility_enabled 0->1");
        } catch (Throwable t) {
            Log.w(TAG, "rebind failed", t);
        }
    }

    private void launch(Context ctx, String target) {
        try {
            // 目标已经在前台：只当判活用，不再 START 一次（否则开机兜底那几步会重复拉起）
            String fg = GuardService.lastFg();
            if (fg != null && fg.equals(target)) {
                Log.i(TAG, "alarm launch skipped, already foreground " + target);
                return;
            }
            // 急救界面在用户手上：绝不抢它的前台，否则看起来就像急救自己闪退了
            if (GuardService.SELF.equals(fg) || selfUiActive(
                    ctx.getSharedPreferences("guard", Context.MODE_PRIVATE))) {
                Log.i(TAG, "alarm launch skipped, rescue ui foreground");
                return;
            }
            Intent i = launcherIntentFor(ctx, target);
            if (i == null) {
                Log.w(TAG, "alarm launch: target missing " + target);
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            Log.i(TAG, "alarm launch " + target);
        } catch (Throwable t) {
            Log.w(TAG, "alarm launch failed", t);
        }
    }
}
