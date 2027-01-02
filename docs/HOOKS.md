# Hook 点说明（逆向记录）

目标：`com.vivo.globalsearch` **8.90.67.0 / 8.90.69.4 / 8.90.71.4**（混淆严重，下面的类名/字段名是这三个版本的实际名字）。
换版本后大概率全部失效，需要按本文末尾的「重新定位」步骤重找。

> 本文只记录**必要**的事实，方便以后维护。请勿用于其他用途。

## 0.5 v1.9.0 起：不再写死混淆名（自动发现）

启动时 `Discovery.resolve()` 会解析目标 APK 的 dex（`DexIndex.java`，只读表头/类型/字段/方法引用表，
不解析字节码、不加载类），按结构特征定位：

| 入口 | 结构指纹 |
|---|---|
| WebViewClient | 父类 `com.vivo.v5.webkit.WebViewClient` + 有 `WebPageWebView` 类型字段 |
| Tab 提供者 | `SearchResultView` 的字段类型，带 `(Context) → CopyOnWriteArrayList` 方法 |
| 搜索开始方法 | `SearchResultView` 上 `(SearchInfoItem, boolean) → void` |
| 结果列表适配器 | 有 `getView(int,View,ViewGroup)View` + `(int,ArrayList,String,int,String)V` |
| 综合页网页区块 adapter | `result_page.adapter` 包下 + `getCount()` + `WebPageWebView` 字段 |
| 打开浏览器出口 | `business_common.utils` 包下 + `(Context,String,String,int,String,ChannelScene)V` |
| 设置页基类 | `androidx.preference` 里持有 `PreferenceScreen` 字段的 = PreferenceManager；持有它且父类是 Fragment 的 = 基类；基类唯一的抽象无参 void 方法 = 构建方法；子类即设置页 |
| 点击监听 | `Preference` 里类型为接口、且接口有 `(Preference)Z` 方法的字段 |
| 当前引擎 | 直接读 SharedPreferences `search_preference` / `web_engine`（默认 `0x38a`） |

下面的「三个版本对照」表仅作历史记录，v1.9.0 的代码已经不再引用这些名字。

## 0. 三个版本的类名对照（v1.7.0 ~ v1.8.0 用，v1.9.0 起已移除）

| 用途 | 8.90.67.0 | 8.90.69.4 | 8.90.71.4 |
|---|---|---|---|
| Tab 配置中心 | `fr.a` | `gr.a` | `hr.a` |
| WebViewClient | `gq.e` | `hq.e` | `iq.e` |
| 结果列表适配器 | `qt.c` | `qt.c` | `rt.c` |
| 点开浏览器出口 | `utils.i0.F(...)` | `utils.j0.G(...)` | `utils.h0.G(...)` |
| 综合页网页区块 adapter | `adapter.k6` | `adapter.j6` | `adapter.k6` |
| 搜索开始（改 tab 名） | `SearchResultView.I(SearchInfoItem, boolean)` | `SearchResultView.K(...)` | `SearchResultView.K(...)` |
| 取当前引擎 | `jm.c.a(kp.h).A()` | `st.i.o().A()` | `tt.j.o().A()` |
| SearchViewCallback | `bq.g` | `cq.g` | `dq.g` |
| WebChangedListener | `kq.a` | `lq.a` | `mq.a` |
| 设置页构建方法 | `settingpage.view.g1/h0` 的 `j()` | `settingpage.view.q0`、`ej.*`、`eu.b` 的 `k()` | `settingpage.view.r0`、`dj.*`、`fu.c` 的 `k()` |
| Preference 点击监听 | `androidx.preference.x.c()` | `androidx.preference.x.d()` | `androidx.preference.x.f()` |
| 资源 id `v_mask` | `0x7f0a0679` | `0x7f0a067c` | `0x7f0a0680`（已改为现查） |

> ⚠️ 同名不同类的坑三版都有：比如 69.4 里 `fr.a` 是热搜类、`gq.e` 是 RecyclerView 适配器、
> `k6` 是微博热搜项；71.4 里 `gr.a` 是热搜类、`hq.e` 是 RecyclerView 适配器、`j6` 是别的适配器。
> 只按名字找类会挂错地方，必须用 `findClassWith(..., 方法名, 参数类型...)` 连方法签名一起校验
> （见 `Hooks.java` 里的 `findClassWith` / `hookOnAny`）。
> `v_mask` 这类资源 id 也别写死，用 `getIdentifier("v_mask", "id", pkg)` 现查。
> `OnPreferenceClickListener` 的方法名（c/d/f）也不写死，按「一个参数、返回 boolean」认。

---

## 1. 类与字段对照（以 8.90.67.0 名为准）

