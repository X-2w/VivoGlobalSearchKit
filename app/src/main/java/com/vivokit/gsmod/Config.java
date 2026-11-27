package com.vivokit.gsmod;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 模块配置模型。整份配置以单个 JSON 字符串持久化，避免多键同步问题。 */
public final class Config {

    /** 屏蔽“综合”页里由抖音搜索提供的内容区块（type 81 / engineType 0x38a） */
    public boolean blockShortVideo = true;
    /** 允许对 tab 排序 / 停用 */
    public boolean tabCustomize = true;
    /** 允许追加自定义源 tab */
    public boolean customTabs = true;
    /** 外链不再强制跳 vivo 浏览器，走系统默认 */
    public boolean externalLinks = true;
    /** 网页搜索卡片不强制内置搜索引擎（只对综合页的网页搜索卡片生效） */
    public boolean webEngine = false;
    public String engineId = "google";
    public String engineCustom = "";
    /** 在全局搜索自带设置页内嵌入口 */
    public boolean settingsEntry = true;
    /** 网页 tab 滚动时背景渐变加深（默认关闭 = 去掉这个效果） */
    public boolean webPageBgFade = false;
    /** 自定义 tab 加载出错时不清空已渲染的页面（谷歌/X 这类站点会被误判成网络错误） */
    public boolean keepPageOnError = true;
    /** 网页卡片里点搜索结果，留在卡片内加载（和谷歌 tab 的行为一致） */
    public boolean keepInCard = true;
    /** 详细运行日志：排查用，会拖慢网页加载，默认关闭 */
    public boolean verboseLog = false;
    /** 网页真的加载不出来时，在卡片里画一张自己的提示页（含错误码和原因），避免黑屏 */
    public boolean errorHint = true;

    /** 一个用户自建的 tab：名字、卡片（=一个网页）、网页链接都由用户定。 */
    public static final class CustomTab {
        /** 稳定编号，typeId = 9000 + uid，增删别的 tab 不会让它换名字/换链接 */
        public int uid;
        /** 来源模板 id（Sources.ALL 里的 id），用于取默认名字和默认链接 */
        public String srcId;
        public String name = "";
        public String url = "";

        public CustomTab() {
        }

        public CustomTab(int uid, String srcId, String name, String url) {
            this.uid = uid;
            this.srcId = srcId == null ? "" : srcId;
            this.name = name == null ? "" : name;
            this.url = url == null ? "" : url;
        }

        public String displayName() {
            if (name != null && !name.isEmpty()) return name;
            Sources.Source s = Sources.byId(srcId);
            return s == null ? "自定义" : s.label;
        }

        public String templateUrl() {
            if (url != null && !url.isEmpty()) return url;
            Sources.Source s = Sources.byId(srcId);
            if (s != null && s.template != null && !s.template.isEmpty()) return s.template;
            return "https://www.google.com/search?q=%s";
        }
    }

    /** tab 顺序，元素为 key（typeId|type） */
    public List<String> order = new ArrayList<>();
    /** 已停用的 tab key */
    public Set<String> disabled = new LinkedHashSet<>();
    /** 用户自建 tab 列表（数量不限） */
    public List<CustomTab> customList = new ArrayList<>();
    /** 旧版字段：已启用的源 id，仅用于迁移到 customList */
    public List<String> sources = new ArrayList<>();
    /** tab 重命名：tabKey → 新名字 */
    public Map<String, String> tabNames = new LinkedHashMap<>();
    /** 自定义源 URL 覆盖：sourceId → 模板（含 %s 占位关键词） */
    public Map<String, String> sourceUrls = new LinkedHashMap<>();
    /** tab 级搜索源链接覆盖：tabKey → 模板（网页类 tab 生效，含自定义 tab） */
    public Map<String, String> tabUrls = new LinkedHashMap<>();
    /** 每个 tab 停用的卡片 typeId 集合：tabKey → set(typeId) */
    public Map<String, Set<String>> cardsOff = new LinkedHashMap<>();
    /** 已执行到的“清理旧改名残留”版本号（< CLEAN_VERSION 时跑一次迁移） */
    public int namesCleanVersion = 0;
    /** 已执行到的“内置源模板升级”版本号 */
    public int templateVersion = 0;

