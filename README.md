# 全局搜索增强（LSPosed 模块）

给 vivo「全局搜索」加一些它本来没有的能力：**不修改系统应用本体**，只在它运行时按配置改写行为。

- 目标应用：`com.vivo.globalsearch`（全局搜索 **8.90.71.4** / **8.90.69.4** / **8.90.67.0**，运行时自动识别）
- 模块包名：`com.vivokit.gsmod`
- 运行环境：Android 13+ + LSPosed（Xposed API 82+）
- 语言：Java（AGP 8.5.2 / compileSdk 34 / minSdk 26）
- 已测试机型：**vivo X200 Pro mini**

> 混淆类名与 hook 点的说明见 [docs/HOOKS.md](docs/HOOKS.md)。
> 完整使用说明见 [docs/使用说明.md](docs/使用说明.md)。

---

## 版本与适配

| 模块版本 | 适配的全局搜索版本 | 主要内容 |
|---|---|---|
| **v1.9.0**（当前） | **8.90.71.4**、8.90.69.4、8.90.67.0 | 去掉版本候选表，改为启动时扫描 dex **按结构特征自动发现类**，不再写死混淆名 |
| v1.8.0 | 8.90.71.4、8.90.69.4、8.90.67.0 | 新增 8.90.71.4 适配（补候选名） |
| v1.7.0 | 8.90.69.4、8.90.67.0 | 新增 8.90.69.4 适配（改为按方法签名识别类） |
| v1.6.0 | 8.90.67.0 | 网页卡片空白最终修复、界面重做 |

- v1.7.0 在 **vivo X200 Pro mini** 上、全局搜索 **8.90.69.4** 实测通过；v1.8.0 在 8.90.71.4 上通过。
- v1.9.0 起不依赖混淆类名，正常应该可以直接兼容后续小版本；但混淆字段名和业务逻辑变化仍需适配。

---

## 功能

### 搜索页

| 功能 | 说明 |
|---|---|
| 屏蔽综合页网页卡片 | 综合页最下面那张「以下内容由抖音搜索提供」的卡片不再出现 |
| 网页卡片换搜索引擎 | 综合页那张网页卡片（含点开后跳浏览器）用你选的引擎；网页 Tab、历史搜索不受影响 |

### Tab

| 功能 | 说明 |
|---|---|
| 排序 / 停用 / 启用 | 上区「已启用」可 `↑` `↓` 排序，下区「已停用」不参与排序 |
| 改名 | 任意 Tab 可改显示名，随时可恢复默认 |
| 新增自定义 Tab | 自己起名字 + 自己填网址，一个 Tab 对应一个源，数量不限 |
| 卡片开关 | 官方 Tab 可勾选显示哪些卡片 |

### 网页卡片

| 功能 | 说明 |
|---|---|
| 点结果留在卡片里 | 在卡片内点一条搜索结果，直接在卡片内打开，不再被 vivo 浏览器顶掉 |
| 外链走系统默认浏览器 | 不再强制用 vivo 浏览器打开外链 |
| 不让官方换成「网络异常」 | 官方有时在渲染完成后把正常页面清空并替换成错误页，此开关阻止该行为 |
| 加载失败时显示原因 | 真打不开时在卡片里写出错误码和常见原因，而不是留一块空白 |
| 滚动背景不变暗 | 网页 Tab 上下滑动时背景不再逐渐加深 |

### 其他

- 设置入口内嵌到「全局搜索 → 设置」页
- 详细的运行日志（可在模块内查看、一键复制）
- 所有功能都是开关，关掉即恢复官方行为

---

## 安装

1. 手机已 Root 并装好 **LSPosed**（Zygisk / Riru 版本均可）
2. 到本仓库 **Releases** 页下载最新 APK 并安装（或自行编译，见下文）
3. 打开 LSPosed → 模块 → 勾选「全局搜索增强」→ **作用域勾选「全局搜索」**
4. 强制停止一次「全局搜索」，再打开
5. 进入模块，按需调整设置；**每次改完点「立即生效」**

> 模块本身不写入全局搜索的任何数据。停用模块或卸载后，强停一次全局搜索即完全恢复原样。

---

## 编译

需要 JDK 17 与 Android SDK（compileSdk 34）。

```bash
# 1. 配好 SDK 路径
echo "sdk.dir=/path/to/Android/Sdk" > local.properties

# 2. 配签名（可选；不配则产出未签名的 release 包）
cat > keystore.properties <<'EOF'
storeFile=keystore.jks
storePassword=你的密码
keyAlias=你的别名
keyPassword=你的密码
EOF

# 3. 构建
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

`keystore.jks` 与 `keystore.properties` 都已在 `.gitignore` 中，不会进仓库。

---

## 项目结构

```
app/src/main/
├── assets/xposed_init              # 入口类声明
├── java/com/vivokit/gsmod/
│   ├── ModuleEntry.java            # IXposedHookLoadPackage 入口
│   ├── Hooks.java                  # 全部 hook（核心）
│   ├── Config.java                 # 配置模型 + JSON 序列化 + 迁移
│   ├── HookPrefs.java              # 注入进程侧读配置（XSharedPreferences / Provider）
│   ├── Prefs.java                  # 模块侧存取
│   ├── Sources.java                # 内置搜索源模板
│   ├── MainActivity.java           # 设置界面
│   ├── TabAdapter.java             # Tab 列表行模型
│   ├── ConfigProvider.java         # 给注入进程读配置的 ContentProvider
│   ├── TabReportReceiver.java      # 接收注入进程上报的真实 Tab 列表
│   └── LogReceiver.java            # 接收注入进程回传的日志
└── res/                            # 布局与样式

app/libs/target-stub.jar            # 目标应用接口的编译期桩（compileOnly，不进 APK）
stubs/vo/g.java                     # 上面那个 jar 的源码，换版本时按需重编
```

---

## 已知限制

网页卡片的本质是「用一个 WebView 打开一个网址」。站点愿不愿意在**未登录 + 内嵌 WebView**的情况下给内容，是站点自己的策略：

| 源 | 能否用 | 说明 |
|---|---|---|
| 谷歌 / 必应国际版 / GitHub / DuckDuckGo | ✅ | 纯搜索引擎，不要求登录 |
| 维基百科 | ⚠️ 需代理 | 国内直连不通 |
| 谷歌地图 | ⚠️ | 需代理，会提示装 App |
| 推特 / X | ⚠️ 需登录 | 未登录会停在登录引导页 |
| 小红书 / 知乎 / Spotify | ⚠️ 需登录 | 未登录只有登录墙 |
| 高德地图 | ⚠️ | 网页版功能受限 |

另外：如果手机挂着代理且代理做了 TLS 中间人，WebView 会因证书校验失败而报错，
模块的「不让官方换成网络异常」会放行这类证书错误（等于对该页面放弃校验），
**在公共 Wi-Fi 下建议关掉这个开关**。

---

## 免责声明

- 仅供学习与个人使用，请自行承担使用风险。
- 不修改、不重打包任何系统应用；不收集、不上传任何数据。
- 与 vivo / LSPosed 官方无关。
- 目标应用升级后混淆名可能变化，hook 点需要重新定位（见 `docs/HOOKS.md`）。

## 许可证

[MIT](LICENSE)