| 混淆名 | 真实作用 | 关键成员 |
|---|---|---|
| `fr.a` | Tab 配置中心（无状态工具类） | `b(Context)` → `CopyOnWriteArrayList<TabItem>`；`a(Context)` → 引擎名；`d(Context, String)` → 按 **type 字符串**判断列表里有没有该类型 |
| `TabItem` | 一个 Tab | 8 参构造 `(name, nameEn, type, typeId, displayTemplate, url, tabTriggerType, monitorFileUrl)`；`getTabName(boolean)` 优先取 `nameEn` |
| `SearchResultView` | 搜索结果页容器 | `I()` 组装 Tab 列表；字段 `I:ArrayList`（TabItem）、`f0:List`（Triple）、`A:VTabLayout`、`t:String`（关键词） |
| `WebPageSearchResultView` | 一个网页 Tab 的视图 | `B` = `net_search_web_content`（装 WebView 的 FrameLayout）、`E` = `web_place_holder_view`（占位层）、`F` = `ll_error`（错误页）、`D` = WebPageWebView、`C` = 进度条、`W` = 已完成标志、`q0` = 显示动画的 AnimatorSet；方法 `f0()` 重置为加载态、`w()` 正常显示、`t()` / `v()` 藏内容显示错误页、`Y()` 按 `W` 切占位层 |
| `WebPageWebView` | WebView 封装 | `B`=searchUrl、`C`=typeId、`D`=type、`E`=url 模板、`F`=引擎号、`M`=responseState、`q1`=“落地 URL 与 searchUrl 完全相等”标志；`a(kw, scene)` 拼搜索地址；`f(int)` 真正 loadUrl；`b(url)` 开外部浏览器 |
| `gq.e` | WebViewClient | `onPageStarted` / `onPageFinished` / `onPageCommitVisible` / `onReceivedError` / `onReceivedSslError` / `onReceivedHttpError` / `shouldOverrideUrlLoading` / `shouldInterceptRequest`；字段 `a` = WebPageWebView |
| `i0.F(...)` | 打开外部浏览器的唯一出口 | 参数 `(Context, url, keyword, engine, extra, ChannelScene)`；url 为空时写死 `https://m.baidu.com/s?from=%1$s&tn=ins&word=%2$s` |
| `utils.l.b(ctx, kw, engine, scene)` | 按引擎号拼搜索地址 | `0x385` 百度、`0x388` 搜狗、`0x389` 头条、`0x38a` 抖音、`0x38b` 哔哩哔哩；**default 分支格式串占位符与参数数量不匹配，会抛 `MissingFormatArgumentException`** |
| `k6` | 综合页的网页卡片 adapter | `M0(Context)` 里 `WebPageWebView.c(..., Integer(1), "comprehensive", "")` |

`WebPageWebView.c(ctx, cb, adapter, Integer typeId, String type, String url)` 会写：
`C=typeId`、`D=type`、`E=url`，并按 typeId 决定 `F`：
`2→st.i.t()`、`1→st.i.A()`、`7→0x38a`、`9→0x38b`、`10→0x38c`。

---

## 2. 自定义 Tab 怎么加

必须用官方类型字符串 **`"webpage"`**，`typeId` 用 `9000 + uid` 自己编号。
`SearchResultView.getAllTabs()` 里是 `switch (getType().hashCode())`，未知 type 会走兜底分支，
只有 `webpage / bilibili / ai_search / deepseek / whole_network / comprehensive / local / douyin_search / douyin` 有已知分支。

`WebPageWebView.a(kw, scene)` 的规则：

```java
if (F == 0x38c) return String.format(E, kw);   // 只有引擎号 0x38c 才用 TabItem.url
else            return l.b(ctx, kw, F, scene); // 否则按引擎号走内置模板
```

所以自定义 Tab 要么让 `F` 为 0x38c，要么直接 hook `a()` 返回自己拼的地址（本项目选择后者，覆盖更全）。

---

## 3. 踩过的坑（都踩过，别再踩）

### 3.1 `onPageStarted` / `onPageFinished` 的 URL 判断

```java
// gq.e.onPageStarted
if (TextUtils.equals(webView.getSearchUrl(), url)) {
    webView.setResponseState("0");
    super.onPageStarted(webView, url, favicon);
    webView.q1 = true;
}
return;                       // 不相等 → 整段跳过，super 都不调

// gq.e.onPageFinished
boolean prefix = url.startsWith(webView.getSearchUrl());
if (prefix && !webView.q1) listener.w();   // 显示网页
else if (webView.C == 10) listener.w();    // 10 是 vivo 自带的“自定义网址”类型
```

自定义 Tab 的 `typeId` 是 `9000+`，永远不等于 `10`。所以只要落地 URL 变了
（维基去掉 `m.`、X 跳 `/i/jf/onboarding`、局域网地址多了路径），`w()` 就**永远不会被调用**。