    public static String key(int typeId, String type) {
        return typeId + "|" + (type == null ? "" : type);
    }

    public boolean isDisabled(String key) {
        return disabled.contains(key);
    }

    public boolean isSourceEnabled(String id) {
        for (CustomTab c : customList) {
            if (id.equals(c.srcId)) return true;
        }
        return sources.contains(id);
    }

    /** 按 typeId 找自建 tab（typeId = 9000 + uid）。 */
    public CustomTab customOf(int typeId) {
        int uid = typeId - 9000;
        for (CustomTab c : customList) {
            if (c.uid == uid) return c;
        }
        return null;
    }

    /** 下一个可用的 uid（从 1 开始，保证稳定不复用）。 */
    public int nextUid() {
        int max = 0;
        for (CustomTab c : customList) max = Math.max(max, c.uid);
        return max + 1;
    }

    /** 旧配置迁移：sources（源 id 列表）→ customList。 */
    public void migrateSources() {
        if (!customList.isEmpty() || sources.isEmpty()) return;
        int uid = 1;
        for (String id : sources) {
            Sources.Source s = Sources.byId(id);
            if (s == null) continue;
            customList.add(new CustomTab(uid++, id, "", ""));
        }
        sources.clear();
    }

    public boolean isCardOff(String tabKey, int typeId) {
        Set<String> s = cardsOff.get(tabKey);
        return s != null && s.contains(String.valueOf(typeId));
    }

    /** 按 tab 类型字符串（如 "comprehensive"）判断某个卡片是否被停用。 */
    public boolean isCardOffByType(String tabType, int typeId) {
        if (tabType == null) return false;
        Set<String> s = cardsOff.get("T:" + tabType);
        return s != null && s.contains(String.valueOf(typeId));
    }

    public static String typeKey(String tabType) {
        return "T:" + tabType;
    }

    public String nameOf(String tabKey, String def) {
        String n = tabNames.get(tabKey);
        return n == null || n.isEmpty() ? def : n;
    }

    /**
     * 与内置引擎同名的标签（中英文都算）。官方 tab 的默认名字本来就来自引擎
     * （“百度搜索”“谷歌搜索”…），所以 tabNames 里存着这些值，只可能是
     * 早先测试改名留下的残留。
     */
    private static final List<String> ENGINE_NAMES = java.util.Arrays.asList(
            "百度", "百度搜索", "谷歌", "谷歌搜索", "必应", "必应搜索",
            "搜狗", "搜狗搜索", "头条", "头条搜索", "抖音", "抖音搜索",
            "夸克", "夸克搜索", "360搜索", "神马搜索", "DuckDuckGo",
            "baidu", "google", "bing", "bing_intl", "sogou", "duckduckgo",
            "toutiao", "douyin", "quark", "webpage", "comprehensive");

    /** 清理规则版本：改一次规则就把这个数 +1，老用户会再清一遍 */
    private static final int CLEAN_VERSION = 2;

