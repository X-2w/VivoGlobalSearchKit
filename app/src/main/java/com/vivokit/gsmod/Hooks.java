package com.vivokit.gsmod;

import android.app.Activity;
import android.app.AndroidAppHelper;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** 全部注入逻辑。所有 hook 都是“读配置 → 决定是否改写”，停用/卸载模块即恢复原样。 */
public final class Hooks {

    public static final String PKG = "com.vivo.globalsearch";
    private static final String TAG = "[VivoSearchKit] ";

    private static final int CUSTOM_TYPE_BASE = 9000;
    private static final String CUSTOM_PREFIX = "vsk_";

    /** 综合页“网页搜索”区块（type 81 = adapter/k6） */
    private static final int TYPE_COMPREHENSIVE_WEB = 81;
    /** 官方“网页”tab 的 typeId（WebPageWebView.c 里的 Integer 参数） */
    private static final int TYPE_WEBPAGE_TAB = 2;
    /** 搜索来源引擎：抖音 */
    private static final int ENGINE_DOUYIN = 0x38a;

    private static final WeakHashMap<Object, Integer> LAST_VALID_TAB = new WeakHashMap<>();
    private static volatile String lastReported;
    /** tab 类型 → 该 tab 下出现过的卡片 typeId */
    private static final java.util.LinkedHashMap<String, java.util.LinkedHashSet<Integer>> TAB_CARDS
            = new java.util.LinkedHashMap<>();
    /** 卡片 typeId → 名称（取该卡片首条结果的标题） */
    private static final java.util.LinkedHashMap<Integer, String> TYPE_TITLES
            = new java.util.LinkedHashMap<>();
    private static volatile String lastCardsJson;
    private static ClassLoader sCl;

    private Hooks() {
    }

    /**
     * 防重入：日志里出现过两次 “install into”，说明同一个进程里 install 被调了两遍。
     * 大部分 hook 是幂等的（setResult 类），但 {@code fr.a.b()} 的 after hook 会把
     * 列表重建一遍——装两次就会把自定义 tab 加两遍。这里只放行第一次。
     */
    private static volatile boolean installed;

    public static void install(XC_LoadPackage.LoadPackageParam lp) {
        if (installed) {
            log("install skipped (already installed)");
            return;
        }
        installed = true;

        ClassLoader cl = lp.classLoader;
        sCl = cl;
        log("install into " + lp.packageName);

        safe(() -> hookTabProvider(cl));
        safe(() -> hookShortVideo(cl));
        safe(() -> hookCardNames(cl));
        safe(() -> hookComprehensiveWebNet(cl));
        safe(() -> hookExternalLinks());
        safe(() -> hookWebPageUrl(cl));
        safe(() -> hookWebViewClient(cl));
        safe(() -> hookLbGuard(cl));
        safe(() -> hookOpenBrowser(cl));
        safe(() -> hookWebTabName(cl));
        safe(() -> hookWebBgFade(cl));
        safe(() -> hookSettingsEntry(cl));
        safe(() -> hookKillReceiver(cl));
    }

    private interface Task {
        void run() throws Throwable;
    }

    private static void safe(Task t) {
        try {
            t.run();
        } catch (Throwable e) {
            log("hook failed: " + e);
        }
    }

    // ---------------- 版本兼容：混淆名在版本之间会变，按顺序试 ----------------
    // 三版对照（67.0 → 69.4 → 71.4）：
    //   fr.a   → gr.a   → hr.a          Tab 列表提供者
    //   gq.e   → hq.e   → iq.e          WebViewClient
    //   qt.c   → qt.c   → rt.c          结果列表适配器
    //   i0.F   → j0.G   → h0.G          “点开浏览器”出口
    //   k6     → j6     → k6            综合页网页区块适配器
    //   bq.g   → cq.g   → dq.g          SearchViewCallback
    //   kq.a   → lq.a   → mq.a          WebChangedListener
    //   SearchResultView.I → K（不变）  搜索开始
    //   jm.c.a(kp.h) → st.i.o() → tt.j.o()   取当前引擎
    //   Preference 点击监听 x.c() → x.d() → x.f()（按签名认，不写死）
    //   设置页构建 j() → k()（不变），设置页类名每版都变

    /** 依次尝试多个类名，返回第一个存在且带有指定方法的类（防止同名类撞车）。 */
    private static Class<?> findClassWith(ClassLoader cl, String[] names, String method,
                                          Object... params) {
        for (String n : names) {
            try {
                Class<?> c = XposedHelpers.findClass(n, cl);
                XposedHelpers.findMethodExact(c, method, params);
                return c;
            } catch (Throwable ignored) {
            }
        }
        throw new RuntimeException("no class has " + method + ": "
                + java.util.Arrays.toString(names));
    }

    /** 依次尝试多个类名，返回第一个存在的。 */
    private static Class<?> findAny(ClassLoader cl, String... names) {
        for (String n : names) {
            try {
                return XposedHelpers.findClass(n, cl);
            } catch (Throwable ignored) {
            }
        }
        throw new RuntimeException("class not found: " + java.util.Arrays.toString(names));
    }

    /** 依次尝试多个方法名，挂第一个存在的。 */
    private static void hookMethodAny(Class<?> cls, String[] names, Object... params) {
        for (String n : names) {
            try {
                XposedHelpers.findAndHookMethod(cls, n, params);
                return;
            } catch (Throwable ignored) {
            }
        }
        throw new RuntimeException("method not found: " + cls.getName()
                + " " + java.util.Arrays.toString(names));
    }

    /** 依次尝试“类名 × 方法名”，挂第一个签名对得上的。 */
    private static void hookOnAny(ClassLoader cl, String[] classes, String[] methods,
                                  Object... params) {
        for (String cn : classes) {
            Class<?> c;
            try {
                c = XposedHelpers.findClass(cn, cl);
            } catch (Throwable ignored) {
                continue;
            }
            for (String mn : methods) {
                try {
                    XposedHelpers.findAndHookMethod(c, mn, params);
                    return;
                } catch (Throwable ignored) {
                }
            }
        }
        throw new RuntimeException("no hook point: " + java.util.Arrays.toString(classes)
                + " " + java.util.Arrays.toString(methods));
    }

    /** WebViewClient：8.90.67.0 是 gq.e，8.90.69.4 是 hq.e，8.90.71.4 是 iq.e（同名类可能是别的类）。 */
    private static Class<?> webViewClient(ClassLoader cl) {
        Class<?> wv = XposedHelpers.findClass("com.vivo.v5.webkit.WebView", cl);
        return findClassWith(cl, new String[]{"gq.e", "hq.e", "iq.e"},
                "onPageFinished", wv, String.class);
    }

    /** 结果列表适配器：8.90.67.0/69.4 是 qt.c，8.90.71.4 是 rt.c。 */
    private static Class<?> resultAdapter(ClassLoader cl) {
        return findClassWith(cl, new String[]{"qt.c", "rt.c"}, "i",
                int.class, ArrayList.class, String.class, int.class, String.class);
    }

    // ---------------- 运行日志（注入进程 → 模块 App，用户可直接在 App 里复制） ----------------

    private static final java.util.ArrayDeque<String> LOG_BUF = new java.util.ArrayDeque<>();
    private static final Object LOG_LOCK = new Object();
    private static volatile long lastFlushAt;

    private static void log(String msg) {
        try {
            XposedBridge.log(TAG + msg);
        } catch (Throwable ignored) {
        }
        try {
            synchronized (LOG_LOCK) {
                LOG_BUF.addLast(stamp() + "  " + msg);
                while (LOG_BUF.size() > 300) LOG_BUF.removeFirst();
            }
            flushLogs(false);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 只在“详细日志”打开时记录。给每次页面加载都会跑好几次的回调用。
     * <p>
     * 关掉时这里是纯 volatile 读 + return，不会取反射字段、不会拼字符串、
     * 更不会写 logcat 和发广播——这是网页卡片加载速度优化里最实的一块。
     */
    private static void logv(String msg) {
        if (!HookPrefs.verbose) return;
        log(msg);
    }

    /** 详细日志是否打开（热路径第一道判断，等价于 {@code HookPrefs.verbose}）。 */
    private static boolean verbose() {
        return HookPrefs.verbose;
    }

    /** 日志时间戳：SimpleDateFormat 不便宜，按线程复用，避免高频回调里反复 new。 */
    private static final ThreadLocal<java.text.SimpleDateFormat> SDF =
            new ThreadLocal<java.text.SimpleDateFormat>() {
                @Override
                protected java.text.SimpleDateFormat initialValue() {
                    return new java.text.SimpleDateFormat("HH:mm:ss.SSS");
                }
            };

    private static String stamp() {
        try {
            return SDF.get().format(new java.util.Date());
        } catch (Throwable t) {
            return "";
        }
    }

    /** 把缓冲里的日志批量发给模块 App（节流 1.2s，避免高频回调把广播打爆）。 */
    private static void flushLogs(boolean force) {
        Context ctx = app();
        if (ctx == null) return;
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastFlushAt < 1200L) return;

        String payload;
        synchronized (LOG_LOCK) {
            if (LOG_BUF.isEmpty()) return;
            StringBuilder sb = new StringBuilder();
            for (String s : LOG_BUF) sb.append(s).append('\n');
            payload = sb.toString();
            LOG_BUF.clear();
        }
        lastFlushAt = now;
        try {
            Intent i = new Intent(ACTION_LOG);
            i.setPackage(BuildConfig.APPLICATION_ID);
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            i.putExtra("lines", payload);
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static final String ACTION_LOG = "com.vivokit.gsmod.LOG";

    private static Context app() {
        try {
            Application a = AndroidAppHelper.currentApplication();
            return a;
        } catch (Throwable t) {
            return null;
        }
    }

    // =====================================================================
    // 1. tab 列表：排序 / 隐藏 / 追加自定义源
    // =====================================================================

    private static void hookTabProvider(ClassLoader cl) {
        Class<?> cls = findClassWith(cl, new String[]{"gr.a", "fr.a", "hr.a"}, "b", Context.class);
        XposedBridge.hookAllMethods(cls, "b", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (param.args.length < 1 || !(param.args[0] instanceof Context)) return;
                    Context ctx = (Context) param.args[0];
                    Object res = param.getResult();
                    if (!(res instanceof List)) return;
                    List<?> src = (List<?>) res;

                    reportTabs(ctx, src);

                    Config cfg = HookPrefs.get(ctx);
                    if (!cfg.tabCustomize && !cfg.customTabs) return;

                    List<Object> out = buildList(src, cfg, ctx);
                    param.setResult(new CopyOnWriteArrayList<>(out));
                } catch (Throwable t) {
                    log("tabProvider: " + t);
                }
            }
        });
    }

    private static List<Object> buildList(List<?> src, Config cfg, Context ctx) {
        // 1) 官方 tab + 自定义源 tab 先合成一份完整列表
        List<Object> all = new ArrayList<>(src);

        if (cfg.customTabs) {
            for (Config.CustomTab ct : cfg.customList) {
                int tid = CUSTOM_TYPE_BASE + ct.uid;
                String key = Config.key(tid, "webpage");
                String url = cfg.tabUrls.get(key);
                if (url == null || url.isEmpty()) url = ct.templateUrl();
                Object tab = newTabItem(cfg.nameOf(key, ct.displayName()), "webpage", tid, url);
                if (tab != null) all.add(tab);
            }
        }

        // 2) 按用户配置的顺序重排（配置里没出现的保持原相对顺序排在后面）
        List<Object> ordered = new ArrayList<>();
        List<Object> remain = new ArrayList<>(all);
        if (cfg.tabCustomize) {
            for (String k : cfg.order) {
                Iterator<Object> it = remain.iterator();
                while (it.hasNext()) {
                    Object tab = it.next();
                    if (k.equals(keyOf(tab))) {
                        it.remove();
                        ordered.add(tab);
                        break;
                    }
                }
            }
        }
        ordered.addAll(remain);

        // 3) 过滤停用项 + 应用改名/改源
        List<Object> out = new ArrayList<>();
        for (Object tab : ordered) {
            if (cfg.tabCustomize && cfg.isDisabled(keyOf(tab)) && !isComprehensive(tab)) continue;
            applyName(tab, cfg);
            applyUrl(tab, cfg);
            out.add(tab);
        }
        return out;
    }

