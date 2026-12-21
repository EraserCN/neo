# Neo v1.0.16 测试报告

- **测试日期**：2026-12-21
- **被测版本**：main @ `b8b7360`（v1.0.16，versionCode 17），debug 包（`./gradlew :app:assembleDebug` 现场构建安装）
- **设备**：Pixel 7a（lynx，serial 31031JEHN00392），Android 17 / SDK 37，USB 连接
- **内核**：GeckoView 插件 v1.0.15（应用为 1.0.16，冷启动会弹「Gecko 内核插件可更新」对话框）
- **测试方式**：真机实机操作（adb 驱动 + 用户配合按指纹）+ logcat 审计 + 代码走读（只读，未改任何代码）
- **结论概要**：核心链路（内置 Passkey 注册/登录全链路、播放控件、原生全屏拦截、下载、标签页、语言切换）全部通过，**全程 0 崩溃**。发现 1 个 P2、若干 P3 级缺陷，详见下文。

---

## 一、重点验证：内置 Passkey 方案（本次 b8b7360 的核心改动）

**注册（create）全链路 ✅**
1. 访问 `https://www.passkeys.io/` → Create account → 输入 `neo-test-1221@example.com` → Continue。
2. 点 "Create a passkey" → Neo 内置拦截弹出底部面板「保存通行密钥 / 为 https://www.passkeys.io 创建 / 账号：…」✅（rpId 与 userName 解析正确）。
3. 点保存 → BiometricPrompt 弹出 → 用户按压指纹 → `BiometricScheduler … success: true`（logcat 15:42:04 注册、15:42:04 登录各一次强认证成功）。
4. 服务器端接受凭证：站点显示 "You have successfully created a demo account" + `Passkey-0y0s298`（**Hanko 后端不再 500，flags 修复生效**）。
5. 本地 `files/passkeys/passkeys.json` 新增第 11 条记录：`rpId=www.passkeys.io, userName=neo-test-1221@example.com, exportable=True`（应用层可导出密钥）。

**登录（get）全链路 ✅**
1. Sign out → "Sign in with a passkey" → 弹出「选择通行密钥」列表（同 rpId 全部凭证，含 discoverable 枚举）✅。
2. 选择 `neo-test-1221@example.com` → 指纹认证成功 → `GetPasskeyActivity` 正常关闭 → 站点回到已登录态（Emails/Passkeys/Sign out）✅（服务器验签通过）。

**Passkey 管理 CRUD ✅**
- 管理面板列表 11 条、旧版硬件密钥带 `[旧版硬件]` 标签；编辑对话框（rpId/名称可改）、删除、取消/保存正常。
- 加密导出对话框 → 输入密码 → 生成 `app_cache/neo_passkeys_backup.json`（AES-GCM envelope）→ 分享面板弹出 ✅。
- 设置页「管理 Passkey」计数随注册实时从 10 → 11 ✅。

---

## 二、其余通过项

| 区域 | 结果 |
|---|---|
| 冷启动/会话恢复、内核插件更新提示弹窗 | ✅ 按设计弹出，稍后可跳过 |
| 主页：neo 字标、红药丸徽章、搜索栏、速度 dial、底栏 dock | ✅ 渲染正常；主页搜索栏可见时底栏不显示地址栏 ✅ |
| 地址栏智能识别（输入域名直接导航）| ✅ 无搜索回落 |
| 网格菜单（⋮）全部入口 | ✅ 与旧版一致，刷新在菜单内、地址栏无 SSL 锁/刷新 |
| 书签与历史：分组/时段筛选/搜索/删除 | ✅ |
| 设置页各开关、底栏玻璃不透明度(80%)、底栏按键大小、底栏移到顶部 | ✅ 渲染正常 |
| 视频播放控件：底栏替换为 -10s / 播放暂停 / +10s / 倍速 | ✅ 播放中显示 ⏸，播完显示 ▶，控件保留不还原地址栏 |
| 倍速选择：局部弹窗 0.8/1/1.25/1.7/1.75/2x，切换生效（1.25x） | ✅ |
| 原生全屏拦截：PLAYER FULLSCREEN → 沉浸式全屏，BACK 退出恢复 chrome（"EXITED PLAYER FS"），无崩溃无黑屏残留 | ✅ |
| 下载全链路：download 属性链接 → 新建下载任务面板（文件名/URL/线程数）→ 立即下载 → 下载管理显示「已完成 · 158.8 KB · Download/NeoBrowser/sample.mp4」+ 打开文件 | ✅ 批量操作栏按设计隐藏 |
| 标签切换器：缩略图、当前徽章、全部关闭、新建无痕页、新建标签页 | ✅ |
| 语言切换：跟随系统/简体中文/English 弹窗，EN 下设置页大部分翻译生效，恢复跟随系统正常 | ✅（但有漏翻，见缺陷 3） |
| 崩溃扫描：整 session `logcat -d` 无 `FATAL EXCEPTION`/进程死亡 | ✅ |

---

## 三、缺陷与不足清单

### P2（建议本迭代修复）

