package com.vivokit.gsmod;

import android.content.pm.ApplicationInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 方案 A：按结构特征从目标 APK 的 dex 里找类，不依赖 R8 混淆名。
 * <p>
 * 所有结果在 {@link Hooks#install} 时解析一次；解析不到就保持 null，由调用处记日志。
 */
final class Discovery {

    static String webViewClient;      // 类名（点分）
    static String tabProvider;        // 类名
    static String tabListMethod;      // b(Context) → CopyOnWriteArrayList
    static String tabNameMethod;      // a(Context) → String
    static String tabHasTypeMethod;   // d(Context, String) → boolean
    static String resultAdapter;      // 类名
    static String resultAdapterPopulateMethod; // i(int, ArrayList, String, int, String)
    static String compAdapter;        // 综合页网页区块 adapter 类名
    static String openBrowser;        // 类名
    static String openBrowserMethod;  // 静态方法名
    static String searchStartMethod;  // SearchResultView 上的搜索开始方法

    static String prefManager;        // PreferenceManager 类描述符
    static String prefFragmentBase;   // PreferenceFragmentCompat 类描述符
    static String prefBuildMethod;    // 构建 preference 的抽象方法名
    static final List<String> prefPages = new ArrayList<>();
    static String prefListenerIface;  // OnPreferenceClickListener 接口名
    static String prefListenerField;  // Preference 上持有它的字段名
    static String prefListenerMethod; // 接口方法名

    private static final String WV_SUPER = "Lcom/vivo/v5/webkit/WebViewClient;";
    private static final String WPWV = "Lcom/vivo/globalsearch/business_common/view/result/WebPageWebView;";
    private static final String SRV = "Lcom/vivo/globalsearch/result_page/view/SearchResultView;";
    private static final String PS = "Landroidx/preference/PreferenceScreen;";
    private static final String FRAG = "Landroidx/fragment/app/Fragment;";

    private static final String P_GETVIEW =
            "(ILandroid/view/View;Landroid/view/ViewGroup;)Landroid/view/View;";
    private static final String P_POPULATE =
            "(ILjava/util/ArrayList;Ljava/lang/String;ILjava/lang/String;)V";
    private static final String P_TAB_LIST =
            "(Landroid/content/Context;)Ljava/util/concurrent/CopyOnWriteArrayList;";
    private static final String P_TAB_NAME =
            "(Landroid/content/Context;)Ljava/lang/String;";
    private static final String P_TAB_HAS =
            "(Landroid/content/Context;Ljava/lang/String;)Z";
    private static final String P_START =
            "(Lcom/vivo/globalsearch/business_common/bean/SearchInfoItem;Z)V";
    private static final String P_OPEN =
            "(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;ILjava/lang/String;"
                    + "Lcom/vivo/globalsearch/business_common/channel/WebChannelHelper$ChannelScene;)V";
    private static final String P_LISTENER =
            "(Landroidx/preference/Preference;)Z";

    private Discovery() {
    }

    static void resolve(ClassLoader cl, ApplicationInfo ai) {
        long t0 = android.os.SystemClock.elapsedRealtime();
        String apk = ai != null ? ai.sourceDir : null;
        String[] splits = ai != null ? ai.splitSourceDirs : null;
        DexIndex idx = DexIndex.build(apk, splits);
        long t1 = android.os.SystemClock.elapsedRealtime();
        Hooks.log("discovery: dex scanned in " + (t1 - t0) + "ms, classes=" + idx.all().size());

        // 1) WebViewClient：父类是 WebViewClient，且有 WebPageWebView 类型的字段
        for (DexIndex.Cls c : idx.all()) {
            if (WV_SUPER.equals(c.superName) && c.fieldTypes.contains(WPWV)) {
                webViewClient = DexIndex.toName(c.name);
                break;
            }
        }

        // 2) Tab 提供者 + 搜索开始方法
        DexIndex.Cls sr = idx.cls(SRV);
        if (sr != null) {
            for (String ft : sr.fieldTypes) {
                if (idx.cls(ft) == null) continue;
                String lm = idx.methodName(ft, P_TAB_LIST);
                if (lm != null) {
                    tabProvider = DexIndex.toName(ft);
                    tabListMethod = lm;
                    tabNameMethod = idx.methodName(ft, P_TAB_NAME);
                    tabHasTypeMethod = idx.methodName(ft, P_TAB_HAS);
                    break;
                }
            }
            searchStartMethod = idx.methodName(SRV, P_START);
        }

        // 3) 结果列表适配器：有 getView(...)View，且有 (int,ArrayList,String,int,String)V
        for (String[] h : idx.hits(P_POPULATE)) {
            if (idx.methodName(h[0], P_GETVIEW) != null) {
                resultAdapter = DexIndex.toName(h[0]);
                resultAdapterPopulateMethod = h[1];
                break;
            }
        }

        // 4) 综合页网页区块 adapter：adapter 包下，有 getCount 且有 WebPageWebView 字段
        for (String[] h : idx.hits("()I")) {
            if (!h[0].startsWith("Lcom/vivo/globalsearch/result_page/adapter/")) continue;
            DexIndex.Cls c = idx.cls(h[0]);
            if (c != null && c.fieldTypes.contains(WPWV)) {
                compAdapter = DexIndex.toName(h[0]);
                break;
            }
        }

        // 5) 打开浏览器出口：utils 包下的 6 参静态方法
        for (String[] h : idx.hits(P_OPEN)) {
            if (h[0].startsWith("Lcom/vivo/globalsearch/business_common/utils/")) {
                openBrowser = DexIndex.toName(h[0]);
                openBrowserMethod = h[1];
                break;
            }
        }

        // 6) 设置页：PreferenceManager → Fragment 基类 → 子类
        for (DexIndex.Cls c : idx.all()) {
            if (c.name.startsWith("Landroidx/preference/") && c.fieldTypes.contains(PS)) {
                prefManager = c.name;
                break;
            }
        }
        if (prefManager != null) {
            for (DexIndex.Cls c : idx.all()) {
                if (c.name.startsWith("Landroidx/preference/")
                        && FRAG.equals(c.superName)
                        && c.fieldTypes.contains(prefManager)) {
                    prefFragmentBase = c.name;
                    break;
                }
            }
        }
        if (prefFragmentBase != null) {
            try {
                Class<?> base = Class.forName(DexIndex.toName(prefFragmentBase), false, cl);
                for (Method m : base.getDeclaredMethods()) {
                    if (Modifier.isAbstract(m.getModifiers())
                            && m.getParameterCount() == 0
                            && m.getReturnType() == void.class) {
                        prefBuildMethod = m.getName();
                        break;
                    }
                }
            } catch (Throwable t) {
                Hooks.log("discovery base: " + t);
            }
        }
        if (prefFragmentBase != null && prefBuildMethod != null) {
            for (DexIndex.Cls c : idx.all()) {
                if (c.name.equals(prefFragmentBase) || c.isAbstract() || c.isInterface()) continue;
                if (!isDescendant(idx, c, prefFragmentBase)) continue;
                try {
                    Class<?> k = Class.forName(DexIndex.toName(c.name), false, cl);
                    k.getDeclaredMethod(prefBuildMethod);
                    prefPages.add(k.getName());
                } catch (Throwable ignored) {
                }
            }
        }

        // 7) 点击监听：Preference 里类型为接口、且接口有 (Preference)Z 方法的字段
        try {
            Class<?> pref = Class.forName("androidx.preference.Preference", false, cl);
            for (Field f : pref.getDeclaredFields()) {
                Class<?> ft = f.getType();
                if (!ft.isInterface()) continue;
                for (Method m : ft.getMethods()) {
                    if (m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == pref
                            && m.getReturnType() == boolean.class) {
                        prefListenerField = f.getName();
                        prefListenerIface = ft.getName();
                        prefListenerMethod = m.getName();
                        break;
                    }
                }
                if (prefListenerField != null) break;
            }
        } catch (Throwable t) {
            Hooks.log("discovery listener: " + t);
        }

        Hooks.log("discovery: wvc=" + webViewClient
                + " tab=" + tabProvider + "(" + tabListMethod + "/" + tabNameMethod + "/" + tabHasTypeMethod + ")"
                + " adapter=" + resultAdapter + "(" + resultAdapterPopulateMethod + ")"
                + " comp=" + compAdapter
                + " open=" + openBrowser + "(" + openBrowserMethod + ")"
                + " start=" + searchStartMethod
                + " pref=" + prefManager + "/" + prefFragmentBase + "(" + prefBuildMethod + ")"
                + " pages=" + prefPages
                + " listener=" + prefListenerIface + "." + prefListenerMethod + "@" + prefListenerField
                + " in " + (android.os.SystemClock.elapsedRealtime() - t0) + "ms");
    }

    private static boolean isDescendant(DexIndex idx, DexIndex.Cls c, String base) {
        String s = c.superName;
        int guard = 0;
        while (s != null && guard++ < 64) {
            if (s.equals(base)) return true;
            DexIndex.Cls sc = idx.cls(s);
            if (sc == null) return false;
            s = sc.superName;
        }
        return false;
    }
}
