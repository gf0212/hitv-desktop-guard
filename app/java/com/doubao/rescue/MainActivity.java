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
    private int lastFocus = 0;
    private boolean repairedOnce = false;

    private final List<String> homePkgs = new ArrayList<String>();
    private final List<String> homeLabels = new ArrayList<String>();
    private final List<android.graphics.drawable.Drawable> homeIcons = new ArrayList<android.graphics.drawable.Drawable>();

    // 右侧桌面栏（动态改色用）
    private final List<LinearLayout> sideBoxes = new ArrayList<LinearLayout>();
    private final List<TextView> sideNames = new ArrayList<TextView>();
    private final List<ImageView> sideIcos = new ArrayList<ImageView>();

    private TextView targetCapView;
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
        if (!prefs.contains("delay")) prefs.edit().putInt("delay", 20).commit();
        if (!prefs.contains("mode")) prefs.edit().putInt("mode", 1).commit();
        if (!prefs.contains("storm")) prefs.edit().putBoolean("storm", true).commit();
    }

    private int res(String name) {
        return getResources().getIdentifier(name, "drawable", getPackageName());
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ---------- 状态 ----------

    private String accRaw() {
        try {
            String v = Settings.Secure.getString(getContentResolver(), "enabled_accessibility_services");
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    private boolean accOn() {
        return accRaw().indexOf(GuardService.SELF_SERVICE) >= 0;
    }

    private boolean writeAcc(boolean on) {
        try {
            ContentResolver cr = getContentResolver();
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
    private String pickTarget() {
        String saved = prefs.getString("target", null);
        if (saved != null && homePkgs.contains(saved)) return saved;
        List<String> third = new ArrayList<String>();
        for (int i = 0; i < homePkgs.size(); i++) {
            if (!isVendor(homePkgs.get(i))) third.add(homePkgs.get(i));
        }
        if (third.size() == 1) return third.get(0);
        if (third.size() > 1) {
            long best = -1;
            String bp = third.get(0);
            for (int i = 0; i < third.size(); i++) {
                try {
                    PackageInfo pi = getPackageManager().getPackageInfo(third.get(i), 0);
                    if (pi.firstInstallTime > best) {
                        best = pi.firstInstallTime;
                        bp = third.get(i);
                    }
                } catch (Throwable t) {
                }
            }
            return bp;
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
        box.addView(cp, clp);
        if (idx == 1) targetCapView = cp;

        box.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                lastFocus = idx;
                handle(idx);
            }
        });
        box.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                if (has) lastFocus = idx;
                float s = has ? 1.06f : 1f;
                v.animate().scaleX(s).scaleY(s).setDuration(120).start();
                ico.setColorFilter(has ? C_ICON_FOC : icol, PorterDuff.Mode.SRC_IN);
            }
        });
        return box;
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
        box.setBackgroundDrawable(sideBg(sel));

        final ImageView ico = new ImageView(this);
        if (pkgIndex < homeIcons.size() && homeIcons.get(pkgIndex) != null) {
            ico.setImageDrawable(homeIcons.get(pkgIndex));
        } else {
            int ir = res("ic_home");
            if (ir != 0) ico.setImageResource(ir);
            ico.setColorFilter(sel ? C_ICON_ON : C_ICON_OFF, PorterDuff.Mode.SRC_IN);
        }
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(20), dp(20));
        ilp.topMargin = dp(6);
        box.addView(ico, ilp);

        final TextView tv = new TextView(this);
        tv.setText(homeLabels.get(pkgIndex));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTextColor(sel ? 0xFFD6FFE8 : 0xFFFFD9D7);
        tv.setGravity(Gravity.CENTER);
        tv.setMaxLines(1);
        tv.setIncludeFontPadding(false);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
        tlp.topMargin = dp(3);
        box.addView(tv, tlp);

        sideBoxes.add(box);
        sideNames.add(tv);
        sideIcos.add(ico);

        box.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                lastFocus = focusId;
                if (pkgIndex < homePkgs.size()) {
                    prefs.edit().putString("target", homePkgs.get(pkgIndex)).commit();
                }
                refreshSide();
                Toast.makeText(MainActivity.this, "目标桌面：" + homeLabels.get(pkgIndex),
                        Toast.LENGTH_SHORT).show();
            }
        });
        box.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                if (has) lastFocus = focusId;
                float sc = has ? 1.05f : 1f;
                v.animate().scaleX(sc).scaleY(sc).setDuration(120).start();
            }
        });
        return box;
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

    /** 一条细进度条：label + 轨道 + 数值 */
    private View barRow(String label, int color, View[] outFill, View[] outSpace, TextView[] outVal) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView lb = new TextView(this);
        lb.setText(label);
        lb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        lb.setTextColor(C_DETAIL);
        lb.setIncludeFontPadding(false);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(34), -2);
        row.addView(lb, llp);

        LinearLayout track = new LinearLayout(this);
        track.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setColor(C_BARBG);
        tbg.setCornerRadius(dp(3));
        track.setBackgroundDrawable(tbg);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, dp(6), 1f);
        tlp.leftMargin = dp(6);
        tlp.rightMargin = dp(8);
        row.addView(track, tlp);

        View fill = new View(this);
        GradientDrawable fbg = new GradientDrawable();
        fbg.setColor(color);
        fbg.setCornerRadius(dp(3));
        fill.setBackgroundDrawable(fbg);
        track.addView(fill, new LinearLayout.LayoutParams(0, -1, 0.4f));

        View space = new View(this);
        track.addView(space, new LinearLayout.LayoutParams(0, -1, 0.6f));

        TextView val = new TextView(this);
        val.setText("--");
        val.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        val.setTextColor(C_DETAIL);
        val.setGravity(Gravity.RIGHT);
        val.setIncludeFontPadding(false);
        row.addView(val, new LinearLayout.LayoutParams(dp(96), -2));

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
        targetCapView = null;

        loadHomes();
        prefs.edit().putString("target", pickTarget()).commit();

        boolean acc = accOn();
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
        root.addView(title);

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
            "无障碍服务", "目标桌面", "启动延迟",
            "守护模式", "卡死自修", "返回桌面",
            "开关ADB", "原生设置", "无障碍设置"
        };
        String[] caps = new String[] {
            acc ? "开" : "关",
            targetLabel() + "（" + (targetIndex() + 1) + "/" + Math.max(1, homePkgs.size()) + "）",
            delay + " 秒",
            mode == 1 ? "常驻" : "仅开机一次",
            storm ? "开" : "关",
            "进入三方桌面",
            adb == 1 ? "开" : "关",
            "系统设置",
            "系统页"
        };
        int[] kinds = new int[] {
            acc ? 1 : 2, 0, 0,
            mode == 1 ? 1 : 2, storm ? 1 : 2, 0,
            adb == 1 ? 1 : 2, 0, 0
        };
        String[] icons = new String[] {
            "ic_person", "ic_home", "ic_reboot",
            "ic_shield_on", "ic_power", "ic_apps",
            "ic_code", "ic_gear", "ic_sliders"
        };

        int cw = dp(168), ch = dp(82), gx = dp(14), gy = dp(8);
        View[] cells = new View[9];
        for (int r = 0; r < 3; r++) {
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
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(420), -2);
        blp.topMargin = dp(6);
        root.addView(bottom, blp);

        ipView = new TextView(this);
        ipView.setText("IP " + getIp());
        ipView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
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
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(118), dp(62));
            sp.bottomMargin = dp(8);
            side.addView(sc, sp);
        }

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

        setContentView(frame);

        View toFocus = null;
        if (lastFocus >= 9) {
            int si = lastFocus - 9;
            if (si < sideBoxes.size()) toFocus = sideBoxes.get(si);
        } else if (lastFocus >= 0 && lastFocus < 9) {
            toFocus = cells[lastFocus];
        }
        if (toFocus == null) toFocus = cells[0];
        if (toFocus != null) toFocus.requestFocus();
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

    private void handle(int idx) {
        switch (idx) {
            case 0: {
                boolean on = accOn();
                if (writeAcc(!on)) {
                    toast(!on ? "已开启无障碍服务" : "已关闭无障碍服务");
                } else {
                    toast("写入失败：需要 adb 授予 WRITE_SECURE_SETTINGS");
                }
                buildUi();
                break;
            }
            case 1: {
                if (homePkgs.isEmpty()) {
                    toast("没找到可用的桌面应用");
                    break;
                }
                int next = (targetIndex() + 1) % homePkgs.size();
                prefs.edit().putString("target", homePkgs.get(next)).commit();
                refreshSide();
                Toast.makeText(this, "目标桌面：" + homeLabels.get(next), Toast.LENGTH_SHORT).show();
                break;
            }
            case 2:
                delayDialog();
                break;
            case 3: {
                int cur = prefs.getInt("mode", 1);
                prefs.edit().putInt("mode", cur == 1 ? 0 : 1).commit();
                toast(cur == 1 ? "守护模式：仅开机一次" : "守护模式：常驻");
                buildUi();
                break;
            }
            case 4: {
                boolean cur = prefs.getBoolean("storm", true);
                prefs.edit().putBoolean("storm", !cur).commit();
                toast(cur ? "卡死自修：关（内存吃紧也直接拉起）" : "卡死自修：开（吃紧先修复再拉起）");
                buildUi();
                break;
            }
            case 5:
                launchTarget();
                break;
            case 6: {
                int cur = adbState();
                int next = cur == 1 ? 0 : 1;
                boolean ok = false;
                try {
                    ok = Settings.Global.putInt(getContentResolver(), "adb_enabled", next);
                } catch (Throwable t) {
                }
                toast(ok ? (next == 1 ? "adb 已开启（重启后生效）" : "adb 已关闭（重启后生效）")
                        : "写入失败：无权限");
                buildUi();
                break;
            }
            case 7: {
                try {
                    Intent i = new Intent(Intent.ACTION_MAIN);
                    i.setClassName(SETTINGS_PKG, "com.android.settings.Settings");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    finish();
                } catch (Throwable t) {
                    toast("打不开系统设置");
                }
                break;
            }
            case 8: {
                try {
                    Intent i = new Intent("android.settings.ACCESSIBILITY_SETTINGS");
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    finish();
                } catch (Throwable t) {
                    toast("打不开无障碍设置");
                }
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
                prefs.edit().putInt("delay", val[0]).commit();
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
            launchTarget();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public void onResume() {
        super.onResume();
        buildUi();
        if (memFill != null) startTick();
        if (!repairedOnce) {
            repairedOnce = true;
            autoRepair();
        }
    }

    /**
     * 急救入口自带一次自愈：无障碍已启用但可能没真正绑定（固件重复写条目会导致
     * 开机不重绑），这里把总开关 0→1 抖一下，强制 AccessibilityManager 重新绑定。
     * 只在本次打开时做一次，不常驻、不后台跑。
     */
    private void autoRepair() {
        if (!accOn()) return;
        try {
            Settings.Secure.putInt(getContentResolver(), "accessibility_enabled", 0);
            Thread.sleep(400L);
            Settings.Secure.putInt(getContentResolver(), "accessibility_enabled", 1);
            toast("已刷新无障碍绑定");
        } catch (Throwable t) {
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        stopTick();
    }
}