    /**
     * 清理旧版本遗留的重命名。
     * <p>
     * v1.4.0 之前改名一直没真正生效（名字每次搜索都被 {@code fr.a.a()} 覆盖回去），
     * 用户在测试时输入过的名字却老老实实存进了 tabNames。等改名修好，这些残留立刻“复活”，
     * 表现就是“第一个 tab 默认叫 baidu / 百度”。
     * 这里把“和内置引擎同名”的残留丢掉，官方 tab 恢复成引擎自带的名字。
     * 自定义 tab（typeId ≥ 9000）不动——那是用户自己起的名字。
     */
    private void dropStaleNames() {
        java.util.Iterator<Map.Entry<String, String>> it = tabNames.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, String> e = it.next();
            int tid = typeIdOfKey(e.getKey());
            if (tid <= 0 || tid >= 9000) continue;
            String v = e.getValue() == null ? "" : e.getValue().trim();
            if (v.isEmpty()) {
                it.remove();
                continue;
            }
            for (String bad : ENGINE_NAMES) {
                if (bad.equalsIgnoreCase(v)) {
                    it.remove();
                    break;
                }
            }
        }
    }

    /**
     * 内置源的**旧**模板。用户早期建 tab 时这些值被写进了 tabUrls / CustomTab.url，
     * 后来我们改了模板（维基换移动版、推特换 x.com），他那边存的还是旧的，改不动。
     * 这里做一次性升级：只要存的值和旧模板一模一样（说明他没手动改过），就删掉，
     * 让 tab 回落到 Sources 里的新模板。
     */
    private static final String[][] STALE_TEMPLATES = {
            {"wikipedia", "https://zh.wikipedia.org/wiki/Special:Search?search=%s"},
            {"twitter", "https://twitter.com/search?q=%s"},
    };

    /** 模板升级版本号，改一次 +1 */
    private static final int TEMPLATE_VERSION = 1;

    private void upgradeTemplates() {
        for (CustomTab ct : customList) {
            int tid = 9000 + ct.uid;
            String k = key(tid, "webpage");
            String stored = tabUrls.get(k);
            for (String[] pair : STALE_TEMPLATES) {
                if (!pair[0].equals(ct.srcId)) continue;
                if (pair[1].equals(stored)) tabUrls.remove(k);
                if (pair[1].equals(ct.url)) ct.url = "";
            }
        }
    }

    private static int typeIdOfKey(String k) {
        if (k == null) return -1;
        int bar = k.indexOf('|');
        try {
            return Integer.parseInt(bar > 0 ? k.substring(0, bar) : k);
        } catch (Throwable t) {
            return -1;
        }
    }

    // ------------------------------------------------------------------

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("blockShortVideo", blockShortVideo);
            o.put("tabCustomize", tabCustomize);
            o.put("customTabs", customTabs);
            o.put("externalLinks", externalLinks);
            o.put("webEngine", webEngine);
            o.put("engineId", engineId);
            o.put("engineCustom", engineCustom);
            o.put("settingsEntry", settingsEntry);
            o.put("webPageBgFade", webPageBgFade);
            o.put("keepPageOnError", keepPageOnError);
            o.put("keepInCard", keepInCard);
            o.put("verboseLog", verboseLog);
            o.put("errorHint", errorHint);
            JSONArray a = new JSONArray();
            for (String s : order) a.put(s);
            o.put("order", a);
            JSONArray d = new JSONArray();
            for (String s : disabled) d.put(s);
            o.put("disabled", d);
            JSONArray s = new JSONArray();
            for (String x : sources) s.put(x);
            o.put("sources", s);
            JSONArray cl = new JSONArray();
            for (CustomTab c : customList) {
                JSONObject co = new JSONObject();
                co.put("uid", c.uid);
                co.put("src", c.srcId);
                co.put("name", c.name);
                co.put("url", c.url);
                cl.put(co);
            }
            o.put("customList", cl);
            JSONObject names = new JSONObject();
            for (Map.Entry<String, String> e : tabNames.entrySet()) names.put(e.getKey(), e.getValue());
            o.put("tabNames", names);
            JSONObject urls = new JSONObject();
            for (Map.Entry<String, String> e : sourceUrls.entrySet()) urls.put(e.getKey(), e.getValue());
            o.put("sourceUrls", urls);
            JSONObject tabUrls = new JSONObject();
            for (Map.Entry<String, String> e : this.tabUrls.entrySet()) tabUrls.put(e.getKey(), e.getValue());
            o.put("tabUrls", tabUrls);
            JSONObject cards = new JSONObject();
            for (Map.Entry<String, Set<String>> e : cardsOff.entrySet()) {
                JSONArray arr = new JSONArray();
                for (String v : e.getValue()) arr.put(v);
                cards.put(e.getKey(), arr);
            }
            o.put("cardsOff", cards);
            o.put("namesCleanVersion", namesCleanVersion);
            o.put("templateVersion", templateVersion);
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    public static Config fromJson(String json) {
        Config c = new Config();
        if (json == null || json.isEmpty()) return c;
        try {
            JSONObject o = new JSONObject(json);
            c.blockShortVideo = o.optBoolean("blockShortVideo", true);
            c.tabCustomize = o.optBoolean("tabCustomize", true);
            c.customTabs = o.optBoolean("customTabs", true);
            c.externalLinks = o.optBoolean("externalLinks", true);
            c.webEngine = o.optBoolean("webEngine", false);
            c.engineId = o.optString("engineId", "google");
            c.engineCustom = o.optString("engineCustom", "");
            c.settingsEntry = o.optBoolean("settingsEntry", true);
            c.webPageBgFade = o.optBoolean("webPageBgFade", false);
            c.keepPageOnError = o.optBoolean("keepPageOnError", true);
            c.keepInCard = o.optBoolean("keepInCard", true);
            c.verboseLog = o.optBoolean("verboseLog", false);
            c.errorHint = o.optBoolean("errorHint", true);
            JSONArray a = o.optJSONArray("order");
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    String s = a.optString(i, "");
                    if (!s.isEmpty()) c.order.add(s);
                }
            }
            JSONArray d = o.optJSONArray("disabled");
            if (d != null) {
                for (int i = 0; i < d.length(); i++) {
                    String s = d.optString(i, "");
                    if (!s.isEmpty()) c.disabled.add(s);
                }
            }
            JSONArray s = o.optJSONArray("sources");
            if (s != null) {
                for (int i = 0; i < s.length(); i++) {
                    String x = s.optString(i, "");
                    if (!x.isEmpty()) c.sources.add(x);
                }
            }
            JSONArray cl = o.optJSONArray("customList");
            if (cl != null) {
                for (int i = 0; i < cl.length(); i++) {
                    JSONObject co = cl.optJSONObject(i);
                    if (co == null) continue;
                    c.customList.add(new CustomTab(
                            co.optInt("uid", i + 1),
                            co.optString("src", ""),
                            co.optString("name", ""),
                            co.optString("url", "")));
                }
            }
            c.migrateSources();
            JSONObject names = o.optJSONObject("tabNames");
            if (names != null) {
                for (java.util.Iterator<String> it = names.keys(); it.hasNext(); ) {
                    String k = it.next();
                    c.tabNames.put(k, names.optString(k, ""));
                }
            }
            // 清掉 v1.4.0 及更早留下的“和引擎同名”的改名残留（按版本号只跑一次）。
            // 之后用户就算真的想把 tab 叫“百度”，也不会再被清掉。
            c.namesCleanVersion = o.optInt("namesCleanVersion", 0);
            if (c.namesCleanVersion < CLEAN_VERSION) {
                c.dropStaleNames();
                c.namesCleanVersion = CLEAN_VERSION;
            }
            JSONObject urls = o.optJSONObject("sourceUrls");
            if (urls != null) {
                for (java.util.Iterator<String> it = urls.keys(); it.hasNext(); ) {
                    String k = it.next();
                    c.sourceUrls.put(k, urls.optString(k, ""));
                }
            }
            JSONObject tabUrls = o.optJSONObject("tabUrls");
            if (tabUrls != null) {
                for (java.util.Iterator<String> it = tabUrls.keys(); it.hasNext(); ) {
                    String k = it.next();
                    c.tabUrls.put(k, tabUrls.optString(k, ""));
                }
            }
            JSONObject cards = o.optJSONObject("cardsOff");
            if (cards != null) {
                for (java.util.Iterator<String> it = cards.keys(); it.hasNext(); ) {
                    String k = it.next();
                    JSONArray arr = cards.optJSONArray(k);
                    Set<String> set = new LinkedHashSet<>();
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            String v = arr.optString(i, "");
                            if (!v.isEmpty()) set.add(v);
                        }
                    }
                    c.cardsOff.put(k, set);
                }
            }
            // 内置源模板升级：把“原样存着旧模板”的 tab 放回新模板（按版本号只跑一次）
            c.templateVersion = o.optInt("templateVersion", 0);
            if (c.templateVersion < TEMPLATE_VERSION) {
                c.upgradeTemplates();
                c.templateVersion = TEMPLATE_VERSION;
            }
        } catch (Throwable ignored) {
        }
        return c;
    }
}