1. **导出 0 个可导出密钥时无任何提示**
   - 现象：全部 10 条为旧版硬件密钥时点「导出并分享」，仍生成空备份文件并弹分享面板（标题语义为"导出 0 个 Passkey"），用户拿到一个空备份包，不知道旧版硬件密钥不可导出。
   - 期望：`count == 0` 时 toast 提示「无可导出的 Passkey（旧版硬件密钥不支持导出）」并中止分享。
   - 证据：`PasskeyStore.exportEncrypted` 仅 `filter { it.isExportable() }`；`SettingsActivity.showExportPasskeyDialog` 对 count 无判断；实测导出文件仅 178 字节。

2. **英语界面漏翻（局部中文残留）**
   - `圈选搜图` 开关标签完全未翻译；
   - Passkey 区块：`Passkey 方案`、`内置`、`管理 Passkey`、`11 个` 未翻译；
   - `检查更新` 右侧值 `Debug 版本不支持 OTA` 中英混杂。
   - 其余（Settings/Passkey Support/Downloads & Network/Privacy & Storage/Changelog/About 等）翻译正常；语言弹窗选项本身已英文化（Follow System/简体中文/English）。
   - AI 总结 prompt 的英语分支已在代码确认存在（`AiSummarizerClient.kt` 的 `isEnglish` 分支、`LocaleHelper.isEnglish()` 驱动），但**未实机验证**（需后端）。

### P3（体验/健壮性，可排后续）

3. **分享面板预览读取失败**：`ChooserPreview: Could not read content://com.neo.browser.fileprovider/...` + `Permission Denial … not exported`。仅影响分享面板缩略图预览，目标 App 接收应有系统临时授权；建议用 `Intent.setClipData()`/`GrantUriPermission` 修正预览（代码注释里 Android 也提示了）。
4. **下载文件名忽略 `download` 属性**：页面 `<a download="neo-sample.mp4">` 实际存为 `sample.mp4`（取 URL basename）。
5. **新建下载面板文案矛盾**：显示「大小: 158.8 KB · 单流下载」但线程选择默认勾选「4 线程」。
6. **历史标题质量**：部分历史条目 titled「新标签页」却有 URL（onPageFinished 早于 title 到达的占位标题，旧问题仍在）。
7. **深色适配刷新白闪**：页面 reload 期间先白底、深色适配（DarkReader）注入后才变暗，有一次明显白闪。
8. **生物识别过渡黑帧**：保存/获取 Passkey 时 Activity 背景为纯黑，BiometricPrompt 窗口 "does not have a surface" 期间截图全黑约 1-2s（screencap 两次捕捉到）。用户侧未反馈黑屏，属过渡观感问题；建议 Activity 透明背景或立即显示 loading。
9. **选择通行密钥面板信息量少**：仅列 userName，无创建时间/`[旧版硬件]` 标签/站点名区分，多条同名时难以分辨。
10. **编辑面板可改 rpId** 语义奇怪（密钥绑定原 rpId，改 rpId 无实际意义，易误导）。
11. **标签切换器当前页缩略图空白**（下载页缩略图未渲染；视频页缩略图正常）。

### 观察项（非缺陷，记录备查）

- 内置流程完成后 logcat 出现 `WebAuthnTokenManager … FIDO2_PRIVILEGED_API is not available … RESTRICTED_PROFILE` 与 GMS `Rejecting browser request … certificate hash not recognised`（debug 签名不被 GMS 识别）。不影响内置方案结果；**GMS 方案在此设备/签名下必失败**，与 bugs.md 既有结论一致。
- 冷启动每次都会弹「Gecko 内核插件可更新」（插件 1.0.15 < 应用 1.0.16），点稍后下次冷启动仍弹。建议加"不再提醒/今日不再"。
- 设备同时存在 GMS 组件与 Google IME（与 GrapheneOS 描述不完全一致），不影响本测试结论。

---

## 四、未覆盖项（本轮未测）

- Gecko 插件 OTA 实际下载（80 MB，链路慢未触发）；`更新` 按钮行为未验证。
- AI 总结/问 AI 的后端真实调用（仅代码确认 EN prompt 分支）。
- Passkey 导入备份（需文件选择/粘贴流程）、GMS 方案真机切换。
- 无痕浏览/电脑版/字体缩放/圈选搜图/AI 总结按钮/添加到首页 的深度回归（仅确认入口存在）。
- Matrix Mode 5 连击彩蛋、红/蓝药丸长按隐藏弹窗回归。
- conditional mediation、跨源 iframe WebAuthn（bugs.md 已知不支持）。

## 五、修复优先级建议

1. P2-1 导出空备份提示（一行判断 + toast，收益大）。
2. P2-2 英语漏翻（strings.xml 补齐：圈选搜图、Passkey 方案/内置/管理/个、OTA 状态文案）。
3. P3-4 下载文件名读取 `download` 属性；P3-5 文案矛盾。
4. P3-8 生物识别过渡黑帧；P3-3 分享预览授权。
5. 其余 P3 按排期。

> 报告文件未提交（遵循"不主动 commit/push"约定）。测试截图存于 `tools/shots/`（未跟踪）。