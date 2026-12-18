# Known Bugs / 待解决问题

## [待解决] Passkey 创建（注册）在 CPH2653 上无弹窗

**状态**：后续解决（暂缓）
**影响范围**：
- ❌ **创建/注册新 passkey**：CPH2653 上点"注册/创建"后无任何系统弹窗，GeckoView 侧收到取消。
- ✅ **读取/登录（get）**：正常，弹窗可正常出现并完成认证（两台设备均可）。
- ✅ PJZ110：创建流程端到端正常。

**关键线索**：get 能弹窗、create 不能 → 证书白名单/allowlist 类 hook 是生效的（否则 get 也不会弹窗），问题出在**注册专属的校验路径**。

### 设备与环境
- CPH2653（USB 连接）：create 失败。KernelSU + LSPosed IT fork（zygisk_lsposed 2.0.2-it）。
- PJZ110（无线连接）：create 正常。
- 两台：同一 Google 账号、同一 GMS 26.50.31、都已设锁屏。CPH 有 Thanox（PJZ110 的 lspd 列表里也有 thanos pro，非差异点）。

### 已完成的修复（两台通用，已验证）
1. **App 侧**（未 commit）：
   - `AndroidManifest.xml` 增加 `com.google.android.gms.version` meta-data（值 12451000，本地声明于 `res/values/gms.xml`）。
   - 移除 app 对 `play-services-base:18.4.0` 的依赖（与插件包内新版 GMS client 冲突导致 `NoSuchMethodError zza()` 崩溃）。
   - `GeckoEngineRuntimeImpl.kt`：`rt.setActivityDelegate(...)` 实现 `onStartActivityForResult(PendingIntent)`，经 `WebAuthnActivityResult` 注册表 + 透明 helper `GeckoWebAuthnActivity.kt` 转发结果。没有这个 delegate 时 GeckoView 直接抛 `IllegalStateException: No delegate attached`（最初"无弹窗"的根因之一）。
   - Dev Alpha 水印（`DevAlphaWatermark.kt`，`-PneoDevAlpha=true` 才启用）。
2. **LSPosed hook 模块** `tools/gms-fido-hook`（模块包 `com.neo.tools.gmsfidohook`，静态作用域 GMS）：
   - hook 混淆类 `cknw.a(Context,String,ByteBuffer)Z`（证书白名单检查）→ 调用方为 `com.neo.browser` 时强制 true（GMS 日志确认生效）。
   - hook `IPackageManager$Stub$Proxy.getPackageInfo` 各重载：对 `com.neo.browser` 的签名证书查询（GET_SIGNATURES/GET_SIGNING_CERTIFICATES）替换为 `org.mozilla.firefox`（不依赖 GMS 混淆名，较稳）。
   - `kjhv.a()` credman allowlist hook（未发现必要，流程走"allowlist 为空"分支也能继续）。

### CPH 上的故障定位（11:02 那次运行的日志）
- 流程走得很深：helper 启动 PendingIntent → GMS `Fido2FullScreenActivity` 在 `com.google.android.gms.ui`（pid 16311）拉起 → hook 日志 `cknw.a called for com.neo.browser -> forcing true` 触发。
- GMS 内部日志（tag 形如 `[Fido2RequestController]`，**不进 logcat**，上次会话从别处拿到）显示序列：
  `Starting flow for Registration` → `Fido2FullScreenActivity` → `Received Intent / Skip Passkey found` → `Using default UserVerifier` → `Starting generic processRequest flow` → `cknw.a forced true` → `[Fido2RequestController] Starting Request Validation` → `[IncomingRequestRpIdValidator] Dispatching validateRequest: rpId: %s, callingPackage: %s to GIS` → **立即取消**。
- helper 收到 `RESULT_CANCELED` **且带 data Intent**（第一次 ~1s 后；第二次 46–61ms 内）→ 说明取消是 GMS 本地/缓存的快速失败，不是用户交互超时。
- GMS 日志窗口已轮转，`Starting Request Validation` 之后到取消之间的日志没拿到——**那段窗口里有取消原因**（大概率是 rpId/callingPackage 校验失败，或注册路径上的第二道白名单）。

### 反编译进展（CPH 的 GMS base.apk，已 pull 到 /tmp/gms-base.apk）
- `classes7.dex` 含 FIDO2 校验字符串。
- rpId 校验器 = 混淆类 **`cknz`**（logger 名 "IncomingRequestRpIdValidator"）：
  - `cknz.b(RequestOptions, String) -> iwxr`：打印 "Dispatching validateRequest: rpId, callingPackage to GIS"，随后调 `asln.k(String)` 或 `asln.l(String,String)` 发异步校验（`hmue.b` 包装）。**尚未分析 `asln` 实现是本地还是后端**。
  - `cknz.c(...)`：带 "asset_links_cache"/"package_name" 的缓存逻辑（"Must not be called on the main application thread"）。
- 未定位：`Starting Request Validation` 所在类（字符串在 classes7.dex 约 offset 0x5ad614 附近）及注册专属的取消分支。

### 下一步（恢复排查时）
1. 给 `GeckoWebAuthnActivity.onActivityResult` 加 data Intent 全量 dump（extras/data/component），重编译安装后复现一次——直接看到 GMS 取消时返回的内容。
2. 复现时立刻抓全量日志（GMS 内部 Fido 日志不进 logcat，需找 GMS 自身日志文件或其 debug 开关）。
3. 反编译 `asln` 实现，确认 rpId/callingPackage 校验是本地门还是后端调用；若是本地门，对 `com.neo.browser` 强制通过。
4. 对比 PJZ110 与 CPH 在注册路径上的差异（重点：注册专属校验分支、GMS remote config 差异）。
5. 长期方案：评估原生 WebAuthn 桥（android.credentials 公共 API）替代逐设备 hook。

### 备注 / 坑
- WebView（Bluepill）引擎永远不支持 WebAuthn，测试必须用 Gecko（Redpill）引擎。
- 不要装 LSPosed 管理器 apk；IT fork 无管理器也能启用模块（以 lspd 日志/`gms-fido-hook` 日志为准，不要信 modules_config.db 缺失）。
- GMS 混淆名随 GMS 更新会变（R8），`cknw`/`kjhv`/`cknz` 等名字仅对 GMS 26.50.31 有效；`getPackageInfo`  spoof 是名称稳定的兜底。
- 应用更新后需 `am force-stop com.google.android.gms` 使 hook 重新加载（GMS 进程重启）。
- 双设备在线时 adb 必须 `-s` 指定 serial。
- Changelog/README 目前写着 passkey 不受支持（241b67e 加的），若 hook 方案产品化需改措辞。