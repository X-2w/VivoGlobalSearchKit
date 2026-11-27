package com.vivokit.gsmod;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;

import de.robv.android.xposed.XSharedPreferences;

/**
 * 在被注入进程内读取配置。
 * <p>
 * 两条要求同时满足：
 * <ul>
 *   <li><b>快</b>：读配置发生在 WebView 拼地址、列表 getView 这些高频路径上，
 *       读到一次之后必须永久走内存，不能再做任何 IO。</li>
 *   <li><b>不能把默认值钉死</b>：注入时机很早（Application 还没创建），第一次可能读不到。
 *       如果这时把“默认配置”缓存下来，用户的所有设置（排序 / 停用 / 自定义 tab）就全失效了
 *       —— 这正是 v1.4.0 那个“功能全废”的 bug。所以没读到真实配置之前不认定缓存有效。</li>
 * </ul>
 */
public final class HookPrefs {

    private static final Object LOCK = new Object();

    /** 读到过真实配置才置 true；false 时 cached 只是临时默认值 */
    private static volatile boolean loaded;
    private static volatile Config cached;

    /** 读取失败后的退避时间点（elapsedRealtime） */
    private static volatile long retryAt;
    private static int fails;

    /**
     * 详细日志开关。热路径（onPageStarted / onReceivedHttpError 这些每次加载都要跑好几次的
     * 回调）用它做第一道判断：关着就直接 return，连取字段、拼字符串都不做。
     * 由 Config.verboseLog 同步过来，读它是纯 volatile 读，没有 IO。
     */
    public static volatile boolean verbose;

    private HookPrefs() {
    }

    public static Config get(Context ctx) {
        Config c = cached;
        if (c != null && loaded) return c;

        long now = SystemClock.elapsedRealtime();
        if (c != null && now < retryAt) return c;      // 刚失败过，先用默认值顶着

        synchronized (LOCK) {
            if (cached != null && loaded) return cached;
            long t = SystemClock.elapsedRealtime();
            if (cached != null && t < retryAt) return cached;

            String json = readXsp();
            if (json == null || json.isEmpty()) json = readProvider(ctx);

            if (json != null && !json.isEmpty()) {
                try {
                    cached = Config.fromJson(json);
                    loaded = true;
                    fails = 0;
                    verbose = cached.verboseLog;
                    return cached;
                } catch (Throwable t2) {
                    // 配置内容坏了：当作没读到，重试若干次后放弃
                }
            }

            // 没读到：不认定为“已加载”，按渐进间隔再试（不能一次失败就锁死 60s）
            fails++;
            retryAt = t + backoff(fails);
            if (cached == null) cached = new Config();
            return cached;
        }
    }

    /** 配置变更后主动失效（配置变更广播 / 重启广播时调用）。 */
    public static void invalidate() {
        synchronized (LOCK) {
            loaded = false;
            cached = null;
            retryAt = 0L;
            fails = 0;
        }
    }

    /** 只读缓存，不触发任何 IO / 反射；没加载好就返回 null。给高频路径用。 */
    public static Config peek() {
        return loaded ? cached : null;
    }

    /** 是否已经读到真实配置（false 说明现在用的是默认值）。 */
    public static boolean isLoaded() {
        return loaded;
    }

    /** 第 n 次失败的等待时间：前几次快速重试，之后逐步拉长，最长 60s。 */
    private static long backoff(int n) {
        if (n <= 6) return 300L;
        if (n <= 10) return 1_000L;
        if (n <= 14) return 3_000L;
        if (n <= 18) return 10_000L;
        return 60_000L;
    }

    private static String readProvider(Context ctx) {
        if (ctx == null) return null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            Uri uri = Uri.parse("content://" + Prefs.AUTHORITY + "/cfg");
            Cursor c = cr.query(uri, null, null, null, null);
            if (c == null) return null;
            try {
                if (c.moveToFirst()) {
                    String s = c.getString(0);
                    if (s != null && !s.isEmpty()) return s;
                }
            } finally {
                c.close();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String readXsp() {
        try {
            XSharedPreferences x = new XSharedPreferences(BuildConfig.APPLICATION_ID, Prefs.PREFS_NAME);
            x.reload();
            return x.getString(Prefs.KEY_CFG, null);
        } catch (Throwable t) {
            return null;
        }
    }
}
