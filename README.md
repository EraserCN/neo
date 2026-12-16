# neo

轻量、无广告、支持 Firefox 移动版扩展（`.xpi`）与多线程断点续传下载的 Android 浏览器，采用基于 Android System WebView 的轻量化架构与一加（OnePlus / ColorOS / OxygenOS）风格单手交互设计。

## 功能特性

- **Android System WebView 轻量内核**：体积小、启动快，支持多标签页、无痕浏览、桌面版 UA 切换、夜间网页反色、无图省流、页内查找、网页源码查看及截图保存相册。
- **Firefox 扩展支持（`.xpi` / MV2 & MV3）**：
  - 支持导入本地 `.xpi` 安装包、系统打开 `.xpi` 关联安装，以及访问 Firefox 附加组件商店（AMO）一键安装。
  - 实现 `browser.*` / `chrome.*` 常用 WebExtension API 桥接（`runtime` 含 `sendMessage` 与 `connect` 长连接、`storage.local/sync/managed`、`tabs`、`windows`、`scripting`、`declarativeNetRequest`、`webNavigation`、`contextMenus`、`cookies`、`alarms`、`privacy`、`i18n`）。
  - 出厂预装官方 Firefox 版 **AdGuard 广告拦截器** 与 **网页护眼与复制解锁助手**。
- **完备的多线程断点续传下载管理**：
  - 基于 OkHttp + 协程支持 1 / 4 / 8 线程并发分片下载、暂停/继续断点续传、实时网速与剩余时间估算、前台服务通知栏进度、仅 Wi-Fi 下载限制及分类筛选。
- **OnePlus 风格单手操作 UI**：
  - 极简大留白起始页（下拉查看快捷书签与状态卡片），支持后台自动预拉取并缓存站点 Favicon；点击搜索引擎徽标快速切换搜索引擎。
  - 无阴影底部悬浮胶囊栏，支持滚动智能隐藏、左右滑动切换标签页、上滑呼出双列标签页视图、边缘滑动后退/前进及线性马达触感反馈。
  - 支持 Android 8.1（API 27）及以上设备。

## 应用截图

<p align="center">
  <img src="docs/screenshots/home.png" width="22%" alt="极简首页" />
  <img src="docs/screenshots/home_scroll.png" width="22%" alt="首页快捷书签与卡片" />
  <img src="docs/screenshots/extensions.png" width="22%" alt="Firefox 扩展管理" />
  <img src="docs/screenshots/downloads.png" width="22%" alt="下载管理" />
</p>

## 构建说明

1. 使用 Android Studio 或 Gradle 8.10.2+（JDK 17+ / Android SDK 35）打开项目。
2. 如需打包正式签名 Release APK，在项目根目录创建 `keystore.properties`（已被 `.gitignore` 忽略）：
   ```properties
   storeFile=/path/to/your/keystore
   storePassword=your_store_password
   keyAlias=your_alias
   keyPassword=your_key_password
   ```
3. 执行构建命令：
   ```bash
   ./gradlew assembleDebug
   ./gradlew assembleRelease
   ```

## 作者与许可

- 作者：**EraserCN**
- 开源无广告
