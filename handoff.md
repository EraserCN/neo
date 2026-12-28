# neo v1.0.18 维护交接

本版新增本地阅读模式，调整地址栏、标签页和历史记录，并把扩展包和应用更新纳入下载管理。使用 GeckoView 的用户需要同时升级主应用和内核插件，才能使用新的阅读和扩展接口。

## 版本与安装

| 组件 | 版本名 | 版本码 | 安装包 |
| --- | --- | --- | --- |
| 主应用 | 1.0.18 | 19 | `neo-v1.0.18.apk` |
| Gecko 插件 | 1.0.18 | 18 | `neo-gecko-engine.apk` |

从 [v1.0.18 发布页](https://github.com/EraserCN/neo/releases/tag/v1.0.18) 获取安装包。主应用支持 Android 8.1 及以上版本。使用系统 WebView 只需安装主应用。Gecko 插件适用于 arm64-v8a 设备。

两个组件分别递增版本码。生成 OTA 清单时要显式指定插件版本码。v1.0.17 的主应用和插件版本码分别为 18 和 17。

## 行为与实现入口

下表中的 Kotlin 路径从各模块的 `com.neo.browser` 包开始。

| 功能 | 本版行为 | 主要入口 |
| --- | --- | --- |
| 地址栏与标签 | 长按菜单切换地址栏位置。标签卡片优先显示标题，缺少标题时显示域名。地址栏保留站点信息。 | `ui/BrowserToolbar.kt`、`ui/TabCardLabel.kt`、`ui/MainActivity.kt` |
| 前进与返回 | 系统返回先处理当前页的浏览历史。新链接打开的标签可退回来源标签。菜单提供标签页历史，有可前进页面时长按“前进”查看。 | `browser/TabNavigation.kt`、`ui/TabHistorySheet.kt` |
| 会话恢复 | 保存普通标签的已提交地址、顺序和选中位置。无痕页、临时扩展页及下载目标不进入恢复列表。确认“全部关闭”会清除会话。 | `browser/NavigationTargets.kt`、`browser/TabSessionSnapshot.kt`、`data/TabSessionStore.kt` |
| 书签与历史 | 分开检索书签和浏览历史，按时段清除历史时保留书签、Cookie 和登录状态。 | `ui/BookmarksHistoryActivity.kt`、`data/HistoryGroupingHelper.kt` |
| 阅读模式 | 菜单和长文提示均可进入。与 AI 总结共用长文识别，提示可分别关闭。阅读在本机处理当前文档，支持主题、字体、字号、行距和正文宽度。 | `ui/ArticleActions.kt`、`reader/ArticleSource.kt`、`reader/ReaderDialog.kt` |
| Firefox 扩展 | 根据商店条目识别已安装版本，下载完成后交给对应内核安装。Gecko 的扩展操作和弹窗绑定到当前标签。 | `ui/AmoAddon.kt`、`extensions/XpiInstaller.kt`、`gecko/GeckoExtensionHost.kt` |
| 下载与更新 | 普通文件、扩展包和更新包共用任务队列。通知和下载管理支持暂停、继续与重试。增量包校验或合成失败时可回退完整包。 | `download/DownloadEngine.kt`、`download/DownloadTransfer.kt`、`download/DownloadService.kt`、`update/OtaDownload.kt` |

### 维护注意事项

- **会话写入**　同一轮界面事件只安排一次保存。后台按顺序写入，应用暂停时同步保存最新状态，旧任务不能覆盖更新后的选择或恢复已清空的会话。冷启动恢复网址和选中位置，单个标签的前进、后退栈由运行中的内核管理。
- **双内核阅读**　系统 WebView 在页面内执行提取脚本。Gecko 通过 `engine-api` 中的 `EngineArticleReader` 与内置扩展通信。脚本共用 `app/src/main/assets/reader/`，由插件构建任务同步。更新 Mozilla Readability 时保留来源和 Apache 2.0 许可。
- **兼容性**　文章识别可能跳过短文、目录和动态加载的正文。图片仅取页面已加载且允许读取的内容。扩展可用性取决于内核支持的 API，回归时需确认扩展在目标页面实际生效。

## 构建与回归

使用项目的 Gradle Wrapper、JDK 17 或兼容版本、Android SDK 35 和支持内置测试运行器的 Node.js。

```sh
./gradlew :app:assembleDebug :gecko-plugin:assembleDebug :app:testDebugUnitTest
node --test app/src/test/js/*.js
```

正式构建使用本地签名配置。签名密钥、口令、设备日志和测试数据均留在发布环境。

```sh
./gradlew :app:assembleRelease :gecko-plugin:assembleRelease
```

| 验证项目 | 本版结果 |
| --- | --- |
| 自动化测试 | 67 项 JVM 测试、8 项 JavaScript 测试通过 |
| 阅读模式 | 两种内核均在 Debug 实机上完成本地文章提取与显示。另验证了双入口、排版、链接和返回操作 |
| 多标签恢复 | 33 个本地标签从末页切到第 32 页后快速结束进程。冷启动和覆盖安装后，顺序、数量、选中位置均与保存值一致 |
| 正式包 | 主应用和插件通过签名及对齐检查，签名证书与各自上一版一致 |
| 增量更新 | 使用项目内的 `NeoPatchApplier` 从 v1.0.17 分别还原两个 APK，结果与签名完整包逐字节相同 |

## 后续发布检查

1. 分别核对两个模块的版本码，更新 `ChangelogActivity.kt`，保留历史条目。
2. 使用已公开的上一版完整包作为基线，先与上版清单的 SHA-256 核对。用 `tools/ota_gen.py` 生成两份补丁和 `update-manifest.json`。
3. 校验清单中的下载链接、大小和摘要。用客户端合成器回放补丁，检查输出能否与完整包逐字节匹配。
4. 在发布草稿中核对两份 APK、两份补丁和清单，再发布正式版本。发布后核对最新版本指向和附件摘要。

Debug 构建不会请求正式 OTA。本版验证覆盖离线补丁合成，尚未在设备上执行正式渠道的在线升级。下一轮回归可优先覆盖旧插件过渡、弱网中断恢复和不同 Android 版本的通知权限。
