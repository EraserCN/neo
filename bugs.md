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

## [进行中] 免 hook Passkey 原生桥 —— 本地链路已验证，passkeys.io 注册仍被后端 500 拒绝

**状态**：交接项。原生（无 GMS / 无 LSPosed / 不走系统 Credential Manager）passkey 链路在本地测试页全链路验证通过；真实站点 www.passkeys.io（Hanko demo）上 attestation 能成功提交，但 Hanko 后端 `webauthn_verify_attestation_response` 恒返回 500 technical_error。attestation 字节已验证正确，后续排查方向见末尾。

### 架构（完全绕开 GMS / LSPosed / 系统 Credential Manager）
- `app/src/main/assets/neo_passkey_intercept.js`：注入顶帧（注入时机与全屏拦截层相同：onTabPageCommitVisible/onTabPageFinished；受设置 `passkeySupportEnabled` 开关门控）。覆写 `Credentials.prototype.create/get`：
  - 仅拦截带 `publicKey` 的请求，其余原样透传原实现；
  - BufferSource 编码为 base64url，经 `window.prompt("NEO_PK::<type>|<id>|<json>")` 传给原生（复用 onJsPrompt 桥）；
  - 原生经 `evaluateJavascript("window.__neoPkResolve(id,ok,json)")` 回传结果；
  - JS 侧用 `Object.create(PublicKeyCredential.prototype)` + `defineProperty` 构造返回对象。**注意属性必须 writable:true 且 enumerable:true**（Hanko 序列化器会往源对象回写派生值，严格模式下写只读属性抛 TypeError），且 **credential 对象本身必须带 `getClientExtensionResults()`**（schema 在顶层调用，不是 response 上）。
- `MainActivity.onJsPrompt` 的 `NEO_PK::` 分支 → `handleNeoPkMessage`：
  - create → `CreatePasskeyActivity`（确认页：站点+账号；生物识别可用时先 `PasskeyAuth.authenticate`）→ `Fido2Ops.createCredential`；
  - get → `PasskeyStore` 查询：0 条直接回 no_passkey；1 条直接签（userVerified 时先 BiometricPrompt）；多条进 `GetPasskeyActivity` 选择。
- `Fido2Ops`（原生 FIDO2）：
  - 密钥：AndroidKeyStore P-256（ES256），StrongBox 优先、TEE 回退，alias=`neo_pk_<credId>`；私钥不可导出；
  - 注册："none" 自证明；authData = rpIdHash(32) + flags(UP=0x01|UV=0x04|AT=0x40 => 0x45/0x41) + signCount(0) + AAGUID(16 零字节) + credIdLen(2) + credId(16) + COSE 公钥；
  - 登录：ECDSA SHA256withECDSA over authData||clientDataHash，flags=UP(0x01)|UV(0x04) => 0x05/0x01，signCount 预递增并落盘；
  - clientDataJSON 手工拼装；origin 用 `JSONObject.quote` 包**一层**（quote 自带引号，外面不要再加一层——这里曾导致后端 500）。
- `PasskeyStore`：元数据存 app 私有目录 `files/passkeys/passkeys.json`（id/rpId/userName/userHandle/signCount/userVerified）。
- `PasskeyAuth`：BiometricPrompt 封装。**Android 14+ 上 keystore 对过期 auth token 不会自动重弹**（log: KEY_USER_NOT_AUTHENTICATED），必须先 BiometricPrompt 取新鲜 token，随后 60s 窗口内签名才能通过。

### 本轮已修复的 bug（均真机验证）
1. `KeyPairGenerator.initialize()` 后必须 `generateKeyPair()`（最初漏调用，getKey 返回 null）。
2. AndroidKeyStore `getKey()` 返回私钥包装类；公钥需取 `getCertificate(alias).publicKey`。
3. keystore 过期 auth token 不自动重弹 → 增加前置 BiometricPrompt（PasskeyAuth）。
4. cred 对象属性最初 `writable:false`，Hanko 组件序列化器回写派生值 → 严格模式 TypeError，被组件静默吞掉回退上一步。改 writable:true。
5. credential 对象缺 `getClientExtensionResults()`（Hanko schema 在顶层调用）→ 同样静默回退。已补。
6. CBOR 负整数编码：`cNint(v)=head(1,-1-v)` 必须传**负值**；最初传 1/2/3 产出 0xFE/0xFD/0xFC 非法字节（major type 7），attestationObject CBOR 整体非法 → 后端 500。
7. clientDataJSON 的 origin 双重引号（`"origin":""https://...""`），非法 JSON → 后端 500。
8. **`authenticatorData.flags` 位掩码错误**：此前写成 `0x01|0x10|0x02=0x13`（把 `BS` 置 1 且 `BE=0`，`AT` 与 `UV` 均为 0），违反 WebAuthn 规范并会导致严格后端报错/500。已改为标准位：`create` 用 `0x01|0x40|(uv?0x04:0)`（`0x45`/`0x41`），`get` 用 `0x01|(uv?0x04:0)`（`0x05`/`0x01`）；同时 `signCount` 改为先递增再签名落盘。
9. `neo_passkey_intercept.js`：`rpId` 缺省回退改为 `location.hostname`（不再回退 `rp.name`）；`b64u()` 兼容 `DataView` / 带偏移的 `ArrayBufferView`。

### 已验证
- 本地测试页 `tools/neo_passkey_test.html`（127.0.0.1，python http.server + adb reverse）：CREATE OK（instanceof=true、attestation 178B）、GET OK（DER 签名 71B、authData 37B）、UV 绑定密钥。
- passkeys.io 链路：JS 拦截生效、原生密钥生成成功、attestation 成功送达后端 `webauthn_verify_attestation_response`。
- 提交字节解码验证：rpIdHash == sha256("www.passkeys.io")、flags=0x13、signCount=0、AAGUID 零、credId/COSE(P-256, ES256) 正确、clientDataJSON 合法且 challenge/origin 匹配。

### 未解决：Hanko 后端 500 technical_error
attestation 字节正确但后端仍 500。排查方向（按优先级）：
1. **抓组件实际发送的请求体**：确认序列化没有改写我们的字段。重新加 XHR/fetch 日志（见下方片段），重点看 `verify_attestation_response` 的 JSON body。
2. **对比真实 Chrome 的注册包**：确认 Hanko 租户对 fmt "none" / AAGUID 零值的态度（是否强制 direct attestation、是否要求非零 AAGUID）。
3. 若后端只接受非 none：需实现 packed 自证明（自签 X509）。Android 无现成证书签发 API，需 BouncyCastle 或手写 ASN.1/DER，工作量大。
4. 排除租户问题：换其他 Hanko 租户或确认该 demo 后端可用性。

### 调试片段（需要时重新加上）
- XHR 请求体：包装 `XMLHttpRequest.prototype.send`，url 匹配 /verify_attestation/ 时 `console.log('NEODBGREQ '+url+' :: '+body)`。
- att hex：`Fido2Ops.createCredential` 里 `Log.i("NEOPKDBG", attestation.joinToString(""){"%02x".format(it)})`。

### 其他说明
- `passkey.io`（单数）在公共 DNS 无 A/AAAA 记录（国内外解析器均无），真实测试站是 **www.passkeys.io**（Webflow + Hanko demo）。
- GMS hook 路径（PasskeyHookManager / GeckoWebAuthnActivity / 设置开关）保留为 legacy 选项，与原生路径并存；无 GMS 设备（如 GrapheneOS）上原生路径是唯一选择。
- 全屏拦截层（neo_fs_intercept.js）与本机制共用注入点；全屏链路已真机验证（拉伸/沉浸式/干净退出）。