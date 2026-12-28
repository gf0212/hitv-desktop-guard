package com.doubao.rescue;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

/**
 * 简易操作日志：全部塞在 guard 这个 SharedPreferences 的一个字符串里，
 * 一行一条、最新在最上面、最多留 14 条（左侧还有空间，多留几条方便追问题），界面上只读展示。
 */
public class OpLog {

    public static final String KEY = "oplog";
    public static final int MAX = 18;

    private static SharedPreferences p(Context ctx) {
        return ctx.getSharedPreferences("guard", Context.MODE_PRIVATE);
    }

    /** 记一条：自动加 HH:mm:ss 时间戳，只保留最近 MAX 条 */
    public static void add(Context ctx, String what) {
        try {
            String line = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + " "
                    + (what == null ? "" : what);
            String old = p(ctx).getString(KEY, "");
            StringBuilder sb = new StringBuilder(line);
            if (old != null && old.length() > 0) {
                String[] parts = old.split("\n");
                int n = 0;
                for (int i = 0; i < parts.length && n < MAX - 1; i++) {
                    if (parts[i] == null || parts[i].length() == 0) continue;
                    sb.append('\n').append(parts[i]);
                    n++;
                }
            }
            p(ctx).edit().putString(KEY, sb.toString()).apply();
        } catch (Throwable t) {
        }
    }

    /** 按显示顺序返回，最新在前 */
    public static ArrayList<String> lines(Context ctx) {
        ArrayList<String> out = new ArrayList<String>();
        try {
            String s = p(ctx).getString(KEY, "");
            if (s == null || s.length() == 0) return out;
            String[] parts = s.split("\n");
            for (int i = 0; i < parts.length && out.size() < MAX; i++) {
                if (parts[i] != null && parts[i].length() > 0) out.add(parts[i]);
            }
        } catch (Throwable t) {
        }
        return out;
    }

    public static void clear(Context ctx) {
        try {
            p(ctx).edit().putString(KEY, "").apply();
        } catch (Throwable t) {
        }
    }
}