### 3.2 `w()` 不被调用时，页面是「0x0」

`f0()` 把容器 `B` 设成 `GONE` + `alpha 0`。`B` 是 `GONE` 时里面的 WebView 量出来是 **0×0**，
所以不是“加载失败”，是根本没布局。日志实测：

```
B=GONE/0.0  D=VISIBLE/1.0(0x0)      ← 加载完成，但 0x0
B=VISIBLE/1.0 D=VISIBLE/1.0(1094x2099)  ← 把 B 设回可见，立刻正常
```

结论：**不要等官方的动画**，直接把终态设死（`B` 可见 + alpha 1、`E` GONE、`v_mask` 跟随 `ll_error`）。
本项目在 `onPageCommitVisible`（首帧，比 `onPageFinished` 早）和 `onPageFinished` 各做一次。

### 3.3 `SearchResultView.I()` 的下标 bug

```java
if (fr.a.d(ctx, "webpage")) {     // 按 type 字符串判断
    int idx = l(2);               // 按 typeId 找位置，找不到 return 0
    mTabs.set(idx, new Triple(引擎名, ...));
}
```

网页 Tab 被停用时 `l(2)` 返回 0 → 引擎名被写到第 0 个 Tab（综合）上，
表现就是「哪个 Tab 排第一就被叫 baidu」。修法：hook `fr.a.d`，在
`I()` 执行期间、列表里找不到 `typeId == 2` 时直接返回 `false`。

### 3.4 `i0.F` 写死 m.baidu.com

`i0.F` 在 url 为空时用固定模板 `https://m.baidu.com/s?from=%1$s&tn=ins&word=%2$s`，
引擎号只进 `from=` 参数，主体永远是百度。而且它会**优先走 vivo 浏览器的 lightweb SDK**
（`LightWebConfig.getContext()`），那条路**不经过 `startActivity`**，所以 hook `startActivity` 没用。
要改只能 hook `i0.F` 本身。

### 3.5 其他

- `shouldInterceptRequest` 只对 `wap.sogou.com` / `m.sogou.com` 的 `ajax_search.jsp` 拼分页参数，
  **没有域名黑名单**（排查“是不是模块屏蔽了谷歌”时别在这浪费时间）。
- `shouldOverrideUrlLoading` 里非 http/https 协议会被当成外链交给 `webView.b(url)`，
  高德这类 H5 会 `location.href = "androidamap://..."`，于是整个卡片被 App 顶掉 —— 必须显式拦掉非 http 协议。
- `WebPageSearchResultView.N(String)`（`onPageCommitVisible` 回调）是空方法。
- `XposedHelpers.findAndHookMethod` 的可变参数**不能**直接塞 `Class[]`，必须逐个写死参数类型，
  否则抛 `ClassNotFoundError: parameter type must either be specified as Class or String`。

---

## 4. 换版本后怎么重新定位

1. 反编译（`apktool d -r` 只解 smali，或 dex2jar + CFR）：
   ```bash
   apktool d -r -o smali_out base.apk
   ```
2. 用字符串定位：
   - `"https://m.baidu.com/s?from=%1$s&tn=ins"` → `i0.F`
   - `"comprehensive"` / `"webpage"` / `"deepseek"` → `TabItem` 相关逻辑
   - `"网络异常"` / `"无法展示在线结果"` → 错误页与替换逻辑
   - `0x38c` / `0x385` 常量 → 引擎号分发
3. 找到类后，用 `aapt2 dump resources` 对照资源 id：
   `net_search_web_content`、`web_place_holder_view`、`ll_error`、`v_mask`
4. 更新 `Hooks.java` 里的类名字符串与字段名，重新编译验证。
5. 如果目标应用的 `vo.g`（Tab 结果视图接口）方法签名也变了，按新签名改
   `stubs/vo/g.java`，重新打成 jar：
   ```bash
   javac -source 8 -target 8 -d out/stub stubs/vo/g.java
   cd out/stub && jar cf ../../app/libs/target-stub.jar vo
   ```
   这个 jar 是 `compileOnly`，只用于编译期过检查，运行时用的是目标应用里的真接口，
   **不会被打进 APK**。

---

## 5. 调试建议

- 打开「记录详细运行日志」会明显拖慢加载，只在排查时开。
- 关键日志：
  ```
  a() owner=<typeId> tpl -> <url>           模块拼出来的地址
  setSearchUrl owner=<typeId> <url>         写进 WebView 的地址
  loadUrl owner=<typeId> <url>              真正发起加载
  onPageStarted / onPageFinished            有没有回调
  webView error code=… / sslError …         失败原因
  card shown: B=… E=… err=… D=…(WxH)        卡片最终状态
  ```
- `D` 的宽高是关键：`0x0` 说明容器被藏了，不是网络问题。
