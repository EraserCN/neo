# neo

轻量、无广告、支持 **System WebView ↔ GeckoView 双核心动态切换**、Firefox 移动版扩展（`.xpi`）与 AI 网页总结的 Android 浏览器，采用一加（OnePlus / ColorOS / OxygenOS）风格单手交互设计。

## 核心亮点：双内核动态切换

`neo` 主程序默认保持极轻量的 **Android System WebView** 内核，同时通过同签名内核插件包（`neo-gecko-engine.apk`）支持按需扩展为 **Mozilla GeckoView（140 ESR）**：

- **零预装膨胀**：主包无需内置数十 MB 的原生渲染库，日常保持轻量启动与低内存占用。
- **设置内一键下载 / 本地安装 & 双向切换**：
  - 在 **设置 → 浏览器内核** 中可一键在线下载或本地选择 `neo-gecko-engine.apk` 安装，安装后即可重启切换至 **GeckoView**。
  - 随时点击 **“切换回 System WebView”** 一键切回轻量内核，或按需卸载内核插件释放空间。
- **原生级 Firefox 扩展兼容**：切换至 GeckoView 后，由 `WebExtensionController` 原生驱动 `.xpi` 扩展运行。

## 功能特性

- **双内核浏览体验**：支持双列缩略图与网页标题标签页管理（弹窗随标签数自动扩展、支持左右滑动卡片关闭标签）、无痕浏览、桌面版 UA 切换、Dark Reader 自适应/强制深色模式与域名白名单、无图省流、页内查找与网页源码查看。
- **AI 网页总结（AssPilot）**：
  - 二级菜单集成 ChatGPT 标识的 AI 网页总结入口，默认使用 `ChatGPT` 模型，流式输出并支持随时打断。
  - 识别正文较长、少图多文页面或内置国内外新闻门户文章页时，自动在底栏上方弹出快捷总结按钮（10 秒无操作自动收起，可在设置中开关）。
- **Firefox 扩展支持（`.xpi` / MV2 & MV3）**：
  - 支持导入本地 `.xpi` 安装包、系统打开 `.xpi` 关联安装，以及访问 Firefox 附加组件商店（AMO）一键安装。
  - System WebView 模式下提供 `browser.*` / `chrome.*` API 桥接；GeckoView 模式下原生支持扩展运行。
- **完备的多线程断点续传下载管理**：
  - 基于 OkHttp + 协程支持 1 / 4 / 8 线程并发分片下载、暂停/继续断点续传、实时网速与剩余时间估算、前台服务通知栏进度及仅 Wi-Fi 下载限制。
- **OnePlus 风格单手操作 UI 与液态玻璃底栏**：
  - 首页采用 `neo` 黑红矩阵风格矢量字标、预装搜索引擎 Favicon 与自适应双排快捷书签（其余卡片下拉可见，后台自动拉取缓存站点 Favicon）。
  - 沉浸式状态栏、极简无冗余地址栏（内置着色进度条，刷新位于二级菜单）、无阴影液态玻璃悬浮底栏（非主页显示快速新建 `+` 按钮、紧凑三竖点菜单、滚动智能隐藏、左右滑切换标签页、上滑呼出标签页、边缘手势后退/前进、预测性返回手势）。
  - 下载管理、书签/历史等二级页支持左右滑动切换菜单；历史记录采用紧凑分时段（1小时内 / 今天早中晚 / 昨天 / 近7天 / 更早）分组卡片，支持时段筛选与多关键词搜索。
- **OTA 增量更新**：支持启动静默检查更新与弹窗提醒（可跳过当前版本直至下一版本发布）、设置内手动检查更新，以及基于二进制差分补丁的省流量增量更新与 SHA-256 完整性校验；支持 Android 8.1（API 27）及以上设备。

## 应用截图

<p align="center">
  <img src="docs/screenshots/home.png" width="22%" alt="极简首页" />
  <img src="docs/screenshots/home_scroll.png" width="22%" alt="首页快捷书签与卡片" />
  <img src="docs/screenshots/extensions.png" width="22%" alt="Firefox 扩展管理" />
  <img src="docs/screenshots/downloads.png" width="22%" alt="下载管理" />
</p>

## 构建说明

1. 使用 Android Studio 或 Gradle 8.10.2+（JDK 17+ / Android SDK 35）打开项目。
2. 如需打包正式签名 Release APK（主包 `:app` 与内核插件 `:gecko-plugin` 需使用同一套签名证书），在项目根目录创建 `keystore.properties`（已被 `.gitignore` 忽略）：
   ```properties
   storeFile=/path/to/your/keystore
   storePassword=your_store_password
   keyAlias=your_alias
   keyPassword=your_key_password
   ```
3. 执行构建命令：
   ```bash
   ./gradlew :app:assembleRelease :gecko-plugin:assembleRelease
   ```

## 作者

- **EraserCN**
