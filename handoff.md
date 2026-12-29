# neo v1.0.20 维护交接

本版修复部分搜索结果和正常网站被误拦截的问题。Gecko 插件增加网页按压高亮，并减少冷启动时的首屏广告漏拦。使用 GeckoView 请同时更新主应用和插件，然后重启浏览器。

## 版本与安装

| 组件 | 版本名 | 版本码 | 安装包 |
| --- | --- | --- | --- |
| 主应用 | 1.0.20 | 21 | `neo-v1.0.20.apk` |
| Gecko 插件 | 1.0.19 | 19 | `neo-gecko-engine.apk` |

从 [v1.0.20 发布页](https://github.com/EraserCN/neo/releases/tag/v1.0.20) 获取安装包。主应用支持 Android 8.1 及以上版本。使用系统 WebView 只需安装主应用。Gecko 插件适用于 arm64-v8a 设备。

两个组件独立维护版本。主应用从 v1.0.19 增量升级到 v1.0.20，插件从 v1.0.18 增量升级到 v1.0.19。两份基线 APK 均取自 v1.0.19 发布页。生成 OTA 清单时显式指定插件版本名、版本码和本次发布的固定下载地址。

## 行为与实现入口

下表中的 Kotlin 路径从各模块的 `com.neo.browser` 包开始。

| 功能 | 本版行为 | 主要入口 |
| --- | --- | --- |
| 网页加载与过滤 | Gecko 移除内置本地代理，保留扩展、原生跟踪保护和页面过滤。系统 WebView 的内置域名过滤跳过主文档，并区分站点自身资源和第三方请求。 | `NeoApp.kt`、`engine/GeckoNetworkConfig.kt`、`browser/AdBlocker.kt`、`browser/WebViewTabSurface.kt` |
| Gecko 按压反馈 | 对链接、按钮、图片等元素应用按压样式。滚动、取消手势和长按菜单由内核处理。 | `app/src/main/assets/reader/manifest.json`、`press.css` |
| Gecko 扩展启动 | 内置 AdGuard 已安装且启用时，首批网页等待规则引擎就绪，超时后继续导航。 | `gecko/GeckoExtensionStartup.kt`、`gecko/GeckoExtensionHost.kt` |
| 链接加载 | 首次显示新标签前设置目标地址。打开新文档时，地址栏与可恢复的网页地址分别维护。 | `ui/MainActivity.kt`、`browser/BrowserTab.kt`、`browser/TabLocation.kt` |
| 地址栏与标签 | 长按菜单切换地址栏位置。标签卡片优先显示标题，缺少标题时显示域名。地址栏保留站点信息。 | `ui/BrowserToolbar.kt`、`ui/TabCardLabel.kt`、`ui/MainActivity.kt` |
| 前进与返回 | 系统返回先处理当前页的浏览历史。新链接打开的标签可退回来源标签。菜单提供标签页历史，有可前进页面时长按“前进”查看。 | `browser/TabNavigation.kt`、`ui/TabHistorySheet.kt` |
| 会话恢复 | 保存普通标签的已提交地址、顺序和选中位置。无痕页、临时扩展页及下载目标不进入恢复列表。确认“全部关闭”会清除会话。 | `browser/NavigationTargets.kt`、`browser/TabSessionSnapshot.kt`、`data/TabSessionStore.kt` |
| 书签与历史 | 分开检索书签和浏览历史，按时段清除历史时保留书签、Cookie 和登录状态。 | `ui/BookmarksHistoryActivity.kt`、`data/HistoryGroupingHelper.kt` |
| 阅读模式 | 菜单和长文提示均可进入。与 AI 总结共用长文识别，提示可分别关闭。阅读在本机处理当前文档，支持主题、字体、字号、行距和正文宽度。 | `ui/ArticleActions.kt`、`reader/ArticleSource.kt`、`reader/ReaderDialog.kt` |
| Firefox 扩展 | 根据商店条目识别已安装版本，下载完成后交给对应内核安装。Gecko 的扩展操作和弹窗绑定到当前标签。 | `ui/AmoAddon.kt`、`extensions/XpiInstaller.kt`、`gecko/GeckoExtensionHost.kt` |
| 下载与更新 | 普通文件、扩展包和更新包共用任务队列。通知和下载管理支持暂停、继续与重试。增量包校验或合成失败时可回退完整包。 | `download/DownloadEngine.kt`、`download/DownloadTransfer.kt`、`download/DownloadService.kt`、`update/OtaDownload.kt` |

### 维护注意事项

- **代理迁移**　旧版代理只凭 HTTPS 目标域名做决定，无法识别主文档、请求类型和路径。启动 Gecko 前移除旧版生成的回环代理配置，保留其他自定义项。不要将带有路径或请求类型限制的规则直接用于整站拦截。
- **首屏过滤**　内置 AdGuard 5.6.3.12 的扩展就绪通知早于过滤引擎启动。当前通过标签页操作提示从加载状态切换到正常状态来判断就绪，保留超时回退。更换内置扩展版本时复核这个信号。首次安装仍是异步操作，界面统计只包含 Gecko 原生上报的拦截。
- **按压样式**　Gecko 内置扩展在文档开始时向网页和子框架加载独立样式，阅读脚本仍仅在顶层文档运行。更新资源时同步提升内置扩展清单版本，确保旧安装可以更新。
- **首次加载**　`openNewTab` 在 `switchToTab` 前发起导航，避免首次绑定工具栏时显示主页。Gecko 的地址确认可能晚于请求发出时间。若已有网页，等待确认时保留原页。新标签和从主页发起的导航立即进入加载状态。普通请求在确认文档前不会写入可恢复会话，恢复已保存标签时则保留原地址。
- **会话写入**　同一轮界面事件只安排一次保存。后台按顺序写入，应用暂停时同步保存最新状态，旧任务不能覆盖更新后的选择或恢复已清空的会话。冷启动恢复网址和选中位置，单个标签的前进、后退栈由运行中的内核管理。
- **双内核阅读**　系统 WebView 在页面内执行提取脚本。Gecko 通过 `engine-api` 中的 `EngineArticleReader` 与内置扩展通信。脚本共用 `app/src/main/assets/reader/`，由插件构建任务同步。更新 Mozilla Readability 时保留来源和 Apache 2.0 许可。
- **兼容性**　文章识别可能跳过短文、目录和动态加载的正文。图片仅取页面已加载且允许读取的内容。扩展可用性取决于内核支持的 API，回归时需确认扩展在目标页面实际生效。

## 构建与回归

使用项目的 Gradle Wrapper、JDK 17 或兼容版本、Android SDK 35 和支持内置测试运行器的 Node.js。

```sh
./gradlew :app:assembleDebug :gecko-plugin:assembleDebug :app:testDebugUnitTest :app:testReleaseUnitTest
node --test app/src/test/js/*.js
```

正式构建使用本地签名配置。签名密钥、口令、设备日志和测试数据均留在发布环境。

```sh
./gradlew :app:assembleRelease :gecko-plugin:assembleRelease
```

| 验证项目 | 本版结果 |
| --- | --- |
| 自动化测试 | Debug 和 Release 各通过 79 项 JVM 测试，覆盖配置迁移和域名过滤。8 项 JavaScript 测试通过 |
| 网页加载 | 独立 Debug 包复现旧版误拦截，保留数据升级后，搜索结果跳转和直接访问均收到加载完成回调。旧版配置模板迁移后内核正常初始化 |
| 按压反馈 | Gecko 实机验证链接、按钮、自定义控件及图片高亮和长按菜单，普通区域、禁用按钮及滑动未误触发 |
| 首屏过滤 | 已安装内置 AdGuard 后连续两轮冷启动，各恢复 5 个本地测试页。10 次普通脚本均执行，广告脚本请求均未到达测试服务器。两轮首批导航等待约 1 秒 |
| 正式包 | 两份 APK 均通过签名及对齐检查，签名证书与上一版一致 |
| 增量更新 | 使用项目内的 `NeoPatchApplier` 分别从主应用 v1.0.19 和插件 v1.0.18 还原目标 APK，结果与对应签名完整包逐字节相同 |

## 后续发布检查

1. 分别核对两个模块的版本码，更新 `ChangelogActivity.kt`，保留历史条目。
2. 使用各组件已公开的完整包作为基线，先核对清单和公开附件的 SHA-256。未更新的组件沿用已发布的签名包。用 `tools/ota_gen.py` 生成补丁和 `update-manifest.json`。
3. 校验清单中的下载链接、大小和摘要。用客户端合成器回放补丁，检查输出能否与完整包逐字节匹配。
4. 在发布草稿中核对两份 APK、两份补丁和清单，再发布正式版本。发布后核对最新版本指向和附件摘要。

Debug 构建不会请求正式 OTA。本版验证覆盖离线补丁合成，尚未在设备上执行正式渠道的在线升级。下一轮回归可优先覆盖旧插件过渡、弱网中断恢复和不同 Android 版本的通知权限。
