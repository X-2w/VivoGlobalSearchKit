package com.vivokit.gsmod;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;

import java.util.List;

/**
 * 配置读写。
 * <p>
 * 模块 App 进程：直接写 SharedPreferences，同时写一份到 ContentProvider 供被注入进程读取。
 * 被注入进程：见 {@link HookPrefs}。
 */
public final class Prefs {

    public static final String PREFS_NAME = "vsk";
    public static final String KEY_CFG = "cfg";
    public static final String KEY_TABS = "tabs";
    public static final String AUTHORITY = "com.vivokit.gsmod.config";
    public static final Uri URI_CFG = Uri.parse("content://" + AUTHORITY + "/cfg");
    public static final Uri URI_TABS = Uri.parse("content://" + AUTHORITY + "/tabs");

    private Prefs() {
    }

    public static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static Config load(Context ctx) {
        String json = null;
        try {
            json = sp(ctx).getString(KEY_CFG, null);
        } catch (Throwable ignored) {
        }
        if (json == null) {
            // 兼容旧版本：XSharedPreferences 里可能已存在
            try {
                ContentResolver cr = ctx.getContentResolver();
                Cursor c = cr.query(URI_CFG, null, null, null, null);
                if (c != null) {
                    if (c.moveToFirst()) json = c.getString(0);
                    c.close();
                }
            } catch (Throwable ignored) {
            }
        }
        return Config.fromJson(json);
    }

    public static void save(Context ctx, Config cfg) {
        try {
            sp(ctx).edit().putString(KEY_CFG, cfg.toJson()).commit();
        } catch (Throwable ignored) {
        }
        // 通知注入进程丢掉配置缓存，改完立刻生效（不用重启进程）
        try {
            android.content.Intent i = new android.content.Intent(Hooks.ACTION_CONFIG_CHANGED);
            i.setPackage(Hooks.PKG);
            i.addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 被注入进程回传的真实 tab 列表 ----------------

    public static String loadTabs(Context ctx) {
        try {
            return sp(ctx).getString(KEY_TABS, null);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void saveTabs(Context ctx, String json) {
        try {
            sp(ctx).edit().putString(KEY_TABS, json).commit();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 合并式保存：被注入进程每次回传的可能是“当前启用中的 tab”，
     * 如果直接覆盖，用户把某个 tab 停用后它就会从设置页彻底消失（这就是
     * “停用区只剩一个百度搜索”的根因）。这里按 id 做并集，旧记录保留。
     */
    public static void mergeTabs(Context ctx, String json) {
        if (json == null) return;
        try {
            org.json.JSONObject byId = new org.json.JSONObject();
            java.util.List<String> order = new java.util.ArrayList<>();

            String old = loadTabs(ctx);
            if (old != null) {
                try {
                    org.json.JSONArray oa = new org.json.JSONArray(old);
                    for (int i = 0; i < oa.length(); i++) {
                        org.json.JSONObject o = oa.optJSONObject(i);
                        if (o == null) continue;
                        String id = o.optString("id", "");
                        if (id.isEmpty() || byId.has(id)) continue;
                        byId.put(id, o);
                        order.add(id);
                    }
                } catch (Throwable ignored) {
                }
            }

            org.json.JSONArray na = new org.json.JSONArray(json);
            for (int i = 0; i < na.length(); i++) {
                org.json.JSONObject o = na.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                if (id.isEmpty()) continue;
                if (!byId.has(id)) order.add(id);
                byId.put(id, o);
            }

            org.json.JSONArray out = new org.json.JSONArray();
            for (String id : order) {
                org.json.JSONObject o = byId.optJSONObject(id);
                if (o != null) out.put(o);
            }
            saveTabs(ctx, out.toString());
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 被注入进程回传的“卡片类型 → 名称” ----------------

    public static final String KEY_CARDS = "cards";

    public static void saveCards(Context ctx, String json) {
        try {
            sp(ctx).edit().putString(KEY_CARDS, json).commit();
        } catch (Throwable ignored) {
        }
    }

    public static String loadCardsJson(Context ctx) {
        try {
            return sp(ctx).getString(KEY_CARDS, null);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 某个 tab 下出现过的卡片 typeId 列表。 */
    public static List<int[]> loadCards(Context ctx, String tabType) {
        List<int[]> out = new java.util.ArrayList<>();
        String json = loadCardsJson(ctx);
        if (json == null || tabType == null) return out;
        try {
            org.json.JSONObject all = new org.json.JSONObject(json);
            org.json.JSONArray arr = all.optJSONArray(tabType);
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                out.add(new int[]{o.optInt("t", -1)});
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 卡片名称（任一 tab 下捕获到的即可）。 */
    public static String cardName(Context ctx, int typeId) {
        String json = loadCardsJson(ctx);
        if (json == null) return null;
        try {
            org.json.JSONObject all = new org.json.JSONObject(json);
            for (java.util.Iterator<String> it = all.keys(); it.hasNext(); ) {
                org.json.JSONArray arr = all.optJSONArray(it.next());
                if (arr == null) continue;
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject o = arr.optJSONObject(i);
                    if (o != null && o.optInt("t", -1) == typeId) {
                        String n = o.optString("n", "");
                        if (!n.isEmpty()) return n;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ---------------- 注入进程回传的运行日志 ----------------

    public static final String KEY_LOG = "runlog";

    /** 追加日志，只保留最后 400 行，避免无限增长。 */
    public static synchronized void appendLog(Context ctx, String lines) {
        if (lines == null || lines.isEmpty()) return;
        try {
            SharedPreferences p = sp(ctx);
            String old = p.getString(KEY_LOG, "");
            String all = (old == null ? "" : old) + lines;
            String[] arr = all.split("\n");
            if (arr.length > 400) {
                StringBuilder sb = new StringBuilder();
                for (int i = arr.length - 400; i < arr.length; i++) sb.append(arr[i]).append('\n');
                all = sb.toString();
            }
            p.edit().putString(KEY_LOG, all).apply();
        } catch (Throwable ignored) {
        }
    }

    public static String loadLog(Context ctx) {
        try {
            String s = sp(ctx).getString(KEY_LOG, "");
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    public static void clearLog(Context ctx) {
        try {
            sp(ctx).edit().remove(KEY_LOG).apply();
        } catch (Throwable ignored) {
        }
    }

    // ---------------- Provider 写入（模块进程） ----------------

    static void publishToProvider(Context ctx, Config cfg, String tabsJson) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues v = new ContentValues();
            v.put("json", cfg.toJson());
            if (cfg != null) cr.update(URI_CFG, v, null, null);
            if (tabsJson != null) {
                ContentValues v2 = new ContentValues();
                v2.put("json", tabsJson);
                cr.update(URI_TABS, v2, null, null);
            }
        } catch (Throwable ignored) {
        }
    }

    public static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s);
        }
        return sb.toString();
    }
}
