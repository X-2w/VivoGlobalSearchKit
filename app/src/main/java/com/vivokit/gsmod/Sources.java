package com.vivokit.gsmod;

import java.util.ArrayList;
import java.util.List;

/**
 * 自定义搜索源模板 & 网页搜索引擎模板。
 * 一个 tab 对应一个源，URL 中的 %s 会被替换为 URL 编码后的关键词。
 * <p>
 * <b>关于 note 字段</b>：网页卡片本质就是“用一个 WebView 打开一个网址”。
 * 站点愿不愿意在 WebView 里给未登录用户看内容，是站点自己的策略，模块改不了。
 * 所以每个源都标一下真实情况，选之前就知道会遇到什么。
 */
public final class Sources {

    public static final class Source {
        public final String id;
        public final String label;
        public final String host;
        public final String template;
        /** 这个源在网页卡片里的真实情况（空 = 一般能正常用） */
        public final String note;

        Source(String id, String label, String host, String template, String note) {
            this.id = id;
            this.label = label;
            this.host = host;
            this.template = template;
            this.note = note == null ? "" : note;
        }

        public String build(String keyword) {
            String enc;
            try {
                enc = java.net.URLEncoder.encode(keyword, "UTF-8").replace("+", "%20");
            } catch (Throwable t) {
                enc = keyword;
            }
            try {
                return String.format(template, enc);
            } catch (Throwable t) {
                return template.replace("%s", enc);
            }
        }
    }

    public static final List<Source> ALL = new ArrayList<>();

    static {
        ALL.add(new Source("google", "谷歌", "google.com",
                "https://www.google.com/search?q=%s", "需代理"));
        ALL.add(new Source("wikipedia", "维基百科", "zh.wikipedia.org",
                // 移动版 + 直接进 index.php：原来那条 Special:Search 会先 302 一次，
                // 在 WebView 里多一跳就多一次失败机会，而且桌面版页面太重。
                "https://zh.m.wikipedia.org/w/index.php?search=%s", "需代理（国内直连不通）"));
        ALL.add(new Source("github", "GitHub", "github.com",
                "https://github.com/search?q=%s", ""));
        ALL.add(new Source("googlemaps", "谷歌地图", "google.com/maps",
                "https://www.google.com/maps/search/%s", "需代理，会提示装 App"));
        ALL.add(new Source("spotify", "Spotify", "open.spotify.com",
                "https://open.spotify.com/search/%s", "需登录 + 需代理"));
        ALL.add(new Source("twitter", "推特", "x.com",
                // twitter.com 现在会 301 到 x.com，直接写 x.com 省一次跳转
                "https://x.com/search?q=%s", "需登录 + 需代理"));
        ALL.add(new Source("bing_intl", "必应国际版", "bing.com",
                "https://www.bing.com/search?q=%s&setmkt=en-US&setlang=en", ""));
        ALL.add(new Source("amap", "高德地图", "amap.com",
                "https://uri.amap.com/search?keyword=%s", "网页版功能受限，会尝试拉起 App（已拦）"));
        ALL.add(new Source("netease", "网易云音乐", "music.163.com",
                "https://music.163.com/#/search/m/?s=%s", "搜索能看，播放需登录"));
        ALL.add(new Source("zhihu", "知乎", "zhihu.com",
                "https://www.zhihu.com/search?type=content&q=%s", "需登录（未登录是登录墙）"));
        ALL.add(new Source("xiaohongshu", "小红书", "xiaohongshu.com",
                "https://www.xiaohongshu.com/search_result?keyword=%s", "需登录（未登录只有登录墙）"));
        // 自定义网址：模板留空，由用户在 tab 详情里自己填
        ALL.add(new Source("custom_url", "自定义网址", "自己填链接", "",
                "自己填带 %s 的搜索链接"));
    }

    public static Source byId(String id) {
        for (Source s : ALL) {
            if (s.id.equals(id)) return s;
        }
        return null;
    }

    public static int indexOf(String id) {
        for (int i = 0; i < ALL.size(); i++) {
            if (ALL.get(i).id.equals(id)) return i;
        }
        return -1;
    }

    // ---------------- 网页搜索引擎（“网页搜索卡片不强制某引擎”用） ----------------

    public static final String[] ENGINE_IDS = {
            "google", "bing", "bing_intl", "baidu", "sogou", "duckduckgo", "custom"
    };
    public static final String[] ENGINE_LABELS = {
            "谷歌", "必应", "必应国际版", "百度", "搜狗", "DuckDuckGo", "自定义"
    };

    public static String engineUrl(String engineId, String keyword, String customTemplate) {
        String enc;
        try {
            enc = java.net.URLEncoder.encode(keyword, "UTF-8").replace("+", "%20");
        } catch (Throwable t) {
            enc = keyword;
        }
        String tpl;
        switch (engineId == null ? "google" : engineId) {
            case "bing":
                tpl = "https://cn.bing.com/search?q=%s";
                break;
            case "bing_intl":
                tpl = "https://www.bing.com/search?q=%s&setmkt=en-US&setlang=en";
                break;
            case "baidu":
                tpl = "https://m.baidu.com/s?word=%s";
                break;
            case "sogou":
                tpl = "https://wap.sogou.com/web/sl?keyword=%s";
                break;
            case "duckduckgo":
                tpl = "https://duckduckgo.com/?q=%s";
                break;
            case "custom":
                tpl = (customTemplate == null || customTemplate.isEmpty())
                        ? "https://www.google.com/search?q=%s" : customTemplate;
                break;
            case "google":
            default:
                tpl = "https://www.google.com/search?q=%s";
                break;
        }
        try {
            return String.format(tpl, enc);
        } catch (Throwable t) {
            return tpl.replace("%s", enc);
        }
    }
}
