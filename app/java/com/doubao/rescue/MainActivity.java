package com.doubao.rescue;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.os.Bundle;
import android.os.Handler;
import android.os.StatFs;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.FileReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int[] DELAYS = new int[] { 0, 5, 10, 15, 20, 25, 30, 40, 60 };
    private static final String ORIGIN = "com.huawei.acp.hitvvideo";
    private static final String VENDOR_SETTINGS_PKG = "com.huawei.settings";
    private static final String SETTINGS_PKG = "com.android.settings";
    private static final int TICK_MS = 2000;

    private static final int C_TITLE = 0xFFFFFFFF;
    private static final int C_SUB = 0xFFB6C6DA;
    private static final int C_LINE = 0xAA6C9EC8;
    private static final int C_NAME = 0xFFF4FAFF;
    private static final int C_CAP = 0xFF9AABC4;
    private static final int C_CAP_ON = 0xFF7CE8B0;
    private static final int C_CAP_OFF = 0xFFFF9E9C;
    private static final int C_ICON = 0xFFC9D8F2;
    private static final int C_ICON_ON = 0xFF9CF5C6;
    private static final int C_ICON_OFF = 0xFFFFC0BE;
    private static final int C_ICON_FOC = 0xFFF2FDFF;
    private static final int C_BD = 0x995A78C0;
    private static final int C_BD_ON = 0xFF38E09A;
    private static final int C_BD_OFF = 0xFFFF6E6E;
    private static final int C_BD_FOC = 0xFF7CE8FF;
    private static final int C_IP = 0xFF8FC8B6;
    private static final int C_BARBG = 0xFF1C243A;
    private static final int C_MEM = 0xFF3EE19B;
    private static final int C_STO = 0xFF5AB6FF;
    private static final int C_DETAIL = 0xFF7A8BA3;

    private SharedPreferences prefs;
    /** 进界面时光标落在「桌面设置」这一格（索引 4） */
    private int lastFocus = 4;
    /** 重建界面期间锁住焦点记录，避免布局瞬间的临时焦点把用户选择冲掉 */
    private boolean focusLock = false;
    /** 「无障碍服务」这一格的文字与开关，跟着实时刷新 */
    private TextView accCapView;
    private View accKnobView, accTrackView;
    private int accTravel;
    private View lastToggleKnob, lastToggleTrackView;
    /** 左侧「运行状态」四行：标签固定，值随运行情况变绿/变红 */
    private TextView stAcc, stKey, stBeat, stWd;
    /** 心跳 / 看门狗 两个周期进度条的填充块 */
    private View stBeatFill;
    private FrameLayout stBeatBar;
    private TextView stBeatPeriod;
    /** 看门狗用两颗点做 0/1/2 循环亮，代替进度条 */
    private final View[] stWdDots = new View[4];
    private LinearLayout lastStatusRow;
    private static final long BEAT_PERIOD = 15000L;
    private static final long WD_PERIOD = 2000L;
    private boolean repairedOnce = false;
    /** 返回键：2 秒内再按一次才退出 */
    private long lastBackAt = 0L;

    private final List<String> homePkgs = new ArrayList<String>();
    private final List<String> homeLabels = new ArrayList<String>();
    private final List<android.graphics.drawable.Drawable> homeIcons = new ArrayList<android.graphics.drawable.Drawable>();

    // 右侧桌面栏（动态改色用）
    private final List<LinearLayout> sideBoxes = new ArrayList<LinearLayout>();
    private final List<TextView> sideNames = new ArrayList<TextView>();
    private final List<ImageView> sideIcos = new ArrayList<ImageView>();
    /** 当前前台桌面（左侧状态栏用）+ 各桌面进程是否活着（右侧格标「运行中」），都节流刷新 */
    private final Runnable runRefreshTick = new Runnable() {
        public void run() {
            markRunning();
        }
    };
    private final List<TextView> sideRuns = new ArrayList<TextView>();
    /** 本次进界面时判定出来的：哪些桌面进程活着、当前是哪个桌面（点选时直接读，不再查系统） */
    private final java.util.HashSet<String> aliveHomes = new java.util.HashSet<String>();
    private String pageCurrent = null;

    private TextView targetCapView;
    /** 上一个实际在用的目标桌面：退出急救时用它来关掉旧桌面进程 */
    private String prevTarget;
    private TextView ipView;
    private View memFill, memSpace;
    private TextView memVal;
    private View stoFill, stoSpace;
    private TextView stoVal;

    private final Handler handler = new Handler();
    private Runnable tick;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("guard", MODE_PRIVATE);
        if (!prefs.contains("delay")) prefs.edit().putInt("delay", 20).apply();
        if (!prefs.contains("mode")) prefs.edit().putInt("mode", 1).apply();
        if (!prefs.contains("storm")) prefs.edit().putBoolean("storm", true).apply();
    }

    private int res(String name) {
        return getResources().getIdentifier(name, "drawable", getPackageName());
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 一行日志：8sp、只读、不上焦点、超长省略 */
    /** 日志里有信息量的那几种：无障碍、急救总开关、卡死自修（关掉/失败还额外标红） */
    private boolean logKey(String s) {
        return s.indexOf("无障碍") >= 0 || s.indexOf("急救") >= 0
                || s.indexOf("自修") >= 0 || s.indexOf("重绑") >= 0;
    }

    private TextView logLineView(String text) {
        TextView v = new TextView(this);
        // 时间只到分钟，后面留出间隔，正文按重要性上色
        String time = "";
        String body = text == null ? "" : text;
        int sp = body.indexOf(' ');
        if (sp > 0) {
            time = body.substring(0, sp);
            body = body.substring(sp + 1);
            // 老格式 HH:mm:ss 也兼容
            int c = time.indexOf(':');
            if (c > 0 && time.indexOf(':', c + 1) > 0) time = time.substring(0, time.indexOf(':', c + 1));
        }
        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (time.length() > 0) {
            int st = sb.length();
            sb.append(time);
            sb.append("    ");
            sb.setSpan(new ForegroundColorSpan(0xFF76839A), st, st + time.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        int bs = sb.length();
        sb.append(body);
        int col;
        if (body.indexOf("失败") >= 0) col = 0xFFFF8A80;
        else if (logKey(body)) col = (body.indexOf("关") >= 0) ? 0xFFFFA08A : 0xFFFFD166;
        else col = C_DETAIL;
        sb.setSpan(new ForegroundColorSpan(col), bs, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        v.setText(sb);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        v.setTextColor(C_DETAIL);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setIncludeFontPadding(false);
        v.setGravity(Gravity.LEFT);
        v.setFocusable(false);
        v.setClickable(false);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(136), dp(15)));
        return v;
    }

    /** 版本号取自清单里的 versionName，改版本只改 AndroidManifest */
    private String versionName() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ---------- 状态 ----------

    private long accReadAt = 0L;
    private String accRawCache = "";

    /** 读系统无障碍绑定串；1 秒内复用缓存，别让 300ms 一次的刷新变成高频 binder 调用 */
    private String accRaw() {
        long now = System.currentTimeMillis();
        if (accReadAt > 0L && now - accReadAt < 1000L) return accRawCache;
        try {
            String v = Settings.Secure.getString(getContentResolver(),
                    "enabled_accessibility_services");
            accRawCache = v == null ? "" : v;
        } catch (Throwable t) {
            accRawCache = "";
        }
        accReadAt = now;
        return accRawCache;
    }

    /** 刚改过开关就作废缓存，让界面立刻反映新状态 */
    private void dropAccCache() {
        accReadAt = 0L;
    }

    private boolean accOn() {
        return accRaw().indexOf(GuardService.SELF_SERVICE) >= 0;
    }

    private boolean writeAcc(boolean on) {
        try {
            ContentResolver cr = getContentResolver();
            dropAccCache();
            String cur = accRaw();
            StringBuilder sb = new StringBuilder();
            String[] parts = cur.split(":");
            for (int i = 0; i < parts.length; i++) {
                String s = parts[i];
                if (s == null || s.length() == 0) continue;
                if (s.equals(GuardService.SELF_SERVICE)) continue;
                if (sb.length() > 0) sb.append(':');
                sb.append(s);
            }
            if (on) {
                if (sb.length() > 0) sb.append(':');
                sb.append(GuardService.SELF_SERVICE);
            }
            boolean ok = Settings.Secure.putString(cr, "enabled_accessibility_services", sb.toString());
            Settings.Secure.putInt(cr, "accessibility_enabled", sb.length() > 0 ? 1 : 0);
            dropAccCache();
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    private int adbState() {
        try {
            return Settings.Global.getInt(getContentResolver(), "adb_enabled", 0);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 列出所有注册了 HOME 的应用（含原厂桌面），去掉自己 */
    private void loadHomes() {
        homePkgs.clear();
        homeLabels.clear();
        homeIcons.clear();
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            List<ResolveInfo> list = getPackageManager().queryIntentActivities(i, 0);
            for (int k = 0; k < list.size(); k++) {
                ResolveInfo ri = list.get(k);
                if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                String p = ri.activityInfo.packageName;
                if (p.equals(GuardService.SELF)) continue;
                if (p.equals(SETTINGS_PKG)) continue;   // 设置不是桌面，列出来点进去也没用
                if (homePkgs.contains(p)) continue;
                String label;
                try {
                    CharSequence cs = ri.loadLabel(getPackageManager());
                    label = cs == null ? p : cs.toString();
                } catch (Throwable t) {
                    label = p;
                }
                if (label == null || label.length() == 0) label = p;
                homePkgs.add(p);
                homeLabels.add(label);
                android.graphics.drawable.Drawable ic = null;
                try {
                    ic = ri.loadIcon(getPackageManager());
                } catch (Throwable t) {
                }
                homeIcons.add(ic);
            }
        } catch (Throwable t) {
        }
        // 排序：第三方桌面在前，原厂桌面排最后
        if (homePkgs.size() > 1) {
            List<String> lp = new ArrayList<String>();
            List<String> ll = new ArrayList<String>();
            List<android.graphics.drawable.Drawable> li = new ArrayList<android.graphics.drawable.Drawable>();
            for (int i = 0; i < homePkgs.size(); i++) {
                if (!isVendor(homePkgs.get(i))) {
                    lp.add(homePkgs.get(i));
                    ll.add(homeLabels.get(i));
                    li.add(homeIcons.get(i));
                }
            }
            for (int i = 0; i < homePkgs.size(); i++) {
                if (isVendor(homePkgs.get(i))) {
                    lp.add(homePkgs.get(i));
                    ll.add(homeLabels.get(i));
                    li.add(homeIcons.get(i));
                }
            }
            homePkgs.clear();
            homeLabels.clear();
            homeIcons.clear();
            homePkgs.addAll(lp);
            homeLabels.addAll(ll);
            homeIcons.addAll(li);
        }
    }

    private boolean isVendor(String p) {
        return p.startsWith("com.huawei") || p.startsWith("com.android") || p.startsWith("com.iflytek");
    }

    /**
     * 自动选一个合适的桌面：上次选过的仍然可用就沿用；
     * 否则只在三方桌面里挑，只有一个就用它，多个取最近安装的。
     */
    /**
     * 自动选目标桌面：只在「没有配置 / 配置的已卸载」时才猜。
     * 猜的顺序：上次用过的 → 只剩一个三方 → 认识的稳定桌面按优先级 → 实在认不出就不动。
     * 故意不用「最近安装的」：新装的往往是广告桌面或游戏盒子顺手带的，自动选中很危险。
     */
    private String pickTarget() {
        String saved = prefs.getString("target", null);
        if (saved != null && homePkgs.contains(saved)) return saved;
        String last = prefs.getString("lastHome", null);
        if (last != null && homePkgs.contains(last) && !last.equals(ORIGIN)) return last;

        List<String> third = new ArrayList<String>();
        for (int i = 0; i < homePkgs.size(); i++) {
            if (!isVendor(homePkgs.get(i))) third.add(homePkgs.get(i));
        }
        if (third.size() == 1) return third.get(0);
        if (third.size() > 1) {
            String[] prefer = new String[] {
                    "app.halotv.launcher.lite", "app.orchard.tv.lite", "app.orchard.tv",
                    "com.dangbei.tvlauncher", "com.dangbei.pandora",
                    "com.znds.tvlauncher", "com.oversea.aslauncher"
            };
            for (int i = 0; i < prefer.length; i++) {
                if (third.contains(prefer[i])) return prefer[i];
            }
            // 一个都不认识：不猜，保持现状（宁可停在原厂，也不把陌生桌面设为目标）
            String cur = prefs.getString("target", ORIGIN);
            if (homePkgs.contains(cur)) return cur;
            return ORIGIN;
        }
        return homePkgs.isEmpty() ? ORIGIN : homePkgs.get(0);
    }

    private String target() {
        return prefs.getString("target", ORIGIN);
    }

    private int targetIndex() {
        int idx = homePkgs.indexOf(target());
        return idx < 0 ? 0 : idx;
    }

    private String targetLabel() {
        if (homePkgs.isEmpty()) return target();
        return homeLabels.get(targetIndex());
    }

    // ---------- 画图 ----------

    private StateListDrawable cellBg(int kind) {
        int bd = kind == 1 ? C_BD_ON : (kind == 2 ? C_BD_OFF : C_BD);
        GradientDrawable normal = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xFF2B365C, 0xFF141B30 });
        normal.setCornerRadius(dp(8));
        normal.setStroke(dp(1), bd);

        GradientDrawable focused = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xFF4C639E, 0xFF27365E });
        focused.setCornerRadius(dp(8));
        focused.setStroke(dp(3), C_BD_FOC);

        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] { android.R.attr.state_focused }, focused);
        s.addState(new int[] { android.R.attr.state_pressed }, focused);
        s.addState(new int[] {}, normal);
        return s;
    }

    private int iconColor(int kind) {
        if (kind == 1) return C_ICON_ON;
        if (kind == 2) return C_ICON_OFF;
        return C_ICON;
    }

    private int capColor(int kind) {
        if (kind == 1) return C_CAP_ON;
        if (kind == 2) return C_CAP_OFF;
        return C_CAP;
    }

    /**
     * 小开关：按常规——开 = 绿轨道、滑块停在右；关 = 红轨道、滑块停在左。
     * 每次进界面滑块从对侧滑过来，有个 220ms 的动画。
     */
    private View toggleView(final boolean on) {
        final FrameLayout sw = new FrameLayout(this);
        GradientDrawable track = new GradientDrawable();
        track.setCornerRadius(dp(8));
        track.setColor(on ? 0xFF1F4A3A : 0xFF4A2328);
        track.setStroke(dp(1), on ? C_BD_ON : C_BD_OFF);
        sw.setBackgroundDrawable(track);

        final int ks = dp(11);
        final View knob = new View(this);
        GradientDrawable kg = new GradientDrawable();
        kg.setShape(GradientDrawable.OVAL);
        kg.setColor(on ? C_ICON_ON : C_ICON_OFF);
        knob.setBackgroundDrawable(kg);
        FrameLayout.LayoutParams klp = new FrameLayout.LayoutParams(ks, ks);
        klp.gravity = Gravity.LEFT | Gravity.CENTER_VERTICAL;
        klp.leftMargin = dp(2);
        sw.addView(knob, klp);

        lastToggleKnob = knob;
        lastToggleTrackView = sw;
        sw.post(new Runnable() {
            public void run() {
                int travel = sw.getWidth() - ks - dp(4);
                if (travel < 0) travel = 0;
                knob.setTranslationX(on ? 0f : travel);
                knob.animate().translationX(on ? travel : 0f).setDuration(220L).start();
            }
        });
        return sw;
    }

    private View cell(final int idx, String iconName, String name, String cap, int kind) {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setFocusable(true);
        box.setClickable(true);
        box.setBackgroundDrawable(cellBg(kind));

        final int icol = iconColor(kind);
        final ImageView ico = new ImageView(this);
        int ir = res(iconName);
        if (ir != 0) ico.setImageResource(ir);
        ico.setColorFilter(icol, PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(22), dp(22));
        ilp.topMargin = dp(7);
        box.addView(ico, ilp);

        TextView tv = new TextView(this);
        tv.setText(name);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        tv.setTextColor(C_NAME);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-2, -2);
        nlp.topMargin = dp(2);
        box.addView(tv, nlp);

        TextView cp = new TextView(this);
        cp.setText(cap == null ? "" : cap);
        cp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        cp.setTextColor(capColor(kind));
        cp.setGravity(Gravity.CENTER);
        cp.setMaxLines(1);
        cp.setIncludeFontPadding(false);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
        clp.topMargin = dp(2);
        if (kind == 0) {
            box.addView(cp, clp);
        } else {
            // 开/关这类两态项：文字左边挂一个小开关，进来时滑块从另一侧滑到位
            LinearLayout st = new LinearLayout(this);
            st.setOrientation(LinearLayout.HORIZONTAL);
            st.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(-2, -2);
            stlp.topMargin = dp(2);
            st.addView(toggleView(kind == 1), new LinearLayout.LayoutParams(dp(28), dp(15)));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
            tlp.leftMargin = dp(5);
            st.addView(cp, tlp);
            box.addView(st, stlp);
            if (idx == 0) {
                accCapView = cp;
                accKnobView = lastToggleKnob;
                accTrackView = lastToggleTrackView;
                accTravel = dp(28) - dp(11) - dp(4);
            }
        }

        box.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                lastFocus = idx;
                handle(idx);
            }
        });
        box.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                if (has && !focusLock) lastFocus = idx;
                float s = has ? 1.06f : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(120).start();
                ico.setColorFilter(has ? C_ICON_FOC : icol, PorterDuff.Mode.SRC_IN);
            }
        });
        return box;
    }

    /** 一行运行状态：左边固定标签，右边值（绿/红） */
    private TextView statusRow(LinearLayout parent, String label) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(124), dp(14));
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        l.setTextColor(C_SUB);
        l.setIncludeFontPadding(false);
        l.setSingleLine(true);
        r.addView(l, new LinearLayout.LayoutParams(dp(58), -2));
        TextView v = new TextView(this);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        v.setIncludeFontPadding(false);
        v.setSingleLine(true);
        r.addView(v, new LinearLayout.LayoutParams(-2, -2));
        parent.addView(r, rlp);
        lastStatusRow = r;
        return v;
    }

    /** 心跳行：标签 + 粗一点的进度条（内嵌已过秒数，紧挨绿条）+ 右边的周期 */
    private void heartbeatRow(LinearLayout parent) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(128), dp(14));

        TextView l = new TextView(this);
        l.setText("心跳");
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        l.setTextColor(C_SUB);
        l.setIncludeFontPadding(false);
        l.setSingleLine(true);
        r.addView(l, new LinearLayout.LayoutParams(dp(52), -2));

        stBeatBar = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(4));
        bg.setColor(0xFF1C243A);
        stBeatBar.setBackgroundDrawable(bg);

        stBeatFill = new View(this);
        GradientDrawable fg = new GradientDrawable();
        fg.setCornerRadius(dp(4));
        fg.setColor(C_MEM);
        stBeatFill.setBackgroundDrawable(fg);
        stBeatBar.addView(stBeatFill, new FrameLayout.LayoutParams(0, -1));

        // 两条刻度竖线，把条分成三块，不看秒数也能估个大概
        for (int i = 1; i <= 2; i++) {
            View tick = new View(this);
            tick.setBackgroundColor(0xFF0E1526);
            FrameLayout.LayoutParams tkp = new FrameLayout.LayoutParams(dp(1), -1);
            tkp.leftMargin = dp(18 * i);
            stBeatBar.addView(tick, tkp);
        }

        r.addView(stBeatBar, new LinearLayout.LayoutParams(dp(54), dp(11)));

        stBeatPeriod = new TextView(this);
        stBeatPeriod.setText("15s");
        stBeatPeriod.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        stBeatPeriod.setTextColor(C_DETAIL);
        stBeatPeriod.setIncludeFontPadding(false);
        stBeatPeriod.setSingleLine(true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
        plp.leftMargin = dp(4);
        r.addView(stBeatPeriod, plp);

        parent.addView(r, rlp);
    }

    private View dotView() {
        View v = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(0xFF25304A);
        v.setBackgroundDrawable(g);
        return v;
    }

    private LinearLayout.LayoutParams dotLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(5), dp(5));
        lp.leftMargin = dp(3);
        return lp;
    }

    private void setDot(View dot, boolean on, boolean alive) {
        if (dot == null) return;
        android.graphics.drawable.Drawable d = dot.getBackground();
        if (!(d instanceof GradientDrawable)) return;
        if (!alive) ((GradientDrawable) d).setColor(0xFFFF6B6B);
        else ((GradientDrawable) d).setColor(on ? C_MEM : 0xFF25304A);
    }

    /** 一根 3dp 的周期进度条，返回填充块 */
    private View periodBar(LinearLayout parent) {
        FrameLayout fr = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(2));
        bg.setColor(0xFF1C243A);
        fr.setBackgroundDrawable(bg);
        View fill = new View(this);
        GradientDrawable fg = new GradientDrawable();
        fg.setCornerRadius(dp(2));
        fg.setColor(C_MEM);
        fill.setBackgroundDrawable(fg);
        fr.addView(fill, new FrameLayout.LayoutParams(0, -1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(124), dp(3));
        lp.topMargin = dp(2);
        lp.bottomMargin = dp(3);
        parent.addView(fr, lp);
        return fill;
    }

    /** 1.5s 刷一次就够：心跳/看门狗都是十几秒、几秒的周期，读太密没意义（界面不可见时停掉） */
    private final Runnable statusTick = new Runnable() {
        public void run() {
            refreshStatus();
            handler.postDelayed(this, 1500L);
        }
    };

    /** 心跳条：填绿色并把秒数紧贴在绿条右侧（放不下就贴右端收住） */
    private void setBeatBar(float ratio, int color) {
        if (stBeatFill == null || stBeatBar == null) return;
        if (ratio < 0f) ratio = 0f;
        if (ratio > 1f) ratio = 1f;
        int full = dp(54);
        int w = (int) (full * ratio);
        android.view.ViewGroup.LayoutParams lp = stBeatFill.getLayoutParams();
        if (lp.width != w) {
            lp.width = w;
            stBeatFill.setLayoutParams(lp);
        }
        android.graphics.drawable.Drawable d = stBeatFill.getBackground();
        if (d instanceof GradientDrawable) ((GradientDrawable) d).setColor(color);

    }

    private void setBarColor(View fill, int color) {
        if (fill == null) return;
        android.graphics.drawable.Drawable d = fill.getBackground();
        if (d instanceof GradientDrawable) ((GradientDrawable) d).setColor(color);
    }

    private void setBarRatio(View fill, float ratio) {
        if (fill == null) return;
        if (ratio < 0f) ratio = 0f;
        if (ratio > 1f) ratio = 1f;
        int full = dp(124);
        int w = (int) (full * ratio);
        android.view.ViewGroup.LayoutParams lp = fill.getLayoutParams();
        if (lp.width != w) {
            lp.width = w;
            fill.setLayoutParams(lp);
        }
    }

    /** 无障碍已绑定列表里有没有我们自己 */
    /** 无障碍服务当前是否在系统的绑定列表里（走 accRaw 的 1 秒缓存） */
    private boolean accBound() {
        return accOn();
    }

    private String secs(long ms) {
        if (ms <= 0) return "无";
        long v = ms / 1000L;
        if (v < 0) v = 0;
        return v + "s";
    }

    /** 每 2 秒跟着刷新一次，不用重建界面 */
    private void refreshStatus() {
        if (stAcc == null) return;
        long now = System.currentTimeMillis();
        long beat = prefs.getLong("aliveAt", 0L);
        long wd = AlarmReceiver.lastWdAt;
        boolean accOn = accBound();
        boolean keyOn = prefs.getInt("filterOn", 0) == 1 && accOn;
        boolean beatOn = beat > 0 && now - beat < 120000L;
        boolean wdOn = wd > 0 && now - wd < 12000L;

        boolean accNow = accOn();
        if (accCapView != null) {
            accCapView.setText(accNow ? "开" : "关");
            accCapView.setTextColor(accNow ? C_MEM : 0xFFFF9A9A);
        }
        if (accKnobView != null) {
            int targetX = accNow ? accTravel : 0;
            if (Math.round(accKnobView.getTranslationX()) != targetX) {
                accKnobView.setTranslationX(targetX);
            }
            if (accTrackView != null) {
                android.graphics.drawable.Drawable d = accTrackView.getBackground();
                if (d instanceof GradientDrawable) {
                    GradientDrawable g = (GradientDrawable) d;
                    g.setColor(accNow ? 0xFF1F4A3A : 0xFF4A2328);
                    g.setStroke(dp(1), accNow ? C_BD_ON : C_BD_OFF);
                }
            }
        }
        stAcc.setText(accOn ? "已绑定" : "未绑定");
        stAcc.setTextColor(accOn ? C_MEM : 0xFFFF6B6B);
        stKey.setText(keyOn ? "已接管" : "未接管");
        stKey.setTextColor(keyOn ? C_MEM : 0xFFFF6B6B);
        long beatAge = beat > 0 ? now - beat : -1;
        long wdAge = wd > 0 ? now - wd : -1;

        stWd.setText("");
        stWd.setTextColor(wdOn ? C_MEM : 0xFFFF6B6B);
        setBeatBar(beatAge < 0 ? 0f : (float) beatAge / (float) BEAT_PERIOD,
                beatOn ? C_MEM : 0xFFFF6B6B);
        // 看门狗：4 颗点顺序点亮，走完一轮归零，红灯表示看门狗停了
        int seq = AlarmReceiver.lastWdSeq % (stWdDots.length + 1);
        for (int i = 0; i < stWdDots.length; i++) setDot(stWdDots[i], seq > i, wdOn);
        setBarColor(stBeatFill, beatOn ? C_MEM : 0xFFFF6B6B);
    }

    private StateListDrawable sideBg(boolean selected) {
        GradientDrawable normal = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { selected ? 0xFF1F4A3A : 0xFF3A2230, selected ? 0xFF153026 : 0xFF2A1822 });
        normal.setCornerRadius(dp(8));
        normal.setStroke(dp(1), selected ? C_BD_ON : C_BD_OFF);

        GradientDrawable focused = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xFF4C639E, 0xFF27365E });
        focused.setCornerRadius(dp(8));
        focused.setStroke(dp(3), C_BD_FOC);

        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] { android.R.attr.state_focused }, focused);
        s.addState(new int[] { android.R.attr.state_pressed }, focused);
        s.addState(new int[] {}, normal);
        return s;
    }

    /** 右侧桌面格：未选中淡红底，选中浅绿底（选完立刻改色，不重建界面） */
    private View sideCell(final int focusId, final int pkgIndex) {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setFocusable(true);
        box.setClickable(true);

        boolean sel = homePkgs.get(pkgIndex).equals(target());
        // 原厂桌面只做展示：留位置但不可聚焦、不可点
        final boolean blocked = homePkgs.get(pkgIndex).equals(ORIGIN);
        if (blocked) {
            box.setFocusable(false);
            box.setClickable(false);
            box.setAlpha(0.45f);
        }
        box.setBackgroundDrawable(sideBg(sel));

        final ImageView ico = new ImageView(this);
        if (pkgIndex < homeIcons.size() && homeIcons.get(pkgIndex) != null) {
            ico.setImageDrawable(homeIcons.get(pkgIndex));
        } else {
            int ir = res("ic_home");
            if (ir != 0) ico.setImageResource(ir);
            ico.setColorFilter(sel ? C_ICON_ON : C_ICON_OFF, PorterDuff.Mode.SRC_IN);
        }
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(19), dp(19));
        ilp.topMargin = dp(6);
        box.addView(ico, ilp);

        final TextView tv = new TextView(this);
        tv.setText(homeLabels.get(pkgIndex));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(sel ? 0xFFD6FFE8 : 0xFFFFD9D7);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(1);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setMaxWidth(dp(104));
        tv.setIncludeFontPadding(false);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
        tlp.topMargin = dp(3);
        box.addView(tv, tlp);

        TextView run = new TextView(this);
        run.setText("● 运行中");
        run.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f);
        run.setTextColor(0xFF7CE8B0);
        run.setGravity(Gravity.CENTER);
        run.setIncludeFontPadding(false);
        run.setVisibility(View.GONE);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, -2);
        rlp.topMargin = dp(1);
        box.addView(run, rlp);

        sideBoxes.add(box);
        sideNames.add(tv);
        sideIcos.add(ico);
        sideRuns.add(run);

        box.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                lastFocus = focusId;
                if (pkgIndex >= homePkgs.size()) return;
                final String picked = homePkgs.get(pkgIndex);
                final String label = homeLabels.get(pkgIndex);
                if (picked.equals(ORIGIN)) return;
                prefs.edit().putString("lastHome", picked).apply();
                // 页面进来时已经判过一次进程，这里直接读，不再问系统
                String running = pageCurrent;
                if (picked.equals(running)) {
                    Toast.makeText(MainActivity.this, "「" + label + "」正在运行，当前桌面就是它",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                confirmSwitch(picked, label, running);
            }
        });
        box.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                if (has && !focusLock) lastFocus = focusId;
                float sc = has ? 1.05f : 1f;
                v.animate().scaleX(sc).scaleY(sc).setDuration(120).start();
            }
        });
        return box;
    }

    /** 右侧每格按「进程是否在运行」点亮，两个桌面都活着就都亮（是否在前台由左侧「当前桌面」看） */
    /** 重新判定一次：哪些桌面进程活着、当前桌面是哪个，并点亮右侧各格 */
    private void markRunning() {
        refreshHomesAlive();
        for (int i = 0; i < sideRuns.size() && i < homePkgs.size(); i++) {
            String p = homePkgs.get(i);
            TextView t = sideRuns.get(i);
            // 原厂桌面：既不可选也常驻，打不打标记都没信息量，一律不标
            if (p.equals(ORIGIN)) {
                t.setVisibility(View.GONE);
                continue;
            }
            t.setVisibility(aliveHomes.contains(p) ? View.VISIBLE : View.GONE);
            t.setTextColor(0xFF7CE8B0);
        }
    }

    /**
     * 进程表 + 任务栈两边取并集：这台固件的 getRunningAppProcesses 有时只回自己的进程，
     * 光靠它会一个桌面都判不出来，所以再用任务栈里的包名补一遍。
     */
    private void refreshHomesAlive() {
        aliveHomes.clear();
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            java.util.List<android.app.ActivityManager.RunningAppProcessInfo> ps =
                    am.getRunningAppProcesses();
            if (ps != null) {
                for (int i = 0; i < ps.size(); i++) {
                    android.app.ActivityManager.RunningAppProcessInfo pi = ps.get(i);
                    if (pi == null || pi.processName == null) continue;
                    String n = pi.processName;
                    int c = n.indexOf(':');
                    if (c > 0) n = n.substring(0, c);
                    aliveHomes.add(n);
                }
            }
        } catch (Throwable t) {
        }
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            java.util.List<android.app.ActivityManager.RunningTaskInfo> ts = am.getRunningTasks(20);
            if (ts != null) {
                for (int i = 0; i < ts.size(); i++) {
                    android.app.ActivityManager.RunningTaskInfo ti = ts.get(i);
                    if (ti == null) continue;
                    if (ti.topActivity != null) {
                        aliveHomes.add(ti.topActivity.getPackageName());
                    }
                    if (ti.baseActivity != null) {
                        aliveHomes.add(ti.baseActivity.getPackageName());
                    }
                }
            }
        } catch (Throwable t) {
        }
        // 第三个来源：直接扫 /proc，绕开系统对进程/任务列表的限制
        try {
            String[] names = new java.io.File("/proc").list();
            if (names != null) {
                for (int i = 0; i < names.length; i++) {
                    String n = names[i];
                    if (n == null || n.length() == 0) continue;
                    char c0 = n.charAt(0);
                    if (c0 < '0' || c0 > '9') continue;
                    try {
                        byte[] buf = new byte[256];
                        java.io.FileInputStream in = new java.io.FileInputStream("/proc/" + n + "/cmdline");
                        int r = in.read(buf);
                        in.close();
                        if (r <= 0) continue;
                        String cmd = new String(buf, 0, r).trim();
                        int z = cmd.indexOf('\u0000');
                        if (z > 0) cmd = cmd.substring(0, z);
                        int c2 = cmd.indexOf(':');
                        if (c2 > 0) cmd = cmd.substring(0, c2);
                        if (cmd.length() > 0) aliveHomes.add(cmd);
                    } catch (Throwable t) {
                    }
                }
            }
        } catch (Throwable t) {
        }
        aliveHomes.remove(getPackageName());
        // 当前桌面：按右侧栏顺序取第一个活着的三方桌面，都没有才认原厂
        pageCurrent = null;
        for (int i = 0; i < homePkgs.size(); i++) {
            String p = homePkgs.get(i);
            if (p.equals(ORIGIN)) continue;
            if (aliveHomes.contains(p)) {
                pageCurrent = p;
                break;
            }
        }
        if (pageCurrent == null && aliveHomes.contains(ORIGIN)) pageCurrent = ORIGIN;
    }

    /** 关掉除 keep、原厂、自己以外的所有桌面进程 */
    private void killOtherDesktops(String keep) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            for (int i = 0; i < homePkgs.size(); i++) {
                String p = homePkgs.get(i);
                if (p.equals(keep) || p.equals(ORIGIN) || p.equals(getPackageName())) continue;
                if (!aliveHomes.contains(p)) continue;
                am.killBackgroundProcesses(p);
                aliveHomes.remove(p);
                OpLog.add(this, "关掉桌面 " + labelOf(p));
            }
        } catch (Throwable t) {
        }
    }

    /** 只改颜色和文字，不重建界面：焦点不动、切换即时可见 */
    private void refreshSide() {
        String cur = target();
        for (int i = 0; i < sideBoxes.size() && i < homePkgs.size(); i++) {
            boolean sel = homePkgs.get(i).equals(cur);
            sideBoxes.get(i).setBackgroundDrawable(sideBg(sel));
            sideNames.get(i).setTextColor(sel ? 0xFFD6FFE8 : 0xFFFFD9D7);
            ImageView ic = sideIcos.get(i);
            if (i >= homeIcons.size() || homeIcons.get(i) == null) {
                ic.setColorFilter(sel ? C_ICON_ON : C_ICON_OFF, PorterDuff.Mode.SRC_IN);
            }
        }
        if (targetCapView != null) {
            targetCapView.setText(targetLabel() + "（" + (targetIndex() + 1) + "/"
                    + Math.max(1, homePkgs.size()) + "）");
        }
    }

    private String labelOf(String pkg) {
        if (pkg == null) return "未知";
        int i = homePkgs.indexOf(pkg);
        return i >= 0 && i < homeLabels.size() ? homeLabels.get(i) : pkg;
    }

    /** 点了一个跟现在不一样的桌面：先弹确认框（自绘，用 app 的焦点样式，系统按钮看不出选中） */
    private void confirmSwitch(final String pkg, final String label, final String running) {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(30), dp(22), dp(30), dp(18));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xFF232C4A, 0xFF121826 });
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(2), 0xFF4C639E);
        box.setBackgroundDrawable(bg);

        TextView t = new TextView(this);
        t.setText("切换到「" + label + "」桌面？");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
        t.setTextColor(C_NAME);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        box.addView(t);

        TextView m = new TextView(this);
        m.setText("当前桌面：" + (running == null ? "系统桌面"
                : (running.equals(ORIGIN) ? "系统桌面" : labelOf(running)))
                + "\n切换后会打开「" + label + "」，并关掉当前桌面。");
        m.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        m.setTextColor(0xFF9FB0CC);
        m.setGravity(Gravity.CENTER);
        m.setLineSpacing(dp(4), 1f);
        m.setIncludeFontPadding(false);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-2, -2);
        mlp.topMargin = dp(10);
        mlp.bottomMargin = dp(16);
        box.addView(m, mlp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        TextView cancel = smallBtn("取消");
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(dp(112), dp(46));
        c1.rightMargin = dp(10);
        row.addView(cancel, c1);
        final TextView ok = smallBtn("切换");
        ok.setTextColor(0xFF7CE8B0);
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(dp(112), dp(46));
        c2.leftMargin = dp(10);
        row.addView(ok, c2);
        box.addView(row);

        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg.dismiss();
            }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg.dismiss();
                switchToDesktop(pkg, label, running);
            }
        });

        dlg.setContentView(box);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
        dlg.show();
        ok.requestFocus();
    }

    /** 切桌面：改目标 -> 拉起新桌面 -> 延时关掉旧桌面 */
    private void switchToDesktop(final String pkg, String label, final String running) {
        prevTarget = running;
        prefs.edit().putString("prevTarget", running == null ? "" : running)
                .putString("target", pkg).putString("lastHome", pkg).apply();
        refreshSide();
        final boolean alive = aliveHomes.contains(pkg);
        OpLog.add(this, "切桌面→" + label + (alive ? "（已在运行，直接切前台）" : ""));
        // 不管在不在运行：拉起/切前台的，2.5 秒后统一把其它三方桌面关掉（原厂和自己不动）
        launchTarget();
        handler.postDelayed(new Runnable() {
            public void run() {
                killOtherDesktops(pkg);
                markRunning();
            }
        }, 2500L);
    }

    /** 一条细进度条：label + 轨道 + 数值 */
    private View barRow(String label, int color, View[] outFill, View[] outSpace, TextView[] outVal) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView lb = new TextView(this);
        lb.setText(label);
        lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        lb.setTextColor(C_DETAIL);
        lb.setIncludeFontPadding(false);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(42), -2);
        row.addView(lb, llp);

        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setColor(C_BARBG);
        tbg.setCornerRadius(dp(4));
        track.setBackgroundDrawable(tbg);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, dp(8), 1f);
        tlp.leftMargin = dp(6);
        tlp.rightMargin = dp(8);
        row.addView(track, tlp);

        View fill = new View(this);
        GradientDrawable fbg = new GradientDrawable();
        fbg.setColor(color);
        fbg.setCornerRadius(dp(4));
        fill.setBackgroundDrawable(fbg);
        track.addView(fill, new LinearLayout.LayoutParams(0, -1, 0.4f));

        View space = new View(this);
        track.addView(space, new LinearLayout.LayoutParams(0, -1, 0.6f));

        TextView val = new TextView(this);
        val.setText("--");
        val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        val.setTextColor(C_DETAIL);
        val.setGravity(Gravity.RIGHT);
        val.setIncludeFontPadding(false);
        row.addView(val, new LinearLayout.LayoutParams(dp(116), -2));

        outFill[0] = fill;
        outSpace[0] = space;
        outVal[0] = val;
        return row;
    }

    // ---------- 界面 ----------

    private void buildUi() {
        sideBoxes.clear();
        sideNames.clear();
        sideIcos.clear();
        sideRuns.clear();

        targetCapView = null;

        loadHomes();
        prefs.edit().putString("target", pickTarget()).apply();

        boolean acc = accOn();
        boolean rescueOn = rescueOn();
        boolean storm = prefs.getBoolean("storm", true);
        int mode = prefs.getInt("mode", 1);
        int delay = prefs.getInt("delay", 2);
        int adb = adbState();

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundResource(res("nebula"));
        frame.setClipChildren(false);
        frame.setClipToPadding(false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setPadding(0, dp(18), 0, dp(18));

        TextView title = new TextView(this);
        title.setText("修改桌面");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f);
        title.setTextColor(C_TITLE);
        title.setGravity(Gravity.CENTER);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        title.setShadowLayer(14f, 0f, 0f, 0xAA8FE8FF);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER);
        titleRow.setClipChildren(false);
        titleRow.addView(title);

        TextView verTitle = new TextView(this);
        verTitle.setText("v" + versionName());
        verTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        verTitle.setTextColor(C_DETAIL);
        verTitle.setIncludeFontPadding(false);
        verTitle.setGravity(Gravity.BOTTOM);
        LinearLayout.LayoutParams vtlp = new LinearLayout.LayoutParams(-2, -2);
        vtlp.leftMargin = dp(10);
        vtlp.bottomMargin = dp(6);
        titleRow.addView(verTitle, vtlp);

        root.addView(titleRow);

        LinearLayout subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        View l1 = new View(this);
        l1.setBackgroundColor(C_LINE);
        subRow.addView(l1, new LinearLayout.LayoutParams(dp(64), dp(1)));
        TextView sub = new TextView(this);
        sub.setText("等原厂桌面加载完，再进三方桌面");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        sub.setTextColor(C_SUB);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.leftMargin = dp(10);
        slp.rightMargin = dp(10);
        subRow.addView(sub, slp);
        View l2 = new View(this);
        l2.setBackgroundColor(C_LINE);
        subRow.addView(l2, new LinearLayout.LayoutParams(dp(64), dp(1)));
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(-2, -2);
        srp.topMargin = dp(2);
        srp.bottomMargin = dp(14);
        root.addView(subRow, srp);

        String[] names = new String[] {
            "无障碍服务", "启动延迟", "守护模式",
            "无障碍设置", "系统设置", "原生设置",
            "急救开关", "卡死自修", "开关ADB"
        };
        String[] caps = new String[] {
            acc ? "开" : "关",
            delay + " 秒",
            mode == 1 ? "常驻" : "仅开机一次",
            "系统页",
            "原厂设置",
            "安卓设置",
            rescueOn ? "开" : "关",
            storm ? "开" : "关",
            adb == 1 ? "开" : "关"
        };
        int[] kinds = new int[] {
            acc ? 1 : 2, 0,
            mode == 1 ? 1 : 2, 0,
            0,
            0,
            rescueOn ? 1 : 2, storm ? 1 : 2, adb == 1 ? 1 : 2
        };
        String[] icons = new String[] {
            "ic_person", "ic_reboot", "ic_shield_on",
            "ic_sliders", "ic_gear", "ic_apps",
            "ic_power", "ic_shield_off", "ic_code"
        };

        int cw = dp(168), ch = dp(82), gx = dp(14), gy = dp(8);
        int total = names.length;
        int rows = (total + 2) / 3;
        View[] cells = new View[total];
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_HORIZONTAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-2, -2);
            rlp.bottomMargin = gy;
            if (r == 0) rlp.topMargin = dp(8);
            root.addView(row, rlp);
            for (int c = 0; c < 3; c++) {
                int idx = r * 3 + c;
                if (idx >= total) break;
                View cellView = cell(idx, icons[idx], names[idx], caps[idx], kinds[idx]);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(cw, ch);
                clp.leftMargin = gx / 2;
                clp.rightMargin = gx / 2;
                row.addView(cellView, clp);
                cells[idx] = cellView;
            }
        }

        // 底部：IP + 内存 + 存储
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(470), -2);
        blp.topMargin = dp(20);
        root.addView(bottom, blp);

        ipView = new TextView(this);
        ipView.setText("IP " + getIp());
        ipView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        ipView.setTextColor(C_IP);
        ipView.setGravity(Gravity.CENTER);
        ipView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams iplp = new LinearLayout.LayoutParams(-2, -2);
        iplp.bottomMargin = dp(4);
        bottom.addView(ipView, iplp);

        View[] mf = new View[1], ms = new View[1];
        TextView[] mv = new TextView[1];
        bottom.addView(barRow("内存", C_MEM, mf, ms, mv));
        memFill = mf[0];
        memSpace = ms[0];
        memVal = mv[0];

        View[] sf = new View[1], ss = new View[1];
        TextView[] sv = new TextView[1];
        LinearLayout.LayoutParams slp2 = new LinearLayout.LayoutParams(-1, -2);
        slp2.topMargin = dp(4);
        bottom.addView(barRow("存储", C_STO, sf, ss, sv), slp2);
        stoFill = sf[0];
        stoSpace = ss[0];
        stoVal = sv[0];


        // 右侧贴边竖排：所有桌面，点一下直接切过去
        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        side.setGravity(Gravity.CENTER_HORIZONTAL);
        side.setClipChildren(false);
        side.setClipToPadding(false);

        TextView sideTitle = new TextView(this);
        sideTitle.setText("桌 面");
        sideTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        sideTitle.setTextColor(C_SUB);
        sideTitle.setGravity(Gravity.CENTER);
        sideTitle.setIncludeFontPadding(false);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(-2, -2);
        stlp.topMargin = dp(2);
        stlp.bottomMargin = dp(8);
        side.addView(sideTitle, stlp);

        for (int i = 0; i < homePkgs.size(); i++) {
            View sc = sideCell(9 + i, i);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(118), dp(65));
            sp.bottomMargin = dp(8);
            side.addView(sc, sp);
        }

        // 左侧贴边：操作日志（只读、最多 10 行、一行一条、不可选中）
        LinearLayout logCol = new LinearLayout(this);
        logCol.setOrientation(LinearLayout.VERTICAL);
        logCol.setGravity(Gravity.CENTER_HORIZONTAL);

        // 运行状态：只列主功能区看不出来的四项，绿=在跑，红=没跑
        TextView stHead = new TextView(this);
        stHead.setText("运 行 状 态");
        stHead.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        stHead.setTextColor(C_SUB);
        stHead.setGravity(Gravity.CENTER);
        stHead.setIncludeFontPadding(false);
        LinearLayout.LayoutParams sthlp = new LinearLayout.LayoutParams(-2, -2);
        sthlp.bottomMargin = dp(4);
        logCol.addView(stHead, sthlp);

        stAcc = statusRow(logCol, "守护绑定");
        stKey = statusRow(logCol, "按键过滤");
        heartbeatRow(logCol);
        stWd = statusRow(logCol, "看门狗");
        LinearLayout wdRow = lastStatusRow;
        if (wdRow != null) {
            for (int i = 0; i < stWdDots.length; i++) {
                stWdDots[i] = dotView();
                wdRow.addView(stWdDots[i], dotLp());
            }
        }
        refreshStatus();
        handler.removeCallbacks(statusTick);
        handler.post(statusTick);

        View sepLog = new View(this);
        sepLog.setBackgroundColor(C_LINE);
        LinearLayout.LayoutParams seplp = new LinearLayout.LayoutParams(dp(96), dp(1));
        seplp.bottomMargin = dp(6);
        logCol.addView(sepLog, seplp);

        TextView logTitle = new TextView(this);
        logTitle.setText("操 作 日 志");
        logTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        logTitle.setTextColor(C_SUB);
        logTitle.setGravity(Gravity.CENTER);
        logTitle.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lolp = new LinearLayout.LayoutParams(-2, -2);
        lolp.bottomMargin = dp(5);
        logCol.addView(logTitle, lolp);

        ArrayList<String> logs = OpLog.lines(this);
        if (logs.isEmpty()) {
            TextView empty = logLineView("暂无记录");
            empty.setTextColor(C_DETAIL);
            logCol.addView(empty);
        } else {
            for (int i = 0; i < logs.size(); i++) {
                logCol.addView(logLineView(logs.get(i)));
            }
        }

        FrameLayout.LayoutParams logFp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        logFp.gravity = Gravity.LEFT | Gravity.CENTER_VERTICAL;
        logFp.leftMargin = dp(6);
        frame.addView(logCol, logFp);

        FrameLayout.LayoutParams mainLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        mainLp.gravity = Gravity.CENTER_VERTICAL | Gravity.CENTER_HORIZONTAL;
        mainLp.topMargin = 0;
        frame.addView(root, mainLp);
        FrameLayout.LayoutParams sideFp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        sideFp.gravity = Gravity.RIGHT | Gravity.CENTER_VERTICAL;
        sideFp.rightMargin = dp(6);
        frame.addView(side, sideFp);

        // 桌面栏的顶和主网格第一行对齐（主网格的高度随标题、进度条变化，所以排完版再量一次）
        final View sideRoot = side;
        final View firstCell = cells[0];
        if (firstCell != null) {
            side.post(new Runnable() {
                public void run() {
                    int[] a = new int[2];
                    int[] b = new int[2];
                    firstCell.getLocationInWindow(a);
                    sideRoot.getLocationInWindow(b);
                    sideRoot.setTranslationY(a[1] - b[1]);
                }
            });
        }

        focusLock = true;
        setContentView(frame);

        View toFocus = null;
        if (lastFocus >= 9) {
            int si = lastFocus - 9;
            if (si < sideBoxes.size()) toFocus = sideBoxes.get(si);
        } else if (lastFocus >= 0 && lastFocus < cells.length) {
            toFocus = cells[lastFocus];
        }
        if (toFocus == null) toFocus = cells.length > 4 ? cells[4] : cells[0];
        if (toFocus != null) toFocus.requestFocus();
        handler.postDelayed(new Runnable() {
            public void run() { focusLock = false; }
        }, 700L);
    }

    // ---------- 取数 ----------

    private void startTick() {
        stopTick();
        tick = new Runnable() {
            public void run() {
                long total = memTotalKb(), avail = memAvailKb();
                if (total > 0) {
                    float r = 1f - (float) avail / (float) total;
                    setBar(memFill, memSpace, r);
                    memVal.setText(gb(total - avail) + " / " + gb(total));
                }
                refreshStatus();
                long[] st = storage();
                if (st[1] > 0) {
                    float r = (float) (st[1] - st[0]) / (float) st[1];
                    setBar(stoFill, stoSpace, r);
                    stoVal.setText(gb(st[1] - st[0]) + " / " + gb(st[1]));
                }
                handler.postDelayed(this, TICK_MS);
            }
        };
        handler.postDelayed(tick, 200);
    }

    private void stopTick() {
        if (tick != null) {
            handler.removeCallbacks(tick);
            tick = null;
        }
    }

    private void setBar(View fill, View space, float ratio) {
        if (fill == null || space == null) return;
        if (ratio < 0) ratio = 0;
        if (ratio > 1) ratio = 1;
        LinearLayout.LayoutParams f = (LinearLayout.LayoutParams) fill.getLayoutParams();
        f.weight = Math.max(ratio, 0.0001f);
        fill.setLayoutParams(f);
        LinearLayout.LayoutParams s = (LinearLayout.LayoutParams) space.getLayoutParams();
        s.weight = Math.max(1f - ratio, 0.0001f);
        space.setLayoutParams(s);
    }

    private long memTotalKb() {
        return memVal("/proc/meminfo", "MemTotal:");
    }

    private long memAvailKb() {
        long avail = memVal("/proc/meminfo", "MemAvailable:");
        if (avail > 0) return avail;
        long t = memTotalKb();
        long free = memVal("/proc/meminfo", "MemFree:");
        return t - free;
    }

    private long memVal(String path, String key) {
        try {
            BufferedReader br = new BufferedReader(new FileReader(path));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(key)) {
                    br.close();
                    String[] p = line.split("\\s+");
                    return Long.parseLong(p[p.length - 2]);
                }
            }
            br.close();
        } catch (Throwable t) {
        }
        return 0;
    }

    /** 返回 {可用KB, 总KB}，取 /data 分区（8G 盒子实际可用空间都在这） */
    private long[] storage() {
        try {
            StatFs sf = new StatFs("/data");
            long bs = sf.getBlockSize();
            long avail = (long) sf.getAvailableBlocks() * bs / 1024L;
            long total = (long) sf.getBlockCount() * bs / 1024L;
            return new long[] { avail, total };
        } catch (Throwable t) {
            return new long[] { 0, 0 };
        }
    }

    private String gb(long kb) {
        if (kb >= 1048576L) return String.format(Locale.US, "%.1fG", kb / 1048576.0);
        return String.format(Locale.US, "%dM", Math.round(kb / 1024.0));
    }

    private String getIp() {
        String[] props = new String[] { "dhcp.eth0.ipaddress", "dhcp.wlan0.ipaddress", "net.dns1" };
        for (int i = 0; i < props.length; i++) {
            String v = sysProp(props[i]);
            if (v != null && v.length() > 0 && v.indexOf('.') > 0) return v;
        }
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (ni.isLoopback() || !ni.isUp()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        String ip = a.getHostAddress();
                        if (ip != null && ip.indexOf('.') > 0) return ip;
                    }
                }
            }
        } catch (Throwable t) {
        }
        String w = null;
        try {
            w = Settings.Global.getString(getContentResolver(), "wifi_ip_address");
        } catch (Throwable t) {
        }
        return (w != null && w.length() > 0) ? w : "未知";
    }

    private String sysProp(String k) {
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = c.getMethod("get", String.class);
            Object v = m.invoke(null, k);
            return v == null ? "" : v.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    // ---------- 交互 ----------

    /** 急救总开关：关掉后守护不干活、开机不自愈、无障碍条目也摘掉 */
    private boolean rescueOn() {
        return prefs.getInt("enable", 1) == 1;
    }

    private void setRescueOn(boolean on) {
        prefs.edit().putInt("enable", on ? 1 : 0).apply();
        setSuppress();
        writeAcc(on);
        if (on) GuardService.scheduleWatchdog(this);
    }

    /** 告诉守护：接下来 3 秒别动手（刚改过无障碍，焦点窗口还在乱） */
    private void setSuppress() {
        try {
            prefs.edit().putLong("suppressUntil", System.currentTimeMillis() + 3000L).apply();
        } catch (Throwable t) {
        }
    }

    private void handle(int idx) {
        switch (idx) {
            case 0: {
                boolean on = accOn();
                setSuppress();
                if (writeAcc(!on)) {
                    OpLog.add(this, !on ? "开无障碍" : "关无障碍");
                    toast(!on ? "已开启无障碍服务" : "已关闭无障碍服务");
                } else {
                    toast("写入失败：需要 adb 授予 WRITE_SECURE_SETTINGS");
                }
                // 别立刻重建界面，等系统把绑定抖完
                handler.postDelayed(new Runnable() {
                    public void run() {
                        buildUi();
                    }
                }, 260L);
                break;
            }
            case 1:
                delayDialog();
                break;
            case 2: {
                int cur = prefs.getInt("mode", 1);
                prefs.edit().putInt("mode", cur == 1 ? 0 : 1).apply();
                OpLog.add(this, cur == 1 ? "守护→仅开机一次" : "守护→常驻");
                toast(cur == 1 ? "守护模式：仅开机一次" : "守护模式：常驻");
                buildUi();
                break;
            }
            case 3: {
                // 无障碍设置页；返回键回到本页
                setSuppress();
                try {
                    startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    OpLog.add(MainActivity.this, "跳无障碍设置");
                } catch (Throwable t) {
                    toast("打不开无障碍设置");
                }
                break;
            }
            case 4: {
                // 原厂设置（com.huawei.settings）；返回键回到本页
                OpLog.add(this, "跳系统设置");
                setSuppress();
                boolean ok = false;
                try {
                    Intent i = new Intent(Intent.ACTION_MAIN);
                    i.setClassName(VENDOR_SETTINGS_PKG, "com.huawei.settings.SettingsMainActivity");
                    startActivity(i);
                    ok = true;
                } catch (Throwable t) {
                    ok = false;
                }
                if (!ok) {
                    try {
                        startActivity(new Intent(Settings.ACTION_SETTINGS));
                        ok = true;
                    } catch (Throwable t2) {
                    }
                }
                if (!ok) toast("打不开系统设置");
                break;
            }
            case 5: {
                OpLog.add(this, "跳原生设置");
                setSuppress();
                try {
                    // 不加 NEW_TASK：留在同一个任务栈里，返回键能回到急救界面
                    Intent i = new Intent(Intent.ACTION_MAIN);
                    i.setClassName(SETTINGS_PKG, "com.android.settings.Settings");
                    startActivity(i);
                } catch (Throwable t) {
                    toast("打不开系统设置");
                }
                break;
            }
            case 6: {
                boolean on = rescueOn();
                setRescueOn(!on);
                OpLog.add(this, on ? "关急救" : "开急救");
                toast(on ? "急救已关闭：守护停止，无障碍已摘除"
                        : "急救已开启：守护 + 开机自愈");
                handler.postDelayed(new Runnable() {
                    public void run() {
                        buildUi();
                    }
                }, 260L);
                break;
            }
            case 7: {
                boolean cur = prefs.getBoolean("storm", true);
                prefs.edit().putBoolean("storm", !cur).apply();
                OpLog.add(this, cur ? "关自修" : "开自修");
                toast(cur ? "卡死自修：关（内存吃紧也直接拉起）" : "卡死自修：开（吃紧先修复再拉起）");
                buildUi();
                break;
            }
            case 8: {
                int cur = adbState();
                int next = cur == 1 ? 0 : 1;
                boolean ok = false;
                try {
                    ok = Settings.Global.putInt(getContentResolver(), "adb_enabled", next);
                } catch (Throwable t) {
                }
                OpLog.add(this, ok ? (next == 1 ? "开ADB" : "关ADB") : "改ADB失败");
                toast(ok ? (next == 1 ? "adb 已开启（重启后生效）" : "adb 已关闭（重启后生效）")
                        : "写入失败：无权限");
                buildUi();
                break;
            }
            default:
                break;
        }
    }

    /** 启动延迟：弹小面板自己调，-5 / -1 / +1 / +5，可存任意秒数 */
    private void delayDialog() {
        final int[] val = new int[] { prefs.getInt("delay", 2) };

        final android.app.Dialog dlg = new android.app.Dialog(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(dp(28), dp(20), dp(28), dp(18));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xFF232C4A, 0xFF121826 });
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(2), 0xFF4C639E);
        box.setBackgroundDrawable(bg);

        TextView t = new TextView(this);
        t.setText("启动延迟");
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        t.setTextColor(C_NAME);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        box.addView(t);

        final TextView num = new TextView(this);
        num.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f);
        num.setTextColor(C_CAP_ON);
        num.setGravity(Gravity.CENTER);
        num.setTypeface(Typeface.DEFAULT_BOLD);
        num.setIncludeFontPadding(false);
        num.setText(val[0] + " 秒");
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-2, -2);
        nlp.topMargin = dp(10);
        nlp.bottomMargin = dp(12);
        box.addView(num, nlp);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER);
        String[] steps = new String[] { "-5", "-1", "+1", "+5" };
        int[] delta = new int[] { -5, -1, 1, 5 };
        View first = null;
        for (int i = 0; i < steps.length; i++) {
            final int d = delta[i];
            TextView b = smallBtn(steps[i]);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(64), dp(40));
            blp.leftMargin = dp(5);
            blp.rightMargin = dp(5);
            row1.addView(b, blp);
            if (i == 0) first = b;
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    val[0] = Math.max(0, Math.min(60, val[0] + d));
                    num.setText(val[0] + " 秒");
                }
            });
        }
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(-2, -2);
        r1lp.bottomMargin = dp(12);
        box.addView(row1, r1lp);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER);
        TextView cancel = smallBtn("取消");
        LinearLayout.LayoutParams c1 = new LinearLayout.LayoutParams(dp(96), dp(42));
        c1.rightMargin = dp(8);
        row2.addView(cancel, c1);
        final TextView ok = smallBtn("保存");
        ok.setTextColor(0xFF7CE8B0);
        LinearLayout.LayoutParams c2 = new LinearLayout.LayoutParams(dp(96), dp(42));
        c2.leftMargin = dp(8);
        row2.addView(ok, c2);
        box.addView(row2);

        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dlg.dismiss();
            }
        });
        ok.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                prefs.edit().putInt("delay", val[0]).apply();
                OpLog.add(MainActivity.this, "延迟→" + val[0] + "秒");
                dlg.dismiss();
                toast("启动延迟：" + val[0] + " 秒");
                buildUi();
            }
        });

        dlg.setContentView(box);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
        dlg.show();
        ok.requestFocus();
    }

    private TextView smallBtn(String s) {
        TextView b = new TextView(this);
        b.setText(s);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        b.setTextColor(C_NAME);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setFocusable(true);
        b.setClickable(true);
        GradientDrawable n = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xFF2B365C, 0xFF141B30 });
        n.setCornerRadius(dp(8));
        n.setStroke(dp(1), C_BD);
        GradientDrawable f = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { 0xFF4C639E, 0xFF27365E });
        f.setCornerRadius(dp(8));
        f.setStroke(dp(3), C_BD_FOC);
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[] { android.R.attr.state_focused }, f);
        sl.addState(new int[] { android.R.attr.state_pressed }, f);
        sl.addState(new int[] {}, n);
        b.setBackgroundDrawable(sl);
        b.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                float sc = has ? 1.06f : 1f;
                v.animate().scaleX(sc).scaleY(sc).setDuration(100).start();
            }
        });
        return b;
    }

    /**
     * 该包真正的启动入口：先找它声明为 HOME 的 Activity（桌面一般是这个），
     * 再退到 LAUNCHER/INFO 入口。返回 null 表示这个包没有可用入口。
     */
    private Intent launcherIntentFor(String pkg) {
        if (pkg == null || pkg.length() == 0) return null;
        try {
            Intent q = new Intent(Intent.ACTION_MAIN);
            q.addCategory(Intent.CATEGORY_HOME);
            List<ResolveInfo> ris = getPackageManager().queryIntentActivities(q, 0);
            if (ris != null) {
                for (int k = 0; k < ris.size(); k++) {
                    ResolveInfo ri = ris.get(k);
                    if (ri == null || ri.activityInfo == null) continue;
                    if (pkg.equals(ri.activityInfo.packageName)) {
                        Intent i = new Intent(Intent.ACTION_MAIN);
                        i.setClassName(ri.activityInfo.packageName, ri.activityInfo.name);
                        return i;
                    }
                }
            }
        } catch (Throwable e) {
        }
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) return i;
        } catch (Throwable e) {
        }
        return null;
    }

    /**
     * 回桌面：点名目标桌面真实的 Activity 启动（绕开 CATEGORY_HOME 被系统
     * 重定向到默认桌面的问题）；目标不可用时依次退到其它三方桌面、原厂桌面。
     * 全都不行就留在本页并提示，绝不静默落到系统桌面。
     */
    /**
     * 退出急救：先点名拉起当前选中的桌面，再关掉之前那个桌面进程，最后收掉本页。
     * 先杀旧桌面会让系统把原厂桌面顶上来闪一下，所以杀的动作排在新桌面起来之后。
     */
    private void exitToDesktop() {
        final String now = target();
        final String old = prefs.getString("prevTarget", prevTarget);
        prefs.edit().putString("prevTarget", now).apply();
        boolean needKill = old != null && old.length() > 0
                && !old.equals(now) && !old.equals(ORIGIN) && !old.equals(getPackageName());
        if (needKill) {
            handler.postDelayed(new Runnable() {
                public void run() {
                    try {
                        android.app.ActivityManager am = (android.app.ActivityManager)
                                getSystemService(ACTIVITY_SERVICE);
                        am.killBackgroundProcesses(old);
                        OpLog.add(MainActivity.this, "关掉旧桌面");
                    } catch (Throwable t) {
                    }
                }
            }, 1500L);
        }
        launchTarget();
    }

    private void launchTarget() {
        String t = target();
        Intent i = launcherIntentFor(t);
        String from = t;
        if (i == null) {
            for (int k = 0; k < homePkgs.size(); k++) {
                String p = homePkgs.get(k);
                if (p.equals(t) || p.equals(getPackageName())) continue;
                Intent alt = launcherIntentFor(p);
                if (alt != null) {
                    i = alt;
                    from = p;
                    break;
                }
            }
        }
        if (i == null) {
            Intent alt = launcherIntentFor(ORIGIN);
            if (alt != null) {
                i = alt;
                from = ORIGIN;
            }
        }
        if (i == null) {
            toast("没找到可用的桌面应用");
            return;
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(i);
            finish();
        } catch (Throwable e) {
            toast("拉起失败：" + from);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            long now = System.currentTimeMillis();
            if (now - lastBackAt <= 2000L) {
                exitToDesktop();
            } else {
                lastBackAt = now;
                toast("再按一次返回键退出");
            }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public void onResume() {
        super.onResume();
        buildUi();
        if (memFill != null) startTick();
        handler.removeCallbacks(statusTick);
        handler.post(statusTick);
        // 运行中标记：进急救刷一次，3 秒后再补一次（桌面可能刚被拉起，进程还没就位）
        handler.removeCallbacks(runRefreshTick);
        markRunning();
        handler.postDelayed(runRefreshTick, 3000L);
        if (!repairedOnce) {
            repairedOnce = true;
            // 讯飞那两条无障碍会自动被写回来，且会吞掉遥控按键：进来先清一遍
            if (rescueOn() && GuardService.enforceSelfOnly(this)) {
                OpLog.add(this, "清理其它无障碍");
                dropAccCache();
            }
            // 覆盖安装后系统会把我们的无障碍条目摘掉：急救开着就自动写回一次
            if (rescueOn() && !accOn()) {
                setSuppress();
                if (writeAcc(true)) {
                    OpLog.add(this, "急救自动重绑");
                    handler.postDelayed(new Runnable() {
                        public void run() {
                            buildUi();
                        }
                    }, 350L);
                }
            } else {
                autoRepair();
            }
        }
    }

    /**
     * 急救入口自带一次自愈：无障碍已启用但可能没真正绑定（固件重复写条目会导致
     * 开机不重绑），这里把总开关 0→1 抖一下，强制 AccessibilityManager 重新绑定。
     * 只在本次打开时做一次，不常驻、不后台跑。
     */
    private void autoRepair() {
        if (!accOn()) return;
        final ContentResolver cr = getContentResolver();
        setSuppress();
        try {
            Settings.Secure.putInt(cr, "accessibility_enabled", 0);
        } catch (Throwable t) {
            return;
        }
        // 400ms 后写回，不在主线程睡，避免界面卡住 / 被判无响应
        handler.postDelayed(new Runnable() {
            public void run() {
                try {
                    Settings.Secure.putInt(cr, "accessibility_enabled", 1);
                    OpLog.add(MainActivity.this, "刷新无障碍绑定");
                    toast("已刷新无障碍绑定");
                } catch (Throwable t) {
                }
            }
        }, 400L);
    }

    @Override
    public void onPause() {
        super.onPause();
        stopTick();
        handler.removeCallbacks(statusTick);
    }
}
