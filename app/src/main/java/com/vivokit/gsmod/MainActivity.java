package com.vivokit.gsmod;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

public class MainActivity extends AppCompatActivity {

    private Config cfg;

    private LinearLayout switchBox;
    private LinearLayout tabBox;

    /** 展示顺序 = 生效顺序 */
    private final List<TabAdapter.Entry> allTabs = new ArrayList<>();
    private final LinkedHashSet<String> disabledIds = new LinkedHashSet<>();

    private String lastTabsJson;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        cfg = Prefs.load(this);

        switchBox = findViewById(R.id.switchBox);
        tabBox = findViewById(R.id.tabBox);

        TextView ver = findViewById(R.id.tvVersion);
        ver.setText("v" + BuildConfig.VERSION_NAME + "　·　自动识别全局搜索（8.90.67.0 / 8.90.69.4 / 8.90.71.4）");

        TextView footer = findViewById(R.id.tvFooter);
        footer.setText("这个模块不改系统应用本体：\n"
                + "· 只在你打开全局搜索时，按上面的设置改写它的行为\n"
                + "· 设置全部存在本 App 里，不写全局搜索的任何数据\n"
                + "· 关掉开关 / 停用模块 / 卸载后强停一次全局搜索，就完全恢复原样");

        buildSwitches();
        buildTabs();