    /** “综合”永远不能被停用（配置里残留了旧数据也不认）。 */
    private static boolean isComprehensive(Object tab) {
        try {
            Object type = XposedHelpers.callMethod(tab, "getType");
            return "comprehensive".equals(String.valueOf(type));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void applyName(Object tab, Config cfg) {
        try {
            String k = keyOf(tab);
            String n = cfg.tabNames.get(k);
            if (n != null && !n.isEmpty()) {
                // getTabName(false) 优先返回 nameEn(s)，其次才是 name(r)，两个都写
                XposedHelpers.setObjectField(tab, "r", n);
                XposedHelpers.setObjectField(tab, "s", n);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 改“搜索源链接”：webpage 类 tab 的 TabItem.url 就是 String.format 模板，直接改 w 字段。 */
    private static void applyUrl(Object tab, Config cfg) {
        try {
            String k = keyOf(tab);
            String u = cfg.tabUrls.get(k);
            if (u != null && !u.isEmpty()) {
                XposedHelpers.setObjectField(tab, "w", u);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String keyOf(Object tab) {
        try {
            Object typeId = XposedHelpers.callMethod(tab, "getTypeId");
            Object type = XposedHelpers.callMethod(tab, "getType");
            int id = typeId instanceof Integer ? (Integer) typeId : -1;
            return Config.key(id, type == null ? "" : type.toString());
        } catch (Throwable t) {
            return "?|";
        }
    }

    private static Object newTabItem(String name, String type, int typeId, String url) {
        try {
            Class<?> cls = Class.forName("com.vivo.globalsearch.business_common.bean.config.TabItem",
                    false, sCl);
            // 关键：type 必须用官方的 "webpage"。
            // SearchResultView.getAllTabs() 里 switch(getType()) 的 "webpage" 分支会
            // inflate 一个独立的 WebPageSearchResultView，并把 TabItem.url 作为
            // URL 模板（String.format(url, 关键词)）—— 这正是“一个 tab 一个网页卡片”。
            return XposedHelpers.newInstance(cls,
                    name,          // name
                    name,          // nameEn（getTabName(false) 优先取这个，改名要一起写）
                    type,          // type
                    typeId,        // typeId
                    "",            // displayTemplate
                    url == null ? "" : url, // url = 搜索 URL 模板
                    0,             // tabTriggerType
                    "");           // monitorFileUrl
        } catch (Throwable t) {
            log("newTabItem: " + t);
            return null;
        }
    }

    // =====================================================================
    // 5. 屏蔽综合页短视频流卡片
    // =====================================================================

    private static void hookShortVideo(ClassLoader cl) {
        final Class<?> cls = resultAdapter(cl);
        XposedHelpers.findAndHookMethod(cls, "i", int.class, ArrayList.class, String.class,
                int.class, String.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Config cfg = HookPrefs.get(app());
                            Object self = param.thisObject;
                            Object tabTypeObj = XposedHelpers.getObjectField(self, "I");
                            String tabType = tabTypeObj == null ? "" : tabTypeObj.toString();
                            int type = (int) (Integer) param.args[0];

                            // 1) 用户在 tab 详情页关掉的卡片
                            if (cfg.isCardOffByType(tabType, type)) {
                                Object list = param.args[1];
                                if (list instanceof List) ((List<?>) list).clear();
                                return;
                            }

                            // 2) 综合页里那个“以下内容由抖音搜索提供”的网页区块（type 81 → adapter k6）
                            if (!cfg.blockShortVideo) return;
                            if (!"comprehensive".equals(tabType)) return;
                            if (type != TYPE_COMPREHENSIVE_WEB) return;
                            if (!shouldBlockComprehensiveWeb()) return;
                            Object list = param.args[1];
                            if (list instanceof List) {
                                int n = ((List<?>) list).size();
                                ((List<?>) list).clear();
                                if (n > 0) log("blocked comprehensive web block, dropped " + n);
                            }
                        } catch (Throwable t) {
                            log("shortVideo: " + t);
                        }
                    }
                });

        // 顺带记录“这个 tab 里有哪些卡片、卡片叫什么”，供设置页的 tab 详情展示
        XposedHelpers.findAndHookMethod(cls, "i", int.class, ArrayList.class, String.class,
                int.class, String.class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object self = param.thisObject;
                            Object tabTypeObj = XposedHelpers.getObjectField(self, "I");
                            String tabType = tabTypeObj == null ? "" : tabTypeObj.toString();
                            if (tabType.isEmpty()) return;
                            int type = (int) (Integer) param.args[0];
                            if (type <= 0) return;

                            synchronized (TAB_CARDS) {
                                java.util.LinkedHashSet<Integer> set = TAB_CARDS.get(tabType);
                                if (set == null) {
                                    set = new java.util.LinkedHashSet<>();
                                    TAB_CARDS.put(tabType, set);
                                }
                                if (!set.add(type)) return;   // 已记录过
                            }
                            Object list = param.args[1];
                            if (list instanceof List && !((List<?>) list).isEmpty()) {
                                String t = titleOf(((List<?>) list).get(0));
                                if (t != null && !t.isEmpty()) {
                                    synchronized (TYPE_TITLES) {
                                        TYPE_TITLES.put(type, t);
                                    }
                                }
                            }
                            reportCards(self);
                        } catch (Throwable ignored) {
                        }
                    }
                });
    }

    /**
     * 采集“综合”页每个卡片的名字。
     * <p>
     * 之前是拿数据对象的 title 字段，很多卡片（“大家还在搜”“微博热搜”这类）根本没有 title，
     * 于是设置页只剩下一串 typeId，完全看不懂。现在直接看渲染出来的这一行 View：
     * 取第一个像标题的 TextView 文字（卡片头），这就是用户在界面上看到的那个名字。
     */
    private static void hookCardNames(ClassLoader cl) {
        try {
            Class<?> cls = resultAdapter(cl);
            XposedHelpers.findAndHookMethod(cls, "getView", int.class, View.class,
                    android.view.ViewGroup.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object self = param.thisObject;
                                int pos = (Integer) param.args[0];
                                int type;
                                try {
                                    Object t = XposedHelpers.callMethod(self, "a",
                                            new Class<?>[]{int.class}, pos);
                                    type = t instanceof Integer ? (Integer) t : -1;
                                } catch (Throwable e) {
                                    return;
                                }
                                if (type <= 0) return;
                                // getView 在滚动时调用极频繁：每种卡片最多遍历 3 次视图树就够了
                                synchronized (CARD_TRIES) {
                                    Integer t = CARD_TRIES.get(type);
                                    int tries = t == null ? 0 : t;
                                    if (tries >= 3) return;
                                    CARD_TRIES.put(type, tries + 1);
                                }
                                Object r = param.getResult();
                                if (!(r instanceof View)) return;
                                String name = firstTitleText((View) r, 0);
                                if (name == null || name.isEmpty()) return;
                                boolean changed;
                                synchronized (TYPE_TITLES) {
                                    String old = TYPE_TITLES.get(type);
                                    changed = !name.equals(old);
                                    if (changed) TYPE_TITLES.put(type, name);
                                }
                                if (changed) reportCards(self);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookCardNames: " + t);
        }
    }

    private static final java.util.HashMap<Integer, Integer> CARD_TRIES = new java.util.HashMap<>();

    private static boolean isPlaceholder(String t) {
        switch (t) {
            case "加载中":
            case "加载中...":
            case "正在加载":
            case "查看更多":
            case "展开":
            case "收起":
            case "换一换":
            case "点击查看":
            case "查看全部":
            case "更多":
            case "全部":
            case "搜索":
                return true;
            default:
                return false;
        }
    }

    /** 在视图树里找第一个像“卡片标题”的文字（短的、非纯数字的 TextView）。 */
    private static String firstTitleText(View v, int depth) {
        if (v == null || depth > 8) return null;
        if (v instanceof android.widget.TextView) {
            CharSequence cs = ((android.widget.TextView) v).getText();
            if (cs != null) {
                String t = cs.toString().trim();
                if (t.length() >= 2 && t.length() <= 16 && !t.matches("[0-9.,:\\s]+")
                        && !isPlaceholder(t)) return t;
            }
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount() && i < 12; i++) {
                String t = firstTitleText(g.getChildAt(i), depth + 1);
                if (t != null) return t;
            }
        }
        return null;
    }

    /** 取搜索结果条目的标题，作为该卡片在设置页里的名字。 */
    private static String titleOf(Object item) {
        if (item == null) return null;
        for (String m : new String[]{"getTitle", "getSubTitle", "getShowTitle", "getTitleText"}) {
            try {
                Object v = XposedHelpers.callMethod(item, m);
                if (v instanceof CharSequence && ((CharSequence) v).length() > 0
                        && ((CharSequence) v).length() <= 24) {
                    return v.toString();
                }
            } catch (Throwable ignored) {
            }
        }
        for (String f : new String[]{"title", "b", "c", "d"}) {
            try {
                Object v = XposedHelpers.getObjectField(item, f);
                if (v instanceof CharSequence && ((CharSequence) v).length() > 0
                        && ((CharSequence) v).length() <= 24) {
                    return v.toString();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void reportCards(Object qtc) {
        try {
            Object ctxObj = XposedHelpers.getObjectField(qtc, "v");
            if (!(ctxObj instanceof Context)) return;
            JSONObject all = new JSONObject();
            synchronized (TAB_CARDS) {
                for (java.util.Map.Entry<String, java.util.LinkedHashSet<Integer>> e
                        : TAB_CARDS.entrySet()) {
                    JSONArray arr = new JSONArray();
                    for (Integer t : e.getValue()) {
                        JSONObject o = new JSONObject();
                        o.put("t", t);
                        String n;
                        synchronized (TYPE_TITLES) {
                            n = TYPE_TITLES.get(t);
                        }
                        o.put("n", n == null ? "" : n);
                        arr.put(o);
                    }
                    all.put(e.getKey(), arr);
                }
            }
            String s = all.toString();
            if (s.equals(lastCardsJson)) return;
            lastCardsJson = s;
            Intent i = new Intent(TabReportReceiver.ACTION);
            i.setPackage(BuildConfig.APPLICATION_ID);
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            i.putExtra(TabReportReceiver.EXTRA_CARDS, s);
            ((Context) ctxObj).sendBroadcast(i);
        } catch (Throwable t) {
            log("reportCards: " + t);
        }
    }

    /** 当前搜索来源引擎（0x385 百度 / 0x389 头条 / 0x38a 抖音）。取不到返回 -1。 */
    private static int currentEngine() {
        // 8.90.69.4：st.i 变成了单例（o()）；8.90.71.4：又改名叫 tt.j
        for (String name : new String[]{"st.i", "tt.j"}) {
            try {
                Class<?> sti = XposedHelpers.findClass(name, sCl);
                Object inst = XposedHelpers.callStaticMethod(sti, "o");
                if (inst != null) {
                    Object v = XposedHelpers.callMethod(inst, "A");
                    if (v instanceof Integer) return (Integer) v;
                }
            } catch (Throwable ignored) {
            }
        }
        // 8.90.67.0：jm.c.a(kp.h) 按接口查服务
        try {
            Class<?> jmc = sJmc != null ? sJmc : (sJmc = XposedHelpers.findClass("jm.c", sCl));
            Class<?> iface = sStiIface != null
                    ? sStiIface : (sStiIface = XposedHelpers.findClass("kp.h", sCl));
            Object sti = XposedHelpers.callStaticMethod(jmc, "a", iface);
            if (sti != null) {
                Object v = XposedHelpers.callMethod(sti, "A");
                if (v instanceof Integer) return (Integer) v;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /**
     * 综合页的网页内容区块要不要屏蔽。
     * <p>
     * 8.90.67.0：{@code jm.c.a(Class)} 是“按接口 Class 查服务”的映射表，必须传 {@code kp.h}
     * （st.i 实现的是这个接口）。
     * 8.90.69.4：这两个类没了，{@code st.i} 自己成了单例，用 {@code st.i.o().A()} 取。
     */
    private static boolean shouldBlockComprehensiveWeb() {
        try {
            int eng = currentEngine();
            // 识别不出引擎时也按“要屏蔽”处理：这个开关是用户主动打开的
            return eng < 0 || eng == ENGINE_DOUYIN;
        } catch (Throwable t) {
            return true;
        }
    }

    private static Class<?> sJmc;
    private static Class<?> sStiIface;
    private static Class<?> sStiImpl;

    /** 正在执行 SearchResultView.I()/K()：只有在这期间才需要拦 fr.a.d("webpage") */
    private static volatile boolean inStartSearch;

    /**
     * 兜底网：即使数据没被清掉（比如热更新后换了卡片类型），
     * 也让综合页里那个网页区块的高度为 0，彻底不显示。
     * k6/j6.getCount() 返回 0 时，qt.c.getCount() 会把整个 floor 跳过。
     */
    private static void hookComprehensiveWebNet(ClassLoader cl) {
        try {
            Class<?> cls = findClassWith(cl, new String[]{
                    "com.vivo.globalsearch.result_page.adapter.j6",
                    "com.vivo.globalsearch.result_page.adapter.k6"}, "getCount");
            XposedHelpers.findAndHookMethod(cls, "getCount", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object r = param.getResult();
                        if (!(r instanceof Integer) || (Integer) r <= 0) return;
                        Config cfg = HookPrefs.get(app());
                        if (!cfg.blockShortVideo) return;
                        Object group = XposedHelpers.getObjectField(param.thisObject, "G");
                        if (group == null) return;
                        Object tabType = XposedHelpers.getObjectField(group, "I");
                        if (!"comprehensive".equals(String.valueOf(tabType))) return;
                        if (!shouldBlockComprehensiveWeb()) return;
                        param.setResult(0);
                        log("k6.getCount -> 0 (comprehensive web block)");
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            log("hookComprehensiveWebNet: " + t);
        }
    }

    // =====================================================================
    // 6. 外链走系统默认浏览器
    // =====================================================================

    private static void hookExternalLinks() {
        XC_MethodHook strip = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (param.args.length < 1 || !(param.args[0] instanceof Intent)) return;
                    Config cfg = HookPrefs.get(app());
                    if (!cfg.externalLinks) return;
                    Intent i = (Intent) param.args[0];
                    if (!Intent.ACTION_VIEW.equals(i.getAction())) return;
                    Uri d = i.getData();
                    if (d == null) return;
                    String sc = d.getScheme();
                    if (sc == null) return;
                    sc = sc.toLowerCase();
                    if (!sc.equals("http") && !sc.equals("https")) return;
                    if (!"com.vivo.browser".equals(i.getPackage())) return;

                    i.setPackage(null);
                    i.addCategory(Intent.CATEGORY_BROWSABLE);
                    if (!(param.thisObject instanceof Activity)) {
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    }
                } catch (Throwable t) {
                    log("externalLinks: " + t);
                }
            }
        };

        try {
            XposedBridge.hookAllMethods(Activity.class, "startActivity", strip);
        } catch (Throwable t) {
            log("hook Activity.startActivity: " + t);
        }
        try {
            XposedBridge.hookAllMethods(ContextWrapper.class, "startActivity", strip);
        } catch (Throwable t) {
            log("hook ContextWrapper.startActivity: " + t);
        }
    }

    // =====================================================================
    // 7. 网页搜索卡片不强制内置搜索引擎
    // =====================================================================

    /**
     * 网页类 tab 的地址到底怎么来的？反编译 8.90.67.0 的 WebPageWebView.a(String, ChannelScene)：
     * <pre>
     *   if (F == 0x38c) return String.format(E, Uri.encode(keyword));   // E = TabItem.url 模板
     *   else           return l.b(context, keyword, F, scene);          // F = 引擎，E 被完全忽略
     * </pre>
     * 也就是说：只要 tab 的 typeId 不是 10（deepseek），用户填的“搜索源链接”（E）根本不会被用上，
     * 改半天还是百度。所以这里直接接管：E 是 http 模板就自己 format，E 为空才回落到引擎拼接。
     * <p>
     * 顺带修掉切到自定义 tab 必闪退的问题：自定义 tab 的 typeId 不在 1/2/7/9/10 里，
     * WebPageWebView 构造器不会给 F 赋值（F=0），于是走 l.b(..., 0, ...)，
     * 而 l.b 的 default 分支用 {@code "…from=%1$s…word=%2$s…"} 只传了 1 个参数 →
     * MissingFormatArgumentException，直接崩。
     */
    private static void hookWebPageUrl(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(
                    "com.vivo.globalsearch.business_common.view.result.WebPageWebView", cl);
            Class<?> scene = XposedHelpers.findClass(
                    "com.vivo.globalsearch.business_common.channel.WebChannelHelper$ChannelScene", cl);
            XposedHelpers.findAndHookMethod(cls, "a", String.class, scene, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object self = param.thisObject;
                        String kw = param.args[0] instanceof String ? (String) param.args[0] : "";
                        Object e = XposedHelpers.getObjectField(self, "E");
                        String tpl = e instanceof String ? (String) e : "";
                        Config cfg = HookPrefs.get(app());

                        // 1) “综合”页那个网页内容卡片：按用户选的引擎重写（开关打开时）
                        if (cfg != null && cfg.webEngine && inComprehensiveCard(self)) {
                            String out = Sources.engineUrl(cfg.engineId, kw, cfg.engineCustom);
                            param.setResult(out);
                            log("a() owner=1 engine -> " + shortUrl(out));
                            return;
                        }

                        // 2) 有模板就用模板（自定义 tab / 网页 tab 改过链接 / deepseek）
                        //    注意：这里不能只认 "http" 开头。用户填链接时经常只写
                        //    "192.168.123.1" 或 "example.com"，少了协议头。
                        //    以前这种就被当成“没有模板”直接放行，原方法把 "192.168.123.1"
                        //    原样交给 loadUrl，WebView 会按相对路径/搜索词处理 —— 于是
                        //    “我填的链接根本不生效”。
                        String usable = normalizeUrl(tpl);
                        if (usable != null) {
                            String out = fillTemplate(usable, kw);
                            param.setResult(out);
                            log("a() owner=" + ownerTypeId(self) + " tpl -> " + shortUrl(out));
                        } else {
                            // 兜底：模板是空的（tab 用“自定义网址”建的、链接没存上、
                            // 或者早期版本写坏过），原方法会 String.format("", kw) 得到空串，
                            // loadUrl("") 什么都不加载 —— 卡片就是纯黑屏。
                            // 这里按 typeId 找回这个 tab 的源模板顶上。
                            int tid = ownerTypeId(self);
                            Config.CustomTab ct = (cfg != null && tid >= CUSTOM_TYPE_BASE)
                                    ? cfg.customOf(tid) : null;
                            String t2 = null;
                            if (ct != null) {
                                t2 = cfg.tabUrls.get(Config.key(tid, "webpage"));
                                if (t2 == null || t2.isEmpty()) t2 = ct.templateUrl();
                            }
                            String usable2 = normalizeUrl(t2);
                            if (usable2 != null) {
                                String out = fillTemplate(usable2, kw);
                                param.setResult(out);
                                log("a() owner=" + tid + " empty tpl -> fallback " + shortUrl(out));
                            } else {
                                log("a() owner=" + tid + " no tpl (tpl=" + shortUrl(tpl) + ")");
                            }
                        }
                    } catch (Throwable t) {
                        log("webPageUrl: " + t);
                    }
                }
            });
            // 我们自己的 tab（typeId = 9000+uid）不在官方的 1/2/7/9/10 里，
            // 构造时 F 保持默认 -1；这里把它改成 0x38c，让整个 WebView 都按
            // “用 TabItem.url 模板拼地址”的模式走，既不会崩，也一定用用户填的源。
            try {
                // c(Context, SearchViewCallback, WebChangedListener, Integer typeId, String, String)
                // 这两个回调接口在 8.90.69.4 里换了包名（bq.g/kq.a → cq.g/lq.a），
                // 直接从 c() 的形参类型上取，免得再猜。
                Class<?> cbCls = null, listenerCls = null;
                for (java.lang.reflect.Method m : cls.getDeclaredMethods()) {
                    if (!"c".equals(m.getName()) || m.getParameterCount() != 6) continue;
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt[0] == Context.class) {
                        cbCls = pt[1];
                        listenerCls = pt[2];
                        break;
                    }
                }
                if (cbCls == null) cbCls = findAny(cl, "cq.g", "bq.g");
                if (listenerCls == null) listenerCls = findAny(cl, "lq.a", "kq.a");
                XposedHelpers.findAndHookMethod(cls, "c", Context.class,
                        cbCls, listenerCls,
                        Integer.class, String.class, String.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    Object tid = param.args[3];
                                    if (tid instanceof Integer && (Integer) tid >= CUSTOM_TYPE_BASE) {
                                        XposedHelpers.setIntField(param.thisObject, "F", 0x38c);
                                    }
                                } catch (Throwable t) {
                                    log("webViewC: " + t);
                                }
                            }
                        });
            } catch (Throwable t) {
                log("webViewC hook: " + t);
            }

            // 日志：最终交给 WebView 的搜索地址
            try {
                XposedHelpers.findAndHookMethod(cls, "setSearchUrl", String.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    log("setSearchUrl owner=" + ownerTypeId(param.thisObject)
                                            + " " + shortUrl(String.valueOf(param.args[0])));
                                } catch (Throwable ignored) {
                                }
                            }
                        });
            } catch (Throwable t) {
                log("hookSetSearchUrl: " + t);
            }

            // ===== f(int)：真正 loadUrl 的那一步 =====
            // 之前只记到 setSearchUrl，看不出“到底有没有把请求发出去”。
            // 维基/推特那种“只有 a() 和 setSearchUrl，之后什么都没有”的情况，
            // 分不清是“没发请求”还是“发了没回来”。这里补上 loadUrl 这一行，
            // 顺便起一个 12 秒的看门狗：一直没回调就说明连接挂着，直接给提示页。
            try {
                XposedHelpers.findAndHookMethod(cls, "f", int.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            final Object self = param.thisObject;
                            Object b = XposedHelpers.getObjectField(self, "B");
                            final String url = b instanceof String ? (String) b : "";
                            final int owner = ownerTypeId(self);
                            log("loadUrl owner=" + owner + " " + shortUrl(url));
                            if (url.isEmpty()) {
                                log("loadUrl SKIPPED: empty url (owner=" + owner + ")");
                                return;
                            }
                            final long token = SystemClock.elapsedRealtime();
                            PENDING_LOAD.put(self, token);
                            watchTimeout(self, owner, url, token);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable t) {
                log("hookLoadUrl: " + t);
            }

            // ===== “打开外部”的唯一出口：WebPageWebView.b(url) → i0.F(...) =====
            // shouldOverrideUrlLoading 只是其中一条路。页面里的 JS window.open、
            // 自定义 scheme、以及 app 其它地方都可能直接调 b()。在这里再兜一道：
            //   · 自定义 tab：http(s) 就地 loadUrl 留在卡片，别的协议直接丢掉
            //   · 官方网页 tab：keepInCard 打开时，非 http 协议丢掉（不拉起 App）
            try {
                XposedHelpers.findAndHookMethod(cls, "b", String.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            String url = param.args[0] instanceof String ? (String) param.args[0] : "";
                            if (url.isEmpty()) return;
                            Object self = param.thisObject;
                            int tid = ownerTypeId(self);
                            Config cfg = HookPrefs.get(app());
                            if (cfg == null) return;
                            boolean http = url.startsWith("http://") || url.startsWith("https://");

                            if (tid >= CUSTOM_TYPE_BASE && cfg.keepInCard) {
                                if (http) {
                                    XposedHelpers.callMethod(self, "loadUrl", url);
                                    log("b() keep in card -> " + shortUrl(url));
                                } else {
                                    log("b() drop scheme -> " + shortUrl(url));
                                }
                                param.setResult(null);
                                return;
                            }
                            if (cfg.keepInCard && !http) {
                                param.setResult(null);
                                log("b() drop scheme (official tab) -> " + shortUrl(url));
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
            } catch (Throwable t) {
                log("hookWebViewB: " + t);
            }
        } catch (Throwable t) {
            log("hookWebPageUrl: " + t);
        }
    }

    /**
     * 让网页卡片里的链接留在卡片里，而不是被踢到浏览器。
     * <p>
     * gq.e.shouldOverrideUrlLoading 的逻辑是：F 不是 0x385/0x389/0x38a 就一律
     * {@code webView.b(url)} → i0.F(...) 打开外部浏览器。于是出现两种不一致：
     * <ul>
     *   <li>谷歌那些自定义 tab：F 恰好命中白名单，链接在卡片里加载 → 用户看到的是“不跳转”；</li>
     *   <li>百度 tab（官方网页 tab，typeId=2）：点任意一条搜索结果都被判定成外链，
     *       整个卡片被 vivo 浏览器顶掉。</li>
     * </ul>
     * 这里统一成“留在卡片里”：返回 false = 不拦截，WebView 自己加载。
     * 官方 tab 的放行受「网页卡片内点击结果留在卡片里」开关控制，关掉即恢复官方行为。
     */
    private static void hookWebViewClient(ClassLoader cl) {
        try {
            Class<?> cls = webViewClient(cl);
            Class<?> wv = XposedHelpers.findClass("com.vivo.v5.webkit.WebView", cl);
            XposedHelpers.findAndHookMethod(cls, "shouldOverrideUrlLoading", wv, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object u = param.args[1];
                                if (!(u instanceof String)) return;
                                String url = (String) u;
                                if (url.isEmpty()) return;

                                Object webView = XposedHelpers.getObjectField(param.thisObject, "a");
                                int owner = ownerTypeId(webView);
                                boolean custom = owner >= CUSTOM_TYPE_BASE;
                                Config cfg = HookPrefs.get(app());
                                boolean keep;
                                if (custom) {
                                    keep = true;                       // 我们自己加的 tab：永远留在卡片
                                } else if (owner == TYPE_WEBPAGE_TAB) {
                                    keep = cfg != null && cfg.keepInCard;
                                } else {
                                    keep = false;                      // 抖音 / 哔哩哔哩 / 综合页卡片：不动
                                }
                                if (!keep) return;

                                boolean http = url.startsWith("http://") || url.startsWith("https://");
                                if (!http) {
                                    // androidamap:// / alipays:// / weixin:// / intent:// …
                                    // 这些是页面用来“拉起 App”的协议。以前这里直接 return，
                                    // 原方法就把它当外链交给 webView.b(url) → i0.F → 系统
                                    // → 高德/支付宝被拉起来，整张卡片被顶掉。
                                    // 自定义 tab 里一律拦掉（返回 true = 已处理，页面不动）。
                                    if (custom) {
                                        param.setResult(Boolean.TRUE);
                                        log("drop scheme in card: " + shortUrl(url));
                                    }
                                    return;
                                }
                                param.setResult(Boolean.FALSE);
                                logv("keep in tab: " + url);
                            } catch (Throwable t) {
                                log("webViewClient: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookWebViewClient: " + t);
        }

        // ===== 重定向过的页面“加载完成也不通知 UI” =====
        // gq.e.onPageFinished 里决定“要不要通知 UI”的条件（反编译原样）：
        //     boolean prefix = url.startsWith(webView.getSearchUrl());
        //     if (prefix && !webView.q1) → listener.w()          // 通知 UI
        //     else if (webView.C == 10) → listener.w()           // C 是 typeId，vivo 自己的“自定义网址”类型
        //     else → 只上报埋点，不通知
        // 我们的 tab 是 typeId 9000+（网页 tab 是 2），永远不等于 10，所以只剩第一条路。
        //   · 谷歌 / GitHub：落地 URL 只是多了 query（&ei=… / &type=repositories），
        //     startsWith 成立、且 onPageStarted 里“落地 == 搜索”不成立所以 q1=false → 正常通知；
        //   · 维基：zh.m.wikipedia.org/… → zh.wikipedia.org/…（m 被去掉）
        //   · 推特：x.com/search?q=x → x.com/i/jf/onboarding/web?…
        //   · 局域网：http://ip → http://ip/cgi-bin/luci/（多了路径）
        //   这三种 startsWith 全都不成立 → w() 永不调用 → 骨架层 E 不淡出、WebView 容器 B 不淡入，
        //   卡片就停在“一块纯背景色、没有网页”的状态（正是你看到的现象）。
        // 处理：执行原方法前把 searchUrl 临时换成落地 URL、q1 置 false，让条件成立、
        // 完整走一遍原流程（含 listener.w() 和埋点），执行完再把 searchUrl 换回来。
        try {
            final Class<?> ge = webViewClient(cl);
            final Class<?> wvCls = XposedHelpers.findClass("com.vivo.v5.webkit.WebView", cl);
            XposedHelpers.findAndHookMethod(ge, "onPageFinished", wvCls, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object wv = XposedHelpers.getObjectField(param.thisObject, "a");
                                int owner = ownerTypeId(wv);
                                // 只管“网页卡片”类 tab（自定义 9000+ 和官方网页 tab 2）；
                                // 综合页卡片(1) / 抖音(7) / 哔哩哔哩(9) 有自己的流程，不碰。
                                if (owner < CUSTOM_TYPE_BASE && owner != TYPE_WEBPAGE_TAB) return;
                                Object u = param.args[1];
                                if (!(u instanceof String)) return;
                                String url = (String) u;
                                param.setObjectExtra("vsk_ours", Boolean.TRUE);
                                Object b = XposedHelpers.getObjectField(wv, "B");
                                String searchUrl = b instanceof String ? (String) b : null;
                                if (searchUrl == null || searchUrl.isEmpty()) return;
                                // 原方法通知 UI 的条件是：url.startsWith(searchUrl) && !q1
                                // （q1 在 onPageStarted 里“落地 URL 与搜索 URL 完全相等”时才置 true）
                                // 重定向过的页面两者都不成立，于是 w() 永远不被调用 →
                                // 骨架层 E 不淡出、WebView 容器 B 不淡入，卡片停在纯背景色。
                                boolean prefix = url.startsWith(searchUrl);
                                boolean q1 = XposedHelpers.getBooleanField(wv, "q1");
                                if (prefix && !q1) return;               // 原逻辑本来就能处理
                                XposedHelpers.setObjectField(wv, "B", url);   // 让 startsWith 成立
                                XposedHelpers.setBooleanField(wv, "q1", false); // 让 !q1 成立
                                param.setObjectExtra("vsk_origB", searchUrl);
                                log("onPageFinished notify UI (prefix=" + prefix
                                        + " q1=" + q1 + ") " + shortUrl(url));
                            } catch (Throwable ignored) {
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!Boolean.TRUE.equals(param.getObjectExtra("vsk_ours"))) return;
                                Object wv = XposedHelpers.getObjectField(param.thisObject, "a");
                                Object orig = param.getObjectExtra("vsk_origB");
                                if (orig instanceof String) {
                                    XposedHelpers.setObjectField(wv, "B", orig);
                                }
                                // 立刻把卡片点亮（官方 w() 在这些 tab 上根本没被调用，
                                // 见 ensureCardShown 的注释）
                                Object listener = XposedHelpers.callMethod(wv, "getWebChangedListener");
                                ensureCardShown(listener);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookPageFinishedRedirect: " + t);
        }

        // ===== onPageStarted：URL 对不上就整段跳过，连 super 都不调 =====
        // gq.e.onPageStarted 全文（反编译）：
        //     if (TextUtils.equals(webView.getSearchUrl(), url)) {
        //         webView.setResponseState("0");
        //         super.onPageStarted(webView, url, favicon);   // ← vivo 自己的 WebViewClient
        //         webView.q1 = true;
        //     }
        //     return;                                          // ← 不相等就什么都不做
        // 重定向过的页面（维基去 m.、X 跳 onboarding、局域网加路径）永远不相等，
        // 于是 **super.onPageStarted 从来没被调用过** —— vivo 的 WebViewClient 收不到
        // “开始加载”，渲染层不启动；可 onPageFinished 照样会来，所以日志看着一切正常，
        // 屏幕上却是一片卡片底色。谷歌/GitHub 因为前缀相同，equals 成立，所以没问题。
        // 处理：执行前把 searchUrl 临时换成落地 URL，让 equals 成立、走完整流程，执行后换回。
        try {
            final Class<?> ge = webViewClient(cl);
            final Class<?> wvCls = XposedHelpers.findClass("com.vivo.v5.webkit.WebView", cl);
            XposedHelpers.findAndHookMethod(ge, "onPageStarted", wvCls, String.class,
                    android.graphics.Bitmap.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object wv = XposedHelpers.getObjectField(param.thisObject, "a");
                                int owner = ownerTypeId(wv);
                                if (owner < CUSTOM_TYPE_BASE && owner != TYPE_WEBPAGE_TAB) return;
                                Object u = param.args[1];
                                if (!(u instanceof String)) return;
                                String url = (String) u;
                                Object b = XposedHelpers.getObjectField(wv, "B");
                                String searchUrl = b instanceof String ? (String) b : null;
                                if (searchUrl == null || searchUrl.isEmpty()) return;
                                if (url.equals(searchUrl)) return;    // 原逻辑本来就完整
                                XposedHelpers.setObjectField(wv, "B", url);
                                param.setObjectExtra("vsk_origB2", searchUrl);
                                log("onPageStarted redirected -> run full path: " + shortUrl(url));
                            } catch (Throwable ignored) {
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object orig = param.getObjectExtra("vsk_origB2");
                                if (!(orig instanceof String)) return;
                                Object wv = XposedHelpers.getObjectField(param.thisObject, "a");
                                XposedHelpers.setObjectField(wv, "B", orig);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookPageStartedRedirect: " + t);
        }

        // ===== 页面一开始有内容就点亮（比等 onPageFinished 更快） =====
        // onPageCommitVisible 表示“首帧已经可以画了”，比 onPageFinished 早得多。
        // 在这里把卡片点亮，用户能更早看到内容，而不是盯着占位层等整页加载完。
        try {
            final Class<?> ge = webViewClient(cl);
            final Class<?> wvCls = XposedHelpers.findClass("com.vivo.v5.webkit.WebView", cl);
            XposedHelpers.findAndHookMethod(ge, "onPageCommitVisible", wvCls, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object wv = XposedHelpers.getObjectField(param.thisObject, "a");
                                int owner = ownerTypeId(wv);
                                if (owner < CUSTOM_TYPE_BASE && owner != TYPE_WEBPAGE_TAB) return;
                                Object listener = XposedHelpers.callMethod(wv, "getWebChangedListener");
                                ensureCardShown(listener);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookPageCommitVisibleShow: " + t);
        }

        // ===== 彻底关掉“把页面替换成错误页”的所有路径 =====
        // 一共有三处会动手：
        //   ① gq.e.onReceivedError      → setResponseState("1") + 回调 + loadUrl("about:blank")
        //   ② gq.e.onReceivedSslError   → setResponseState("1") + 回调
        //   ③ WebPageSearchResultView.k0() → 网络判定不可用时 loadUrl("about:blank")
        // 开关打开时全部跳过：页面保留，不再出现“网络异常，无法展示在线结果”。
        try {
            XposedHelpers.findAndHookMethod(webViewClient(cl),
                    "onReceivedError", XposedHelpers.findClass("com.vivo.v5.webkit.WebView", cl),
                    int.class, String.class, String.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                // 错误日志**无条件记录**：它只在真出错时触发，频率很低，
                                // 而且这是唯一能看出“为什么加载不出来”的地方（v1.4.8 把它
                                // 也归进详细日志了，结果排查时什么都没有，是个失误）。
                                Object webView = XposedHelpers.getObjectField(param.thisObject, "a");
                                clearPending(webView);
                                int code = param.args[1] instanceof Integer ? (Integer) param.args[1] : 0;
                                String desc = String.valueOf(param.args[2]);
                                String failing = String.valueOf(param.args[3]);
                                log("webView error code=" + code
                                        + " desc=" + desc
                                        + " url=" + shortUrl(failing)
                                        + " owner=" + ownerTypeId(webView));
                                Config cfg = HookPrefs.get(app());
                                if (cfg == null || !cfg.keepPageOnError) return;
                                param.setResult(null);       // ① 跳过：不清空、不弹错误页
                                logv("skip onReceivedError (keep page)");
                                // 官方错误页被我们跳过了，页面就只剩一块黑底 —— 这里补一个
                                // 自己画的提示页，把错误码和常见原因直接写在卡片里，
                                // 不用再去翻日志。
                                if (cfg.errorHint) showFailPage(webView, code, desc, failing);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookWebError: " + t);
        }

        // ③ k0()：**只记录，绝不拦截**。
        //    这个方法在“网络可用”时会 handler.sendEmptyMessage(...) 触发正常加载，
        //    整体跳过会连带把正常网页搜索也搞死（v1.4.5 就是栽在这里）。
        //    它只有在“判定网络不可用”时才会 loadUrl("about:blank")，那属于真失败场景，
        //    保留官方行为即可。
        try {
            Class<?> wp = XposedHelpers.findClass(
                    "com.vivo.globalsearch.result_page.view.WebPageSearchResultView", cl);
            XC_MethodHook k0cb = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!verbose()) return;
                    try {
                        Object wv = XposedHelpers.getObjectField(param.thisObject, "D");
                        log("k0() called, owner=" + ownerTypeId(wv));
                    } catch (Throwable ignored) {
                    }
                }
            };
            // 67.0/69.4 是无参 k0()；71.4 变成 k0(Integer)（错误页展示）
            try {
                XposedHelpers.findAndHookMethod(wp, "k0", k0cb);
            } catch (Throwable ignored) {
                try {
                    XposedHelpers.findAndHookMethod(wp, "k0", Integer.class, k0cb);
                } catch (Throwable ignored2) {
                }
            }
        } catch (Throwable t) {
            log("hookWebPageK0: " + t);
        }

        // ② 兜底：任何地方想把状态写成 "1"（失败），都不让它生效，
        //    这样基于 getResponseState() 的错误视图（含综合页卡片 k6）也不会被点亮。
        try {
            Class<?> wv = XposedHelpers.findClass(
                    "com.vivo.globalsearch.business_common.view.result.WebPageWebView", cl);
            XposedHelpers.findAndHookMethod(wv, "setResponseState", String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!"1".equals(String.valueOf(param.args[0]))) return;
                                Config cfg = HookPrefs.get(app());
                                if (cfg == null || !cfg.keepPageOnError) return;
                                param.setResult(null);   // 跳过这次赋值，状态保持原样
                                logv("skip setResponseState(1)");
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookResponseState: " + t);
        }

        // ===== SSL 证书错误：忽略并继续加载 =====
        // 日志证明：谷歌 tab 走的是 onReceivedSslError（只有 setResponseState("1")，没有 webView error）。
        // 它除了写“失败”状态，还会回调 listener.v() 弹出错误页；随后页面被判定失败而替换。
        // 这里直接 handler.proceed() 忽略证书问题，让页面继续渲染。
        try {
            Class<?> ge = webViewClient(cl);
            Class<?> wvCls = XposedHelpers.findClass("com.vivo.v5.webkit.WebView", cl);
            Class<?> handlerCls = XposedHelpers.findClass("com.vivo.v5.webkit.SslErrorHandler", cl);
            Class<?> errCls = XposedHelpers.findClass("android.net.http.SslError", cl);
            XposedHelpers.findAndHookMethod(ge, "onReceivedSslError", wvCls, handlerCls, errCls,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                // 证书错误只在真出错时来，无条件记（这是判断“是不是代理证书”的唯一依据）
                                Object wv = XposedHelpers.getObjectField(param.thisObject, "a");
                                int owner = ownerTypeId(wv);
                                String err = String.valueOf(param.args[2]);
                                if (err.length() > 80) err = err.substring(0, 80) + "…";
                                log("sslError owner=" + owner + " " + err);
                                Config cfg = HookPrefs.get(app());
                                if (cfg == null || !cfg.keepPageOnError) return;
                                XposedHelpers.callMethod(param.args[1], "proceed");
                                param.setResult(null);      // 跳过原方法（不再写失败状态、不弹错误页）
                                logv("sslError -> proceed (ignore cert)");
                            } catch (Throwable t) {
                                log("sslError: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookSslError: " + t);
        }

        // ===== 网页卡片全链路日志（只记录，不改行为）=====
        try {
            Class<?> ge = webViewClient(cl);
            Class<?> wvCls = XposedHelpers.findClass("com.vivo.v5.webkit.WebView", cl);
            hookPageEvent(ge, wvCls, "onPageStarted", true);
            hookPageEvent(ge, wvCls, "onPageFinished", false);
            hookPageEvent(ge, wvCls, "onPageCommitVisible", false);
        } catch (Throwable t) {
            log("hookPageEvents: " + t);
        }

        try {
            Class<?> ge = webViewClient(cl);
            Class<?> wvCls = XposedHelpers.findClass("com.vivo.v5.webkit.WebView", cl);
            Class<?> req = XposedHelpers.findClass("com.vivo.v5.webkit.WebResourceRequest", cl);
            Class<?> resp = XposedHelpers.findClass("com.vivo.v5.webkit.WebResourceResponse", cl);
            XposedHelpers.findAndHookMethod(ge, "onReceivedHttpError", wvCls, req, resp,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object r = param.args[1];
                                Object main = XposedHelpers.callMethod(r, "isForMainFrame");
                                // 子资源 404 满天飞，只记主框架（那是“页面打不开”的真凭据），
                                // 主框架错误很低频，所以不放进详细日志里。
                                if (!Boolean.TRUE.equals(main) && !verbose()) return;
                                Object wv = XposedHelpers.getObjectField(param.thisObject, "a");
                                Object url = XposedHelpers.callMethod(r, "getUrl");
                                Object code = XposedHelpers.callMethod(param.args[2], "getStatusCode");
                                log("httpError " + code + " main=" + main
                                        + " owner=" + ownerTypeId(wv) + " " + shortUrl(String.valueOf(url)));
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookHttpError: " + t);
        }
    }

    /** onPageStarted / onPageFinished / onPageCommitVisible 统一挂日志。 */
    private static void hookPageEvent(Class<?> ge, Class<?> wvCls, String name, boolean withBitmap) {
        try {
            // onPageStarted / onPageFinished 是“这次到底有没有开始加载”的唯一证据，
            // 每次加载各一行，频率很低，所以无条件记；onPageCommitVisible 可能触发多次，留给详细日志。
            final boolean always = "onPageStarted".equals(name) || "onPageFinished".equals(name);
            final boolean finished = "onPageFinished".equals(name);
            XC_MethodHook cb = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (finished) {
                        // 加载结束（不管成功失败）就把看门狗摘掉
                        try {
                            clearPending(XposedHelpers.getObjectField(param.thisObject, "a"));
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!always && !verbose()) return;
                    try {
                        Object wv = XposedHelpers.getObjectField(param.thisObject, "a");
                        log(name + " owner=" + ownerTypeId(wv)
                                + " " + shortUrl(String.valueOf(param.args[1])));
                    } catch (Throwable ignored) {
                    }
                }
            };
            // 注意：不能把 Class[] 直接塞进可变参数，必须逐个写出来，
            // 否则 XposedHelpers 会把整个数组当成一个“参数类型”，抛 ClassNotFoundError。
            if (withBitmap) {
                XposedHelpers.findAndHookMethod(ge, name, wvCls, String.class,
                        android.graphics.Bitmap.class, cb);
            } else {
                XposedHelpers.findAndHookMethod(ge, name, wvCls, String.class, cb);
            }
        } catch (Throwable t) {
            log("hookPageEvent " + name + ": " + t);
        }
    }

    /**
     * 正在加载中的 WebView（loadUrl 已发出、还没等到 onPageFinished / onReceivedError）。
     * 用来做“连接挂着不动”的看门狗——被墙的域名典型表现就是 SYN 发出去没有任何回应，
     * WebView 一直转圈，十几秒都不会报错。
     * <p>
     * value 是**这一次**加载的时间戳 token。同一个 WebView 会被反复 loadUrl（换关键词、
     * 切回 tab），旧的那次超时绝不能把新加载的页面顶掉 —— 这正是 v1.5.1 的回归：
     * <pre>
     * 30.034 loadUrl(search=12)  → 计划 42.035 报超时
     * 39.326 loadUrl(search=37)  → 用户其实在看 37
     * 42.035 旧定时器触发，把 37 的页面换成了“超时”提示页
     * </pre>
     */
    private static final WeakHashMap<Object, Long> PENDING_LOAD = new WeakHashMap<>();

    /** loadUrl 之后 15 秒还没有任何回调 → 认定连接挂死，给提示页。 */
    private static void watchTimeout(final Object webView, final int owner,
                                     final String url, final long token) {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        Long cur = PENDING_LOAD.get(webView);
                        // 已经加载完（被 clearPending 摘掉），或者已经被更新的一次 loadUrl 取代
                        if (cur == null || cur.longValue() != token) return;

                        // 用户切走了：WebView 会被 pause，加载停在半路、onPageFinished 不来。
                        // 这种情况报“超时”纯属误伤（切回来会看到一个错误页），直接跳过。
                        boolean shown = false;
                        try {
                            shown = Boolean.TRUE.equals(
                                    XposedHelpers.callMethod(webView, "isShown"));
                        } catch (Throwable ignored) {
                        }
                        if (!shown) {
                            logv("timeout ignored (not shown) owner=" + owner);
                            return;
                        }

                        // 已经有渲染进度 = 页面在动，不是“挂着不动”
                        int progress = -1;
                        try {
                            Object p = XposedHelpers.callMethod(webView, "getProgress");
                            if (p instanceof Integer) progress = (Integer) p;
                        } catch (Throwable ignored) {
                        }
                        if (progress > 0) {
                            logv("timeout ignored (progress=" + progress + ") owner=" + owner);
                            return;
                        }

                        PENDING_LOAD.remove(webView);
                        log("load TIMEOUT owner=" + owner + " progress=" + progress
                                + " " + shortUrl(url));
                        Config cfg = HookPrefs.peek();
                        if (cfg == null || !cfg.errorHint) return;
                        showFailPage(webView, -7,
                                "net::ERR_TIMED_OUT（15 秒没有任何响应）", url);
                    } catch (Throwable ignored) {
                    }
                }
            }, 15000L);
        } catch (Throwable ignored) {
        }
    }

    /** 页面加载结束（成功或失败）就把看门狗摘掉。 */
    private static void clearPending(Object webView) {
        try {
            PENDING_LOAD.remove(webView);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 把网页卡片点亮。
     * <p>
     * 卡片里的层次（资源 id 查出来的）：
     * <pre>
     *   E = id/web_place_holder_view   占位层
     *   B = id/net_search_web_content  FrameLayout，WebPageWebView(D) 加在这层里
     *   F = id/ll_error                错误页
     *   v_mask = id/v_mask             遮罩，跟随 F 的可见性
     * </pre>
     * 开始加载时 {@code f0()} 把 B 设成 GONE + alpha 0，并且因为 B 是 GONE，
     * 里面的 WebView 量出来的尺寸是 0x0（日志实测）。官方 {@code w()} 负责把 B 显示出来，
     * 但它在这几种 tab 上从来没被调用过（日志里一次 card.w() 都没有），
     * 于是 B 一直 GONE、WebView 一直 0x0，屏幕上只有卡片底色。
     * <p>
     * 这里直接设成终态，不依赖任何动画：
     * B 可见 + alpha 1、E 隐藏、遮罩跟错误页对齐。
     */
    private static void ensureCardShown(Object listener) {
        try {
            if (listener == null) return;
            Object bObj = XposedHelpers.getObjectField(listener, "B");
            Object eObj = get(listener, "E");
            if (!(bObj instanceof android.view.View)) return;
            android.view.View b = (android.view.View) bObj;

            boolean shown = b.getVisibility() == android.view.View.VISIBLE && b.getAlpha() > 0.99f;
            if (shown) return;

            b.setAlpha(1.0f);
            b.setVisibility(android.view.View.VISIBLE);
            if (eObj instanceof android.view.View) {
                ((android.view.View) eObj).setVisibility(android.view.View.GONE);
            }
            setMaskByErrorPage(listener);
            log("card shown: " + describeCard(listener));
        } catch (Throwable t) {
            log("ensureCardShown: " + t);
        }
    }

    /** v_mask 必须和错误页(ll_error)保持一致的可见性，否则会盖住整张卡片。 */
    private static void setMaskByErrorPage(Object listener) {
        try {
            Object err = get(listener, "F");
            // 资源 id 每个版本都会变（8.90.67.0 是 0x7f0a0679，8.90.69.4 是 0x7f0a067c），
            // 所以按名字现查，不写死。
            int maskId = idOf(listener, "v_mask");
            if (maskId == 0) return;
            Object mask = XposedHelpers.callMethod(listener, "findViewById", maskId);
            if (!(mask instanceof android.view.View) || !(err instanceof android.view.View)) return;
            int vis = ((android.view.View) err).getVisibility();
            if (((android.view.View) mask).getVisibility() != vis) {
                ((android.view.View) mask).setVisibility(vis);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 按资源名查 id（跨版本资源 id 会漂移，不能写死常量）。 */
    private static int idOf(Object view, String name) {
        try {
            Object ctx = XposedHelpers.callMethod(view, "getContext");
            Object pkg = XposedHelpers.callMethod(ctx, "getPackageName");
            Object res = XposedHelpers.callMethod(ctx, "getResources");
            Object id = XposedHelpers.callMethod(res, "getIdentifier",
                    name, "id", String.valueOf(pkg));
            return id instanceof Integer ? (Integer) id : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 一行日志：B / E / 错误页 / WebView 尺寸 */
    private static String describeCard(Object listener) {
        StringBuilder sb = new StringBuilder();
        sb.append("B=").append(describe(get(listener, "B")));
        sb.append(" E=").append(describe(get(listener, "E")));
        sb.append(" err=").append(describe(get(listener, "F")));
        Object d = get(listener, "D");
        sb.append(" D=").append(describe(d));
        if (d instanceof android.view.View) {
            android.view.View v = (android.view.View) d;
            sb.append('(').append(v.getWidth()).append('x').append(v.getHeight()).append(')');
        }
        return sb.toString();
    }

    private static Object get(Object o, String field) {
        try {
            return XposedHelpers.getObjectField(o, field);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 日志用：visibility + alpha */
    private static String describe(Object v) {
        if (!(v instanceof android.view.View)) return "null";
        android.view.View view = (android.view.View) v;
        String vis;
        switch (view.getVisibility()) {
            case android.view.View.VISIBLE: vis = "VISIBLE"; break;
            case android.view.View.INVISIBLE: vis = "INVISIBLE"; break;
            default: vis = "GONE"; break;
        }
        return vis + "/" + view.getAlpha();
    }

    /**
     * 页面真的加载不出来时，在卡片里画一个自己的提示页。
     * <p>
     * 背景：官方那张“网络异常，无法展示在线结果”被我们拦掉了（不然谷歌/X 会被误判），
     * 代价是**真失败**的时候卡片只剩一块黑底，看起来像“模块搞坏了”。
     * 这里用 data: URL 塞一张极简提示页，把错误码和最常见的原因直接写出来。
     */
    private static void showFailPage(Object webView, int code, String desc, String failingUrl) {
        try {
            String html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                    + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                    + "<style>body{margin:0;padding:28px 20px;background:#f7f7f8;color:#1a1a1a;"
                    + "font:15px/1.75 -apple-system,'PingFang SC','Noto Sans SC',sans-serif}"
                    + "@media(prefers-color-scheme:dark){body{background:#131314;color:#e8e8e8}}"
                    + "h1{font-size:17px;font-weight:600;margin:0 0 14px}"
                    + "p{margin:8px 0;font-size:12.5px;color:#8a8a8e;word-break:break-all}"
                    + ".code{color:#e5484d;font-weight:600;font-size:13px}"
                    + "ul{margin:12px 0 0;padding-left:18px;font-size:12.5px;color:#8a8a8e}"
                    + "li{margin:5px 0}</style></head><body>"
                    + "<h1>这个网页没能加载</h1>"
                    + "<p class=\"code\">" + code + " · " + escapeHtml(desc) + "</p>"
                    + "<p>" + escapeHtml(shortUrl(failingUrl)) + "</p>"
                    + "<ul>" + explainError(code) + "</ul>"
                    + "</body></html>";
            String data = "data:text/html;charset=utf-8," + Uri.encode(html, "utf-8");
            XposedHelpers.callMethod(webView, "loadUrl", data);
            logv("showFailPage owner=" + ownerTypeId(webView) + " code=" + code);
        } catch (Throwable t) {
            log("showFailPage: " + t);
        }
    }

    /** 把 WebView 的错误码翻译成“人话”。 */
    private static String explainError(int code) {
        String r;
        switch (code) {
            case -2:
                r = "<li>域名解析失败（DNS）：这个域名多半需要走代理</li>"
                        + "<li>维基百科、X 在国内直连是不通的，确认代理规则覆盖了它</li>";
                break;
            case -6:
                r = "<li>连接被重置：典型的网络阻断，或者代理没生效</li>"
                        + "<li>确认代理的「分应用代理」里包含全局搜索</li>";
                break;
            case -7:
            case -8:
                r = "<li>连接超时：网络太慢，或者代理节点不通</li>";
                break;
            case -9:
                r = "<li>重定向次数过多</li>";
                break;
            case -10:
                r = "<li>不支持的协议</li>";
                break;
            case -13:
                r = "<li>文件读取失败</li>";
                break;
            case -14:
                r = "<li>连接被服务器拒绝</li>";
                break;
            default:
                r = "<li>如果这个站点需要代理，先确认代理已开启并覆盖该域名</li>";
                break;
        }
        return r + "<li>换一个站点能打开，就说明是这个域名/网络的问题，不是模块</li>";
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * 把用户填的链接补成能用的 URL。
     * <p>
     * 用户填的东西五花八门：`https://x.com/search?q=%s`、`192.168.123.1`、
     * `example.com`、`//example.com`。只有第一种是合法 URL，其余直接丢给
     * {@code loadUrl} 会被当成相对路径或搜索词。
     * <p>
     * 局域网地址（路由器管理页那种）默认补 `http://` —— 它们绝大多数没有 https，
     * 硬补 https 只会撞自签证书。
     *
     * @return 可用 URL；模板为空时返回 null
     */
    private static String normalizeUrl(String tpl) {
        if (tpl == null) return null;
        String t = tpl.trim();
        if (t.isEmpty()) return null;
        if (t.startsWith("http://") || t.startsWith("https://")) return t;
        if (t.startsWith("//")) return "https:" + t;
        if (isPrivateHost(t)) return "http://" + t;
        return "https://" + t;
    }

    /** 局域网 / 本机地址：192.168.* / 10.* / 172.16-31.* / 127.* / localhost */
    private static boolean isPrivateHost(String url) {
        String h = url;
        int slash = h.indexOf('/');
        if (slash > 0) h = h.substring(0, slash);
        int q = h.indexOf('?');
        if (q > 0) h = h.substring(0, q);
        int colon = h.indexOf(':');
        if (colon > 0) h = h.substring(0, colon);
        h = h.toLowerCase(java.util.Locale.ROOT);
        if (h.equals("localhost") || h.startsWith("127.")) return true;
        if (h.startsWith("192.168.") || h.startsWith("10.")) return true;
        if (h.startsWith("172.")) {
            try {
                String[] p = h.split("\\.");
                int b = Integer.parseInt(p[1]);
                return b >= 16 && b <= 31;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /** 日志里只留 host + 路径前 48 字符，去掉长 query，避免刷屏。 */
    private static String shortUrl(String url) {
        if (url == null || url.isEmpty()) return "(empty)";
        try {
            Uri u = Uri.parse(url);
            String host = u.getHost();
            if (host == null) return url.length() > 60 ? url.substring(0, 60) : url;
            String path = u.getPath();
            if (path == null) path = "";
            // https 是默认情况，省略不写；其它协议（尤其是 http）必须显式标出来，
            // 否则排查“到底是 http 还是 https 撞了证书”时完全看不出来。
            String scheme = u.getScheme();
            String prefix = (scheme == null || "https".equalsIgnoreCase(scheme))
                    ? "" : scheme + "://";
            String s = prefix + host + path;
            String q = u.getQuery();
            if (q != null && !q.isEmpty()) {
                s = s + "?" + (q.length() > 24 ? q.substring(0, 24) + "…" : q);
            }
            return s.length() > 90 ? s.substring(0, 90) : s;
        } catch (Throwable t) {
            return url.length() > 60 ? url.substring(0, 60) : url;
        }
    }

    /** 把关键词填进 URL 模板：%s / %1$s 都支持。 */
    private static String fillTemplate(String tpl, String kw) {
        if (tpl == null || tpl.isEmpty()) return "";
        String enc;
        try {
            enc = Uri.encode(kw == null ? "" : kw, "utf-8");
        } catch (Throwable t) {
            enc = kw == null ? "" : kw;
        }
        if (tpl.indexOf('%') < 0) {
            // 模板里没有占位符：这是个“固定页面”（比如某个站点的首页）。
            // 以前是直接把关键词拼在末尾，于是 https://example.com 变成
            // https://example.com关键词 —— 非法 URL，WebView 直接黑屏。
            // 现在原样加载模板本身，关键词忽略掉。
            log("template has no %s, load as fixed page: " + shortUrl(tpl));
            return tpl;
        }
        try {
            return String.format(java.util.Locale.CHINA, tpl, enc);
        } catch (Throwable t) {
            return tpl.replace("%s", enc).replace("%1$s", enc);
        }
    }

    /**
     * 这个 WebPageWebView 属于哪个 tab？
     * <p>
     * WebPageWebView.c(ctx, callback, adapter, Integer typeId, type, url) 会把 typeId 存进字段 C：
     * 1 = 综合页，2 = 网页 tab，7 = 抖音搜索，9 = 哔哩哔哩，10 = DeepSeek，9000+ = 我们自己加的 tab。
     * 比看 View 层级 / 调用栈都可靠。
     */
    private static int ownerTypeId(Object webView) {
        try {
            Object c = XposedHelpers.getObjectField(webView, "C");
            if (c instanceof Integer) return (Integer) c;
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** 综合页里那张网页内容卡片（typeId = 1）。 */
    private static boolean inComprehensiveCard(Object webView) {
        return ownerTypeId(webView) == 1;
    }

    /** 我们自己追加的 tab（typeId = 9000 + uid）。 */
    private static boolean isOurTab(Object webView) {
        return ownerTypeId(webView) >= CUSTOM_TYPE_BASE;
    }

    /**
     * l.b(Context, keyword, engine, scene) 的兜底护栏。
     * 已知引擎：0x385 百度 / 0x388~0x38b 头条系、抖音、哔哩哔哩。
     * 其它值（尤其是 0）会掉进 default 分支，用两个占位符却只传一个参数 → 直接抛异常闪退。
     */
    private static void hookLbGuard(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(
                    "com.vivo.globalsearch.business_common.utils.l", cl);
            Class<?> scene = XposedHelpers.findClass(
                    "com.vivo.globalsearch.business_common.channel.WebChannelHelper$ChannelScene", cl);
            XposedHelpers.findAndHookMethod(cls, "b", Context.class, String.class, int.class, scene,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                int eng = (Integer) param.args[2];
                                if (eng == 0x385 || (eng >= 0x388 && eng <= 0x38b)) return;
                                String kw = param.args[1] instanceof String ? (String) param.args[1] : "";
                                param.setResult("https://m.baidu.com/s?from=0&tn=ins&word="
                                        + Uri.encode(kw, "utf-8") + "&ua=baidu_ua_value");
                                log("l.b guard: unknown engine " + eng);
                            } catch (Throwable t) {
                                log("l.b guard: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookLbGuard: " + t);
        }
    }

    /**
     * “点开浏览器”这条路：i0.F(Context, url, keyword, engine, extra, scene)。
     * <p>
     * 综合页那张网页卡片被点击时，走的就是这里，而且传进来的 url 是空串。
     * i0.F 在 url 为空时**写死**了百度：
     * <pre>
     * "https://m.baidu.com/s?from=%1$s&tn=ins&word=%2$s&ua=baidu_ua_value"
     * </pre>
     * 引擎值只被塞进 {@code from=} 参数，主体永远是 m.baidu.com。所以只改
     * WebPageWebView.a() 对“点开浏览器”完全没用——那条路根本不经过 a()。
     * <p>
     * 这里把“按关键词去搜”的跳转改成用户选的引擎；已经有具体链接的跳转一律不动。
     */
    private static void hookOpenBrowser(ClassLoader cl) {
        try {
            Class<?> scene = XposedHelpers.findClass(
                    "com.vivo.globalsearch.business_common.channel.WebChannelHelper$ChannelScene", cl);
            // 8.90.67.0: utils.i0.F(Context,url,keyword,engine,extra,scene)
            // 8.90.69.4: utils.j0.G(同签名) —— 按签名试，避免撞上同名不同类的 utils.i0 / utils.j0
            hookOnAny(cl,
                    new String[]{
                            "com.vivo.globalsearch.business_common.utils.i0",
                            "com.vivo.globalsearch.business_common.utils.j0",
                            "com.vivo.globalsearch.business_common.utils.h0"},
                    new String[]{"F", "G"},
                    Context.class, String.class, String.class,
                    int.class, String.class, scene, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Config cfg = HookPrefs.get(app());
                                if (cfg == null) return;

                                String url = param.args[1] instanceof String ? (String) param.args[1] : "";
                                String kw = param.args[2] instanceof String ? (String) param.args[2] : "";

                                // 1) 引擎改写：只接管“按关键词去搜”的跳转
                                if (cfg.webEngine) {
                                    String target = null;
                                    if (url.isEmpty()) {
                                        if (!kw.isEmpty()) target = kw;
                                    } else if (isAppBaiduSearch(url)) {
                                        if (kw.isEmpty()) kw = queryParam(url, "word");
                                        if (!kw.isEmpty()) target = kw;
                                    }
                                    if (target != null) {
                                        String out = Sources.engineUrl(cfg.engineId, target, cfg.engineCustom);
                                        param.args[1] = out;
                                        url = out;
                                        log("open browser engine -> " + shortUrl(out));
                                    }
                                }

                                // 2) 外链走系统默认浏览器。
                                //    i0.F 原本会优先用 vivo 浏览器自己的 lightweb SDK，
                                //    那条路不经过 startActivity，所以之前“外链走默认浏览器”对它无效。
                                if (cfg.externalLinks && url.startsWith("http")) {
                                    Context ctx = param.args[0] instanceof Context
                                            ? (Context) param.args[0] : app();
                                    if (ctx == null) return;
                                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                    ctx.startActivity(i);
                                    param.setResult(null);
                                    log("open with default browser -> " + shortUrl(url));
                                }
                            } catch (Throwable t) {
                                log("openBrowser: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookOpenBrowser: " + t);
        }
    }

    /** App 自己用 i0.F 拼的百度搜索链接（url 为空时那条路径），带 tn=ins。 */
    private static boolean isAppBaiduSearch(String url) {
        return url.contains("baidu.com/s?") && url.contains("tn=ins");
    }

    private static String queryParam(String url, String name) {
        try {
            String q = Uri.parse(url).getQueryParameter(name);
            return q == null ? "" : q;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * “网页”tab 的名字是每次搜索开始时被 SearchResultView.I(SearchInfoItem, boolean)
     * 用 fr.a.a(Context)（引擎名：百度搜索 / 谷歌搜索 …）重新覆盖一遍的，
     * 所以只改 TabItem 的 r/s 字段对它是无效的。这里直接改名字来源。
     * <p>
     * <b>但它有个坑</b>：{@code I()} 里是这样写的——
     * <pre>
     * if (fr.a.d(ctx, "webpage")) {            // 按 type 字符串判断“有没有网页 tab”
     *     int idx = l(2);                      // 按 typeId 找位置，找不到返回 0
     *     mTabs.set(idx, new Triple(引擎名, ...));
     * }
     * </pre>
     * {@code l(int)} 的实现是“遍历找 typeId 相等的项，找不到 {@code return 0}”。
     * 一旦网页 tab 被停用（或它不在列表里），{@code l(2)} 就返回 0，
     * 引擎名会被写到<b>第 0 个 tab</b>上——也就是“综合”tab 莫名其妙变成
     * “百度 / baidu”，而且哪个 tab 排第一哪个中招。
     * <p>
     * 所以这里加一道护栏：在 {@code I()} 执行期间，如果列表里根本找不到 typeId=2 的 tab，
     * 就让 {@code d(ctx,"webpage")} 返回 false，整段覆盖直接跳过。
     */
    private static void hookWebTabName(ClassLoader cl) {
        try {
            Class<?> cls = findClassWith(cl, new String[]{"gr.a", "fr.a", "hr.a"}, "a", Context.class);
            XposedHelpers.findAndHookMethod(cls, "a", Context.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!(param.args[0] instanceof Context)) return;
                        Config cfg = HookPrefs.get((Context) param.args[0]);
                        if (cfg == null) return;
                        String n = cfg.tabNames.get(Config.key(2, "webpage"));
                        if (n != null && !n.isEmpty()) param.setResult(n);
                    } catch (Throwable t) {
                        log("webTabName: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            log("hookWebTabName: " + t);
        }

        // ---- 护栏 1：标记“正在执行 I()/K()”，只在这一次调用里影响 d() ----
        try {
            Class<?> sr = XposedHelpers.findClass(
                    "com.vivo.globalsearch.result_page.view.SearchResultView", cl);
            Class<?> info = XposedHelpers.findClass(
                    "com.vivo.globalsearch.business_common.bean.SearchInfoItem", cl);
            // 8.90.67.0: I(SearchInfoItem, boolean)；8.90.69.4: K(SearchInfoItem, boolean)
            hookMethodAny(sr, new String[]{"K", "I"}, info, boolean.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    inStartSearch = true;
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    inStartSearch = false;
                }
            });
        } catch (Throwable t) {
            log("hookStartSearchFlag: " + t);
        }

        // ---- 护栏 2：I() 期间，网页 tab 定位不到时让 d() 返回 false ----
        try {
            Class<?> fa = findClassWith(cl, new String[]{"gr.a", "fr.a", "hr.a"}, "d",
                    Context.class, String.class);
            XposedHelpers.findAndHookMethod(fa, "d", Context.class, String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!inStartSearch) return;
                                if (!"webpage".equals(String.valueOf(param.args[1]))) return;
                                Object ctx = param.args[0];
                                if (!(ctx instanceof Context)) return;
                                // 直接看真实列表里有没有 typeId == 2 的项；
                                // 没有就说明 l(2) 会返回 0，必须阻止这次覆盖。
                                Object list = XposedHelpers.callMethod(param.thisObject, "b", ctx);
                                if (!(list instanceof List)) return;
                                boolean has2 = false;
                                for (Object tab : (List<?>) list) {
                                    if (typeIdOf(tab) == 2) {
                                        has2 = true;
                                        break;
                                    }
                                }
                                if (!has2) {
                                    param.setResult(Boolean.FALSE);
                                    logv("tab name guard: no typeId=2, skip engine-name override");
                                }
                            } catch (Throwable t) {
                                log("tabNameGuard: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookTabNameGuard: " + t);
        }
    }

    private static int typeIdOf(Object tab) {
        try {
            Object v = XposedHelpers.callMethod(tab, "getTypeId");
            return v instanceof Integer ? (Integer) v : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    // =====================================================================
    // 7.5 网页 tab 滚动时背景不再渐变加深
    // =====================================================================

    private static void hookWebBgFade(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(
                    "com.vivo.globalsearch.result_page.view.WebPageSearchResultView", cl);
            // playContainerBgAnim(float progress)：progress*254 作为背景 drawable 的 alpha
            XposedHelpers.findAndHookMethod(cls, "a0", float.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Config cfg = HookPrefs.get(app());
                        if (cfg.webPageBgFade) return;   // 用户想保留渐变
                        param.setResult(null);
                    } catch (Throwable t) {
                        log("webBgFade: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            log("hookWebBgFade: " + t);
        }
    }

    // =====================================================================
    // 7.6 兜底：抖音来源的网页卡片不加载内容
    // =====================================================================

    private static void hookDouyinWeb(ClassLoader cl) {
        try {
            Class<?> cls = XposedHelpers.findClass(
                    "com.vivo.globalsearch.business_common.view.result.WebPageWebView", cl);
            Class<?> scene = XposedHelpers.findClass(
                    "com.vivo.globalsearch.business_common.channel.WebChannelHelper$ChannelScene", cl);
            // a(keyword, scene) 返回最终 URL：E 非空则 String.format(E, kw)，否则 l.b(...)
            XposedHelpers.findAndHookMethod(cls, "a", String.class, scene, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Config cfg = HookPrefs.get(app());
                        if (!cfg.blockShortVideo) return;
                        Object r = param.getResult();
                        if (!(r instanceof String)) return;
                        String url = (String) r;
                        if (url.contains("douyin.com") || url.contains("so.douyin")) {
                            log("blocked douyin web url: " + url);
                            param.setResult("about:blank");
                        }
                    } catch (Throwable t) {
                        log("douyinWeb: " + t);
                    }
                }
            });
        } catch (Throwable t) {
            log("hookDouyinWeb: " + t);
        }
    }

    // =====================================================================
    // 8. 设置入口内嵌到全局搜索自带设置页
    // =====================================================================

    private static void hookSettingsEntry(ClassLoader cl) {
        XC_MethodHook add = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    Config cfg = HookPrefs.get(app());
                    if (!cfg.settingsEntry) return;
                    addEntry(param.thisObject);
                } catch (Throwable t) {
                    log("settingsEntry: " + t);
                }
            }
        };
        // 8.90.71.4：settingpage.view.r0、dj.*、fu.c，方法 k()
        // 8.90.69.4：settingpage.view.q0、ej.*、eu.b，方法 k()
        String[] newTargets = {
                "com.vivo.globalsearch.settingpage.view.r0",
                "dj.d", "dj.i", "dj.l", "dj.m", "fu.c",
                "com.vivo.globalsearch.settingpage.view.q0",
                "ej.d", "ej.h", "ej.k", "ej.m", "eu.b"
        };
        for (String name : newTargets) {
            try {
                Class<?> c = XposedHelpers.findClass(name, cl);
                XposedBridge.hookAllMethods(c, "k", add);
            } catch (Throwable t) {
                log("settingsEntry " + name + ": " + t);
            }
        }
        // 8.90.67.0 兜底
        String[] oldTargets = {
                "com.vivo.globalsearch.settingpage.view.g1",
                "com.vivo.globalsearch.settingpage.view.h0"
        };
        for (String name : oldTargets) {
            try {
                Class<?> c = XposedHelpers.findClass(name, cl);
                XposedBridge.hookAllMethods(c, "j", add);
            } catch (Throwable t) {
                log("settingsEntry " + name + ": " + t);
            }
        }
    }

    /**
     * 往当前设置页末尾插一条“全局搜索增强”入口。
     * <p>
     * 该 APK 的 androidx.preference 已被混淆，不能用标准 API 名：
     * <ul>
     *   <li>PreferenceFragmentCompat → {@code androidx.preference.h0}，无 getPreferenceScreen()，
     *       PreferenceScreen 在 {@code h0.s}（PreferenceManager p0）的 {@code g} 字段上；</li>
     *   <li>setKey/setTitle/setSummary → {@code I(String)} / {@code M(String)} / {@code L(CharSequence)}；</li>
     *   <li>OnPreferenceClickListener → {@code androidx.preference.x}，方法 {@code c(Preference)Z}，
     *       无 setter，直接写 Preference 的 {@code L1} 字段；</li>
     *   <li>findPreference → {@code PreferenceGroup.R(CharSequence)}（按 key 匹配），
     *       addPreference → {@code PreferenceGroup.W(Preference)}。</li>
     * </ul>
     */
    private static void addEntry(Object fragment) {
        if (fragment == null) return;

        Object mgr;
        Object screen;
        try {
            mgr = XposedHelpers.getObjectField(fragment, "s");
            if (mgr == null) return;
            screen = XposedHelpers.getObjectField(mgr, "g");
        } catch (Throwable t) {
            return;
        }
        if (screen == null) return;
        // 只认真正的 PreferenceScreen，防止误挂到同名类上
        if (!"androidx.preference.PreferenceScreen".equals(screen.getClass().getName())) return;

        try {
            if (XposedHelpers.callMethod(screen, "R", "vsk_entry") != null) return;
        } catch (Throwable ignored) {
        }

        Context ctx;
        try {
            ctx = (Context) XposedHelpers.callMethod(fragment, "getContext");
        } catch (Throwable t) {
            try {
                ctx = (Context) XposedHelpers.callMethod(fragment, "getActivity");
            } catch (Throwable t2) {
                return;
            }
        }
        if (ctx == null) return;
        final Context fctx = ctx;

        try {
            Class<?> prefCls = Class.forName("androidx.preference.Preference", false,
                    ctx.getClassLoader());
            // 该版本只保留了 (Context, AttributeSet...) 构造器
            Object pref = XposedHelpers.newInstance(prefCls,
                    new Class<?>[]{Context.class, android.util.AttributeSet.class},
                    new Object[]{ctx, null});
            XposedHelpers.callMethod(pref, "I", "vsk_entry");                       // setKey
            XposedHelpers.callMethod(pref, "M", "全局搜索增强");                     // setTitle
            XposedHelpers.callMethod(pref, "L", "短视频卡片 · Tab 管理 · 外链行为 · 自定义源"); // setSummary

            Class<?> listenerCls = Class.forName("androidx.preference.x", false,
                    ctx.getClassLoader());
            Object listener = Proxy.newProxyInstance(listenerCls.getClassLoader(),
                    new Class<?>[]{listenerCls}, (proxy, method, args) -> {
                        String n = method.getName();
                        if ("toString".equals(n)) return "VskPreferenceClickListener";
                        if ("hashCode".equals(n)) return System.identityHashCode(proxy);
                        if ("equals".equals(n)) return proxy == args[0];
                        // OnPreferenceClickListener 的方法名每个版本都变：
                        // 67.0 是 c()、69.4 是 d()、71.4 是 f()
                        // 统一按「一个参数、返回 boolean」来认
                        if (args != null && args.length == 1
                                && method.getReturnType() == boolean.class) {
                            openModuleSettings(fctx);
                            return true;
                        }
                        return null;
                    });
            XposedHelpers.setObjectField(pref, "L1", listener);                     // 点击监听

            Object container = null;
            try {
                container = XposedHelpers.callMethod(screen, "R", "pref_key_setting_group_three");
            } catch (Throwable ignored) {
            }
            if (container == null) container = screen;
            XposedHelpers.callMethod(container, "W", pref);                          // addPreference
        } catch (Throwable t) {
            log("addEntry: " + t);
        }
    }

    private static void openModuleSettings(Context ctx) {
        try {
            Intent i = new Intent();
            i.setClassName(BuildConfig.APPLICATION_ID, BuildConfig.APPLICATION_ID + ".MainActivity");
            if (!(ctx instanceof Activity)) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable t) {
            log("openModuleSettings: " + t);
        }
    }

    // =====================================================================
    // 8.5 免 Root 生效：模块设置页发广播 → 本进程自杀 → 下次打开即加载新配置
    // =====================================================================

    public static final String ACTION_RESTART = "com.vivokit.gsmod.RESTART";
    /** 设置页保存配置后发出来，注入进程收到就丢掉配置缓存，不用重启也能生效 */
    public static final String ACTION_CONFIG_CHANGED = "com.vivokit.gsmod.CONFIG_CHANGED";

    private static void hookKillReceiver(ClassLoader cl) {
        try {
            Class<?> instr = XposedHelpers.findClass("android.app.Instrumentation", cl);
            XposedHelpers.findAndHookMethod(instr, "callApplicationOnCreate", Application.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object a = param.args[0];
                                if (a instanceof Context) registerKillReceiver((Context) a);
                            } catch (Throwable t) {
                                log("killReceiver: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            log("hookKillReceiver: " + t);
        }
    }

    private static void registerKillReceiver(Context ctx) {
        try {
            IntentFilter f = new IntentFilter(ACTION_RESTART);
            f.addAction(ACTION_CONFIG_CHANGED);
            BroadcastReceiver r = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    String a = i == null ? null : i.getAction();
                    if (ACTION_CONFIG_CHANGED.equals(a)) {
                        HookPrefs.invalidate();
                        log("config changed -> cache dropped");
                        return;
                    }
                    log("restart requested -> kill self");
                    try {
                        android.os.Process.killProcess(android.os.Process.myPid());
                    } catch (Throwable ignored) {
                    }
                }
            };
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(r, f);
            }
            log("kill receiver registered");
            // 这里 Application 已经创建，可以正常读配置了：后台预热一次
            try {
                final Context fctx = ctx;
                new Thread(() -> {
                    try {
                        HookPrefs.get(fctx);
                        log("prefetch done, loaded=" + HookPrefs.isLoaded());
                    } catch (Throwable ignored) {
                    }
                }, "vsk-prefetch").start();
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            log("registerKillReceiver: " + t);
        }
    }

    // =====================================================================
    // 9. 把当前真实 tab 列表回传给模块设置页
    // =====================================================================
    private static void reportTabs(Context ctx, List<?> tabs) {
        if (tabs == null || tabs.isEmpty()) return;
        try {
            JSONArray arr = new JSONArray();
            for (Object tab : tabs) {
                try {
                    Object typeId = XposedHelpers.callMethod(tab, "getTypeId");
                    Object type = XposedHelpers.callMethod(tab, "getType");
                    Object name = XposedHelpers.callMethod(tab, "getTabName", false);
                    JSONObject o = new JSONObject();
                    o.put("id", Config.key(typeId instanceof Integer ? (Integer) typeId : -1,
                            type == null ? "" : type.toString()));
                    o.put("typeId", typeId instanceof Integer ? (Integer) typeId : -1);
                    o.put("type", type == null ? "" : type.toString());
                    o.put("name", name == null ? "" : name.toString());
                    try {
                        Object url = XposedHelpers.callMethod(tab, "getUrl");
                        o.put("url", url == null ? "" : url.toString());
                    } catch (Throwable ignored) {
                    }
                    arr.put(o);
                } catch (Throwable ignored) {
                }
            }
            if (arr.length() == 0) return;
            String json = arr.toString();
            // 内容没变就不重复发；变了立刻发（tab 列表会随加载进度多次变化）
            if (json.equals(lastReported)) return;
            lastReported = json;
            Intent i = new Intent(TabReportReceiver.ACTION);
            i.setPackage(BuildConfig.APPLICATION_ID);
            // 关键：模块 App 可能处于 stopped 状态，不加这个 flag 广播会被系统直接丢弃
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            i.putExtra(TabReportReceiver.EXTRA_JSON, json);
            ctx.sendBroadcast(i);
        } catch (Throwable t) {
            log("reportTabs: " + t);
        }
    }

}
