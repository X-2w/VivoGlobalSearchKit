package com.vivokit.gsmod;

/** tab 行数据模型（UI 已改为 LinearLayout 直铺，这里只保留数据结构）。 */
public final class TabAdapter {

    public static final class Entry {
        public final String id;
        public final int typeId;
        public final String type;
        public String name;
        /** 该 tab 当前的搜索源链接（webpage 类才有） */
        public String url;

        public Entry(String id, int typeId, String type, String name) {
            this(id, typeId, type, name, "");
        }

        public Entry(String id, int typeId, String type, String name, String url) {
            this.id = id;
            this.typeId = typeId;
            this.type = type;
            this.name = name;
            this.url = url == null ? "" : url;
        }

        /** “综合”tab 不允许停用。 */
        public boolean locked() {
            return "comprehensive".equals(type);
        }

        /** 是否是我们追加的自定义源 tab。 */
        public boolean custom() {
            return typeId >= 9000 && "webpage".equals(type);
        }

        /**
         * 是否是“一个 tab 一个网页卡片”的网页类 tab。
         * SearchResultView.getAllTabs() 里这些 type 都走同一个分支：
         * inflate WebPageSearchResultView + setMBaseUrl(TabItem.url)。
         */
        public boolean webpageLike() {
            if (type == null) return false;
            switch (type) {
                case "webpage":
                case "bilibili":
                case "ai_search":
                case "deepseek":
                case "douyin_search":
                case "douyin":
                    return true;
                default:
                    return custom();
            }
        }
    }
}