        findViewById(R.id.btnApply).setOnClickListener(v -> applyAndRestart());
        findViewById(R.id.btnLog).setOnClickListener(v -> showLog());
    }

    /** 运行日志：注入进程通过广播回传，这里直接展示，可一键复制发给开发者。 */
    private void showLog() {
        String text = Prefs.loadLog(this);
        if (text == null || text.trim().isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("还没有日志")
                    .setMessage("日志来自全局搜索进程。请先：\n\n"
                            + "1. 确认模块在 LSPosed 里已启用、作用域勾选了「全局搜索」\n"
                            + "2. 打开全局搜索，切到你要排查的那个网页卡片，让它加载一次\n"
                            + "3. 回到这里再看\n\n"
                            + "如果一直是空的，说明注入没生效（或全局搜索进程还没重启）。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }

        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(10);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        int pad = dp(14);
        tv.setPadding(pad, pad, pad, pad);

        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("运行日志（最近 400 行）")
                .setView(sc)
                .setPositiveButton("复制全部", (d, w) -> {
                    try {
                        android.content.ClipboardManager cm =
                                (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("vsk-log", text));
                            Toast.makeText(this, "已复制，直接粘给我就行", Toast.LENGTH_SHORT).show();
                        }
                    } catch (Throwable ignored) {
                    }
                })
                .setNeutralButton("清空", (d, w) -> {
                    Prefs.clearLog(this);
                    Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    // ================================================================
    // 开关区
    // ================================================================

    private interface OnToggle {
        void onChanged(boolean value);
    }

    private void addSwitch(String title, String summary, boolean value, OnToggle cb) {
        View row = LayoutInflater.from(this).inflate(R.layout.item_switch, switchBox, false);
        ((TextView) row.findViewById(R.id.tvTitle)).setText(title);
        ((TextView) row.findViewById(R.id.tvSummary)).setText(summary);
        SwitchCompat sw = row.findViewById(R.id.sw);
        sw.setChecked(value);
        row.setOnClickListener(v -> {
            sw.setChecked(!sw.isChecked());
            cb.onChanged(sw.isChecked());
            save();
        });
        switchBox.addView(row);
    }

    private void buildSwitches() {
        switchBox.removeAllViews();

        // ---------- 常用 ----------
        addGroup("常用");

        addSwitch("屏蔽综合页的网页卡片",
                "综合页最下面那张「以下内容由抖音搜索提供」的卡片不再出现",
                cfg.blockShortVideo, v -> cfg.blockShortVideo = v);

        addSwitch("允许调整 Tab（排序 / 停用 / 自定义）",
                "关掉后 Tab 恢复官方原样；你的配置会保留，重新打开即可继续用",
                cfg.tabCustomize, v -> {
            cfg.tabCustomize = v;
            buildTabs();
        });

        addSwitch("点搜索结果时留在卡片里",
                "在网页卡片里点一条搜索结果，直接在当前卡片内打开，不再被 vivo 浏览器顶掉",
                cfg.keepInCard, v -> cfg.keepInCard = v);

        addSwitch("外链交给系统默认浏览器",
                "不强制用 vivo 浏览器打开外部链接",
                cfg.externalLinks, v -> cfg.externalLinks = v);

        addSwitch("综合页网页卡片换搜索引擎",
                "只影响综合页那张网页卡片；网页 Tab 和历史搜索保持原样",
                cfg.webEngine, v -> {
            cfg.webEngine = v;
            buildSwitches();
        });

        if (cfg.webEngine) {
            View row = LayoutInflater.from(this).inflate(R.layout.item_switch, switchBox, false);
            ((TextView) row.findViewById(R.id.tvTitle)).setText("用哪个搜索引擎");
            ((TextView) row.findViewById(R.id.tvSummary)).setText(currentEngineLabel() + "　（点这一行更换）");
            row.findViewById(R.id.sw).setVisibility(View.INVISIBLE);
            row.setOnClickListener(v -> pickEngine());
            switchBox.addView(row);
        }

        // ---------- 网页卡片 ----------
        addGroup("网页卡片");

        addSwitch("不让官方把页面换成「网络异常」",
                "官方在渲染完成后有时会把正常页面清空并换成错误页；关掉这个开关即恢复官方行为",
                cfg.keepPageOnError, v -> cfg.keepPageOnError = v);

        addSwitch("加载失败时显示原因",
                "真打不开时在卡片里写出错误码和常见原因，而不是留一块空白",
                cfg.errorHint, v -> cfg.errorHint = v);

        addSwitch("滚动时背景渐变加深",
                "关掉后，网页 Tab 上下滑动时背景不再逐渐变暗",
                cfg.webPageBgFade, v -> cfg.webPageBgFade = v);

        // ---------- 其他 ----------
        addGroup("其他");

        addSwitch("设置入口放进全局搜索设置页",
                "在「全局搜索 → 设置」页底部增加一个「全局搜索增强」入口",
                cfg.settingsEntry, v -> cfg.settingsEntry = v);

        addSwitch("记录详细运行日志",
                "排查问题用。开着会明显拖慢网页加载，平时请关掉",
                cfg.verboseLog, v -> cfg.verboseLog = v);
    }

    /** 开关区里的小分组标题 */
    private void addGroup(String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(11);
        tv.setAlpha(0.45f);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        int pad = dp(16);
        tv.setPadding(pad, dp(14), pad, dp(6));
        switchBox.addView(tv);
    }

    private String currentEngineLabel() {
        for (int i = 0; i < Sources.ENGINE_IDS.length; i++) {
            if (Sources.ENGINE_IDS[i].equals(cfg.engineId)) return Sources.ENGINE_LABELS[i];
        }
        return Sources.ENGINE_LABELS[0];
    }

    private void pickEngine() {
        new AlertDialog.Builder(this)
                .setTitle("选择搜索引擎")
                .setSingleChoiceItems(Sources.ENGINE_LABELS, engineIndex(), (d, which) -> {
                    cfg.engineId = Sources.ENGINE_IDS[which];
                    d.dismiss();
                    if ("custom".equals(cfg.engineId)) {
                        askCustomEngine();
                    } else {
                        buildSwitches();
                        save();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private int engineIndex() {
        for (int i = 0; i < Sources.ENGINE_IDS.length; i++) {
            if (Sources.ENGINE_IDS[i].equals(cfg.engineId)) return i;
        }
        return 0;
    }

    private void askCustomEngine() {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("https://example.com/search?q=%s");
        et.setText(cfg.engineCustom);
        new AlertDialog.Builder(this)
                .setTitle("自定义搜索 URL")
                .setMessage("用 %s 代表关键词")
                .setView(et)
                .setPositiveButton("确定", (d, w) -> {
                    cfg.engineCustom = et.getText().toString().trim();
                    buildSwitches();
                    save();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ================================================================
    // Tab 管理（官方 tab + 自定义 tab 合成一个列表）
    // ================================================================

    private void buildTabs() {
        allTabs.clear();

        List<TabAdapter.Entry> reported = new ArrayList<>();
        String json = Prefs.loadTabs(this);
        if (json != null) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    reported.add(new TabAdapter.Entry(
                            o.optString("id"),
                            o.optInt("typeId", -1),
                            o.optString("type"),
                            o.optString("name"),
                            o.optString("url", "")));
                }
            } catch (Throwable ignored) {
            }
        }
        if (reported.isEmpty()) {
            reported.add(new TabAdapter.Entry(Config.key(1, "comprehensive"), 1, "comprehensive", "综合"));
            reported.add(new TabAdapter.Entry(Config.key(2, "webpage"), 2, "webpage", "网页"));
            reported.add(new TabAdapter.Entry(Config.key(4, "app"), 4, "app", "应用"));
            reported.add(new TabAdapter.Entry(Config.key(10, "deepseek"), 10, "deepseek", "DeepSeek"));
            reported.add(new TabAdapter.Entry(Config.key(7, "douyin_search"), 7, "douyin_search", "抖音搜索"));
            reported.add(new TabAdapter.Entry(Config.key(3, "whole_network"), 3, "whole_network", "更多"));
            TextView hint = findViewById(R.id.tvTabHint);
            hint.setText("还没拿到真实的 Tab 列表，下面是占位项。\n先打开一次全局搜索随便搜一下，再回到这里就会自动更新。");
            hint.setTextColor(0xFFE53935);
            hint.setAlpha(1f);
        }

        // 自定义 tab 也当成普通 tab 混进列表（数量不限）
        for (Config.CustomTab ct : cfg.customList) {
            int tid = 9000 + ct.uid;
            String key = Config.key(tid, "webpage");
            String url = cfg.tabUrls.get(key);
            if (url == null || url.isEmpty()) url = ct.templateUrl();
            reported.add(new TabAdapter.Entry(key, tid, "webpage",
                    cfg.nameOf(key, ct.displayName()), url));
        }

        // 配置里停用过、但这次没上报的 tab 也补一行，避免“消失”
        for (String k : cfg.disabled) {
            boolean exists = false;
            for (TabAdapter.Entry e : reported) {
                if (e.id.equals(k)) {
                    exists = true;
                    break;
                }
            }
            if (exists) continue;
            int bar = k.indexOf('|');
            int tid = -1;
            String type = k;
            try {
                if (bar > 0) {
                    tid = Integer.parseInt(k.substring(0, bar));
                    type = k.substring(bar + 1);
                }
            } catch (Throwable ignored) {
            }
            reported.add(new TabAdapter.Entry(k, tid, type, type));
        }

        // 按已保存顺序排；没在 order 里的排后面
        for (String id : cfg.order) {
            for (TabAdapter.Entry e : reported) {
                if (e.id.equals(id) && !contains(id)) {
                    allTabs.add(e);
                    break;
                }
            }
        }
        for (TabAdapter.Entry e : reported) {
            if (!contains(e.id)) allTabs.add(e);
        }

        disabledIds.clear();
        disabledIds.addAll(cfg.disabled);
        for (TabAdapter.Entry e : allTabs) {
            if (e.locked()) disabledIds.remove(e.id);
        }
        refreshTabList();
    }

    private boolean contains(String id) {
        for (TabAdapter.Entry x : allTabs) {
            if (x.id.equals(id)) return true;
        }
        return false;
    }

    /**
     * 两个区域：上面「已启用」（可 ↑↓ 排序），下面「已停用」（不参与排序）。
     * 停用的 tab 一律沉到下面，永远不会插在启用项中间影响排序。
     */
    private void refreshTabList() {
        if (tabBox == null) return;
        tabBox.removeAllViews();

        List<TabAdapter.Entry> enabled = new ArrayList<>();
        List<TabAdapter.Entry> disabled = new ArrayList<>();
        for (TabAdapter.Entry e : allTabs) {
            if (disabledIds.contains(e.id)) disabled.add(e);
            else enabled.add(e);
        }

        tabBox.addView(listHeader("已启用 · " + enabled.size() + " 个　（从上到下就是显示顺序）"));
        for (int i = 0; i < enabled.size(); i++) {
            tabBox.addView(buildRow(enabled.get(i), i, enabled.size(), true));
        }

        if (!disabled.isEmpty()) {
            tabBox.addView(listHeader("已停用 · " + disabled.size() + " 个　（不参与排序，点「启用」回到上面）"));
            for (TabAdapter.Entry e : disabled) {
                tabBox.addView(buildRow(e, -1, 0, false));
            }
        }

        tabBox.addView(buildAddRow());
    }

    /** 列表里的分组小标题 */
    private TextView listHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(11);
        tv.setAlpha(0.45f);
        int pad = dp(16);
        tv.setPadding(pad, dp(12), pad, dp(4));
        return tv;
    }

    /** 一行 tab：名字/副标题 + ↑↓ + 停用/启用，点名字进详情。 */
    private View buildRow(final TabAdapter.Entry e, final int pos, final int total, final boolean enabled) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_tab_row, tabBox, false);
        TextView name = v.findViewById(R.id.tvName);
        TextView type = v.findViewById(R.id.tvType);
        TextView up = v.findViewById(R.id.btnUp);
        TextView down = v.findViewById(R.id.btnDown);
        TextView toggle = v.findViewById(R.id.btnToggle);

        android.content.res.ColorStateList neutral =
                android.content.res.ColorStateList.valueOf(0x14000000);
        up.setBackgroundTintList(neutral);
        down.setBackgroundTintList(neutral);

        String shown = cfg.nameOf(e.id, e.name);
        name.setText(shown == null || shown.isEmpty() ? e.id : shown);
        name.setAlpha(enabled ? 1f : 0.45f);
        type.setText(subtitleOf(e, enabled));
        type.setAlpha(enabled ? 0.55f : 0.35f);

        if (enabled) {
            up.setAlpha(pos <= 0 ? 0.2f : 1f);
            down.setAlpha(pos >= total - 1 ? 0.2f : 1f);
            up.setOnClickListener(x -> {
                if (pos > 0) move(pos, -1);
            });
            down.setOnClickListener(x -> {
                if (pos < total - 1) move(pos, 1);
            });
        } else {
            up.setVisibility(View.INVISIBLE);
            down.setVisibility(View.INVISIBLE);
        }

        if (e.locked()) {
            toggle.setText("不可停用");
            toggle.setTextColor(0xFF9E9E9E);
            toggle.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0x0D000000));
            toggle.setOnClickListener(x -> Toast.makeText(this,
                    "“综合”tab 不能停用", Toast.LENGTH_SHORT).show());
        } else if (enabled) {
            toggle.setText("停用");
            toggle.setTextColor(0xFFE53935);
            toggle.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0x1AE53935));
            toggle.setOnClickListener(x -> {
                disabledIds.add(e.id);
                refreshTabList();
                save();
            });
        } else {
            toggle.setText("启用");
            toggle.setTextColor(0xFF2E7D32);
            toggle.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0x1A2E7D32));
            toggle.setOnClickListener(x -> {
                disabledIds.remove(e.id);
                refreshTabList();
                save();
            });
        }

        v.findViewById(R.id.rowMain).setOnClickListener(x -> openTabDetail(e));
        return v;
    }

    private View buildAddRow() {
        View add = LayoutInflater.from(this).inflate(R.layout.item_tab_row, tabBox, false);
        ((TextView) add.findViewById(R.id.tvName)).setText("＋ 新增自定义 tab");
        TextView sub = add.findViewById(R.id.tvType);
        sub.setText("自己起名字 + 自己填网址，数量不限");
        add.findViewById(R.id.btnUp).setVisibility(View.GONE);
        add.findViewById(R.id.btnDown).setVisibility(View.GONE);
        TextView plus = add.findViewById(R.id.btnToggle);
        plus.setText("＋");
        plus.setTextColor(0xFF2E7D32);
        plus.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0x1A2E7D32));
        plus.setTextSize(18);
        plus.setOnClickListener(x -> pickSource());
        add.findViewById(R.id.rowMain).setOnClickListener(x -> pickSource());
        return add;
    }

    private String subtitleOf(TabAdapter.Entry e, boolean enabled) {
        StringBuilder sb = new StringBuilder();
        if (!enabled) sb.append("已停用 · ");
        if (e.custom()) {
            sb.append("自定义网页");
            if (e.url != null && !e.url.isEmpty()) sb.append(" · ").append(shortUrl(e.url));
        } else if (e.locked()) {
            sb.append("综合结果");
        } else if (e.webpageLike()) {
            sb.append("网页卡片");
        } else {
            sb.append("官方内容");
        }
        // 让“这个 tab 被我改过名”一眼可见，方便找回并恢复默认
        if (cfg.tabNames.containsKey(e.id)) sb.append(" · 已改名");
        return sb.toString();
    }

    /** 只在「已启用」列表内交换，停用的沉在下面不参与。 */
    private void move(int pos, int delta) {
        List<TabAdapter.Entry> enabled = new ArrayList<>();
        List<TabAdapter.Entry> disabled = new ArrayList<>();
        for (TabAdapter.Entry e : allTabs) {
            if (disabledIds.contains(e.id)) disabled.add(e);
            else enabled.add(e);
        }
        int to = pos + delta;
        if (pos < 0 || to < 0 || pos >= enabled.size() || to >= enabled.size()) return;
        java.util.Collections.swap(enabled, pos, to);

        allTabs.clear();
        allTabs.addAll(enabled);
        allTabs.addAll(disabled);
        refreshTabList();
        save();
    }

    /** 保存顺序时固定「启用在前、停用在后」，避免停用项夹在中间影响下次排序。 */
    private void syncOrder() {
        List<String> en = new ArrayList<>();
        List<String> dis = new ArrayList<>();
        for (TabAdapter.Entry e : allTabs) {
            if (disabledIds.contains(e.id)) dis.add(e.id);
            else en.add(e.id);
        }
        cfg.order.clear();
        cfg.order.addAll(en);
        cfg.order.addAll(dis);
        cfg.disabled.clear();
        cfg.disabled.addAll(disabledIds);
    }

    /** 这个自定义 tab 用的源，在网页卡片里有什么限制。 */
    private String sourceNoteOf(TabAdapter.Entry e) {
        try {
            Config.CustomTab ct = cfg.customOf(e.typeId);
            if (ct == null) return "";
            Sources.Source s = Sources.byId(ct.srcId);
            if (s == null || s.note.isEmpty()) return "";
            return "\n" + s.label + "：" + s.note;
        } catch (Throwable t) {
            return "";
        }
    }

    private void openTabDetail(final TabAdapter.Entry e) {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        box.setPadding(pad, dp(8), pad, dp(8));

        TextView info = new TextView(this);
        info.setText(e.custom()
                ? ("自定义 Tab：一个网页卡片" + sourceNoteOf(e))
                : ("官方 Tab（类型：" + (e.type.isEmpty() ? "未知" : e.type) + "）"));
        info.setTextSize(11);
        info.setAlpha(0.5f);
        box.addView(info);

        // 名称
        box.addView(label("① 显示名称"));
        final android.widget.EditText etName = new android.widget.EditText(this);
        etName.setSingleLine(true);
        etName.setHint(e.name == null ? "" : e.name);
        etName.setText(cfg.tabNames.get(e.id));
        box.addView(etName);

        // 只有在“改过名”的情况下才给恢复入口，避免界面无谓变复杂
        if (cfg.tabNames.containsKey(e.id)) {
            TextView reset = miniBtn("恢复默认名称（" + (e.name == null || e.name.isEmpty() ? "默认" : e.name) + "）");
            reset.setTextColor(0xFF1976D2);
            box.addView(reset);
            reset.setOnClickListener(x -> {
                cfg.tabNames.remove(e.id);
                etName.setText("");
                Toast.makeText(this, "已恢复默认名称，点「保存」生效", Toast.LENGTH_SHORT).show();
            });
        }

        // 链接
        final android.widget.EditText etUrl;
        if (e.webpageLike()) {
            box.addView(label("② 搜索链接　（%s 就是关键词放的位置）"));
            etUrl = new android.widget.EditText(this);
            etUrl.setSingleLine(true);
            String def = cfg.tabUrls.get(e.id);
            if (def == null || def.isEmpty()) def = e.url;
            etUrl.setHint(def == null || def.isEmpty() ? "https://example.com/search?q=%s" : def);
            etUrl.setText(cfg.tabUrls.get(e.id));
            box.addView(etUrl);
            TextView eg = new TextView(this);
            eg.setText("例：https://www.google.com/search?q=%s\n留空 = 用这个 Tab 的默认链接");
            eg.setTextSize(11);
            eg.setAlpha(0.45f);
            eg.setPadding(0, dp(4), 0, dp(6));
            box.addView(eg);
        } else {
            etUrl = null;
            box.addView(label("这个 Tab 的内容由全局搜索自己提供，没有可改的链接。"));
        }

        // 卡片开关（只有官方 tab 有采集数据）
        final List<Integer> cardIds = new ArrayList<>();
        final List<android.widget.CheckBox> cardBoxes = new ArrayList<>();
        List<int[]> known = Prefs.loadCards(this, e.type);
        if (!known.isEmpty()) {
            box.addView(label("③ 这个 Tab 显示哪些卡片　（取消勾选即隐藏）"));
            int i = 0;
            for (int[] k : known) {
                int typeId = k[0];
                android.widget.CheckBox cb = new android.widget.CheckBox(this);
                cb.setText(cardLabel(typeId, i));
                cb.setChecked(!cfg.isCardOffByType(e.type, typeId));
                box.addView(cb);
                cardIds.add(typeId);
                cardBoxes.add(cb);
                i++;
            }
        }

        // 删除（仅自定义）
        final TextView del;
        if (e.custom()) {
            del = miniBtn("删除这个 tab");
            del.setTextColor(0xFFE53935);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(14);
            del.setLayoutParams(lp);
            box.addView(del);
        } else {
            del = null;
        }

        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.addView(box);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(e.name == null || e.name.isEmpty() ? e.id : e.name)
                .setView(sc)
                .setPositiveButton("保存", null)
                .setNegativeButton("关闭", null)
                .create();
        dlg.show();

        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(w -> {
            String n = etName.getText().toString().trim();
            if (n.isEmpty()) cfg.tabNames.remove(e.id);
            else cfg.tabNames.put(e.id, n);

            if (e.webpageLike() && etUrl != null) {
                String u = etUrl.getText().toString().trim();
                if (u.isEmpty()) cfg.tabUrls.remove(e.id);
                else cfg.tabUrls.put(e.id, u);
                Config.CustomTab ct = cfg.customOf(e.typeId);
                if (ct != null) {
                    ct.name = n;
                    ct.url = u;
                }
            }

            String tkey = Config.typeKey(e.type);
            java.util.Set<String> off = cfg.cardsOff.get(tkey);
            if (off == null) {
                off = new LinkedHashSet<>();
                cfg.cardsOff.put(tkey, off);
            }
            for (int i = 0; i < cardIds.size(); i++) {
                if (cardBoxes.get(i).isChecked()) off.remove(String.valueOf(cardIds.get(i)));
                else off.add(String.valueOf(cardIds.get(i)));
            }

            save();
            buildTabs();
            Toast.makeText(this, "已保存，点“立即生效”后重新加载", Toast.LENGTH_SHORT).show();
            dlg.dismiss();
        });

        if (del != null) {
            del.setOnClickListener(x -> new AlertDialog.Builder(this)
                    .setTitle("删除 " + (e.name == null ? e.id : e.name) + "？")
                    .setMessage("只删除这个自定义 tab，不影响全局搜索本体。")
                    .setPositiveButton("删除", (d2, w2) -> {
                        Config.CustomTab ct = cfg.customOf(e.typeId);
                        if (ct != null) cfg.customList.remove(ct);
                        cfg.tabNames.remove(e.id);
                        cfg.tabUrls.remove(e.id);
                        cfg.order.remove(e.id);
                        cfg.disabled.remove(e.id);
                        save();
                        dlg.dismiss();
                        buildTabs();
                    })
                    .setNegativeButton("取消", null)
                    .show());
        }
    }

    /** 卡片在设置页里的显示名：优先用注入进程采集到的卡片标题。 */
    private String cardLabel(int typeId, int index) {
        String n = Prefs.cardName(this, typeId);
        if (n != null && !n.isEmpty()) return n + "（" + typeId + "）";
        switch (typeId) {
            case 79:
                return "图文结果卡片（79）";
            case 80:
                return "列表结果卡片（80）";
            case 81:
                return "网页内容卡片 · 抖音/百度等第三方内容（81）";
            default:
                return "第 " + (index + 1) + " 个卡片（" + typeId + "）";
        }
    }

    // ================================================================
    // 新增自定义 tab
    // ================================================================

    private void pickSource() {
        final String[] labels = new String[Sources.ALL.size()];
        for (int i = 0; i < Sources.ALL.size(); i++) {
            Sources.Source s = Sources.ALL.get(i);
            // 把“这个源在网页卡片里到底行不行”直接写在选项上，
            // 免得加完才发现要登录 / 要代理。
            labels[i] = s.label + "　" + s.host + (s.note.isEmpty() ? "" : "　· " + s.note);
        }
        new AlertDialog.Builder(this)
                .setTitle("选一个源")
                .setItems(labels, (d, which) -> {
                    Sources.Source s = Sources.ALL.get(which);
                    Config.CustomTab ct = new Config.CustomTab(cfg.nextUid(), s.id, "", "");
                    cfg.customList.add(ct);
                    // 新增自定义 tab 需要这两个开关打开，否则加了也看不到
                    cfg.tabCustomize = true;
                    cfg.customTabs = true;
                    save();
                    buildSwitches();
                    buildTabs();
                    Toast.makeText(this, "已添加「" + s.label + "」，点这一行可以改名字和链接",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String shortUrl(String u) {
        if (u == null || u.isEmpty()) return "";
        String t = u.replace("https://", "").replace("http://", "");
        return t.length() <= 30 ? t : t.substring(0, 30) + "…";
    }

    private int dp(int v) {
        return (int) (getResources().getDisplayMetrics().density * v);
    }

    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setAlpha(0.6f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView miniBtn(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(13);
        t.setPadding(dp(10), dp(8), dp(10), dp(8));
        return t;
    }

    // ================================================================
    // 保存 & 生效
    // ================================================================

    private void save() {
        syncOrder();
        Prefs.save(this, cfg);
    }

    private void applyAndRestart() {
        save();
        Toast.makeText(this, "配置已保存，正在让全局搜索重新加载…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            boolean sent = false;
            try {
                Intent i = new Intent(Hooks.ACTION_RESTART);
                i.setPackage(Hooks.PKG);
                i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                sendBroadcast(i);
                sent = true;
            } catch (Throwable ignored) {
            }
            boolean ok = forceStopViaRoot();
            if (!ok) {
                try {
                    android.app.ActivityManager am =
                            (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
                    if (am != null) am.killBackgroundProcesses(Hooks.PKG);
                } catch (Throwable ignored) {
                }
            }
            final boolean success = ok || sent;
            final boolean rooted = ok;
            new Handler(Looper.getMainLooper()).post(() -> {
                if (rooted) {
                    Toast.makeText(MainActivity.this, "已强停全局搜索，重新打开即生效",
                            Toast.LENGTH_LONG).show();
                } else if (success) {
                    Toast.makeText(MainActivity.this,
                            "已通知全局搜索重新加载；若正在使用，重新打开一次即可生效",
                            Toast.LENGTH_LONG).show();
                } else {
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle("需要手动强停")
                            .setMessage("无法自动生效。\n请到系统设置 → 应用 → 全局搜索 → 强行停止，然后重新打开全局搜索。")
                            .setPositiveButton("去应用信息", (d, w) -> {
                                try {
                                    Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.parse("package:" + Hooks.PKG));
                                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                    startActivity(i);
                                } catch (Throwable ignored) {
                                }
                            })
                            .setNegativeButton("关闭", null)
                            .show();
                }
            });
        }).start();
    }

    private boolean forceStopViaRoot() {
        String[] cmds = {
                "su -c am force-stop " + Hooks.PKG,
                "su -c killall " + Hooks.PKG
        };
        for (String c : cmds) {
            try {
                Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", c});
                int code = p.waitFor();
                if (code == 0) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    @Override
    protected void onResume() {
        super.onResume();
        String now = Prefs.loadTabs(this);
        if (now != null && !now.equals(lastTabsJson)) {
            lastTabsJson = now;
            buildTabs();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        save();
    }
}
