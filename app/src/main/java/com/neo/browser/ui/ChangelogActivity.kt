package com.neo.browser.ui

import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.databinding.ActivityChangelogBinding

class ChangelogActivity : AppCompatActivity() {

    private data class ReleaseNote(
        val version: String,
        val tag: String,
        val items: List<String>
    )

    private lateinit var binding: ActivityChangelogBinding

    private val releaseHistory = listOf(
        ReleaseNote(
            version = "v1.0.21",
            tag = "当前版本",
            items = listOf(
                "首页快捷方式和书签从网站获取并缓存原始图标。首页可选更大的圆形图标背景",
                "优化网页深色模式与白名单的切换，加载时的背景色跟随网页配色"
            )
        ),
        ReleaseNote(
            version = "v1.0.20",
            tag = "网页加载与按压反馈",
            items = listOf(
                "修复 Gecko 下部分搜索结果和网站被误拦截、提示无法加载页面的问题。升级后自动清除旧版内置代理设置",
                "Gecko 插件 v1.0.19 为链接、按钮和图片增加点击与长按高亮，并减少冷启动时首屏广告漏拦。请同时更新插件",
                "改进系统 WebView 的广告过滤，减少网站自身脚本和接口被误拦截的情况"
            )
        ),
        ReleaseNote(
            version = "v1.0.19",
            tag = "链接加载与返回",
            items = listOf(
                "修复打开链接时短暂闪回主页的问题。新标签会立即显示目标地址和加载进度",
                "从网页打开新标签后，加载中按返回可直接回到来源页。尚未打开的链接不会替换上次保存的网页"
            )
        ),
        ReleaseNote(
            version = "v1.0.18",
            tag = "阅读模式与标签管理",
            items = listOf(
                "新增本地阅读模式。可从菜单或长文提示进入，支持调整主题、字体、字号、行距和正文宽度。关闭 AI 后仍可使用",
                "调整顶部和底部地址栏。标签预览优先显示标题，无标题时显示域名。可在菜单中查看标签页历史，有前进页面时长按“前进”即可查看",
                "改进书签和历史记录的分组、搜索与清理操作。修复快速切换标签后退出，重启时选中位置可能回退的问题",
                "改进 Firefox 扩展的商店下载、安装和启用流程。Gecko 用户请同时更新内核插件",
                "应用更新、内核更新和扩展安装包纳入下载管理，可查看通知、暂停或继续下载"
            )
        ),
        ReleaseNote(
            version = "v1.0.17",
            tag = "自动填充与下载管理",
            items = listOf(
                "修复底栏按钮大小设置重启后被窗口 inset 覆盖重置为 100% 的问题",
                "双内核新增系统 Autofill 自动填充支持：System WebView 显式开启 IMPORTANT_FOR_AUTOFILL_YES，GeckoView 对接 Autofill.Delegate（兼容 Google / Bitwarden / 1Password 等）",
                "Gecko 内核插件不再强制与主应用同步版本号，改为启动时静默检查 OTA 更新，未检测到更新时不再打扰用户",
                "下载管理列表排版紧凑化：隐藏已完成条目详情与底部按钮栏，仅保留类型图标、文件名与右侧 ⋮ 菜单，点击整行直接打开",
                "修复 v1.0.16 测试报告问题：无可导出 Passkey 时提示并中止分享、补齐英文界面漏翻、导出分享 Intent 补充 ClipData 预览授权、单流下载自动切回 1 线程、选择 Passkey 弹窗双行信息展示、编辑弹窗提示 rpId 不可修改、历史占位标题自动回填、深色模式刷新预设暗底减少白闪、生物识别过渡窗口透明防黑帧"
            )
        ),
        ReleaseNote(
            version = "v1.0.16",
            tag = "可导出 Passkey 与全屏修复",
            items = listOf(
                "原生 Passkey 桥升级为可导出加密存储：新建通行密钥使用 P-256（PKCS#8）软件密钥对并经 AndroidKeyStore AES-256-GCM 主密钥加密落盘，支持带密码加密导出/导入备份，向下兼容旧版不可导出硬件密钥",
                "修复原生 Passkey 的 WebAuthn flags 位掩码错误（UP/UV/AT/BE/BS 现严格遵循规范）、rpId 缺省回退 location.hostname、BufferSource 兼容 DataView 与带偏移视图，以及 signCount 预递增",
                "设置页新增 Passkey 方案切换（内置 / GMS）与完整的 Passkey 管理弹窗，支持新增、编辑名称、删除、加密导出分享与导入备份",
                "优化 Passkey 创建与选择弹窗 UI：由全屏改为圆角底部弹窗，新增拖拽条、遮罩渐显与卡片滑入/滑出动画，并接入红/蓝强调色主题",
                "全屏拦截层修复：notifyPageExitFullscreen 改调 __neoFsNativeCleanup，补充 [data-neo-fs] video 拉伸规则"
            )
        ),
        ReleaseNote(
            version = "v1.0.15",
            tag = "代理拦截与多语言",
            items = listOf(
                "修复 Gecko 内核（Redpill）广告拦截：新增内置本地代理拦截管线，HTTP 网页按路径关键词拦截、HTTPS 按域名拦截，禁用 QUIC 防止流量绕过代理；修复代理隧道并发拆除导致的偶发崩溃，拦截计数正常持久化",
                "英文界面补全：二级菜单、标签页标题与卡片、「无痕/当前」徽标、长按菜单与新建下载弹窗全面支持英文；界面语言选择持久化，重启后保持所选语言",
                "AI 悬浮提示遵循全局 AI 开关，关闭 AI 功能后网页加载不再弹出总结提示"
            )
        ),
        ReleaseNote(
            version = "v1.0.14",
            tag = "缩放与内存优化",
            items = listOf(
                "System WebView 缩放体验优化：移动端 UA（默认手机 / iPhone Safari / Firefox Android）下关闭原生双指/双击缩放，桌面端 UA 保留缩放，并补充单元测试",
                "离线缓存与内存释放优化：标签页休眠与缩略图缓存迁移至 cacheDir（随系统及设置页「清除缓存」统一回收）、冷启动自动清理旧进程残留缓存、无痕标签页隔离磁盘状态与缩略图；休眠时同步异步落盘并释放内存缩略图；WebView 按在线/离线/无痕动态切换 cacheMode，销毁时完整解绑监听器与 JS 桥接；低内存回调联动裁剪 Favicon 内存缓存并修复 MediaSession 回调中误留的重复代码与 Handler 泄漏",
                "修复 Bluepill（System WebView）设置页主题色异常：修复 MatrixThemeManager 在非 Matrix 模式下将开关、Chip 与版本号硬编码为红色的问题，统一跟随当前内核红/蓝强调色"
            )
        ),
        ReleaseNote(
            version = "v1.0.13",
            tag = "广告拦截与休眠",
            items = listOf(
                "商业化级多标签页与内存回收：新增后台标签页 LRU 自动休眠（含磁盘状态缓存与按需恢复）、媒体播放保护、Gecko 后台节流、30 分钟空闲自动休眠及系统低内存缩略图换页",
                "圈选识图（Circle to Search）：支持在二级菜单或长按地址栏触发（带弹性回弹与底部上升流光跑马灯动画，Matrix 模式切换为赛博绿），并在弹窗内嵌网页版 Google Lens 展示结果；设置内新增「圈选搜图」开关",
                "双内核嵌入式 AdGuard：Gecko 内核内置 AdGuard 扩展，System WebView 嵌入 195k+ 条 AdGuard 中英文域名规则，共用统一广告拦截开关",
                "交互与细节优化：修复 Gecko 内核标签页缩略图显示；划掉最后一个标签页直接退出浏览器；清除历史记录绑定清除 Cookies 并新增 15 分钟 / 1 小时 / 3 小时快捷清除；统一红/蓝模式按钮与强调色；移除自定义过滤规则、广告拦截计数器与查看网页源代码"
            )
        ),
        ReleaseNote(
            version = "v1.0.12",
            tag = "体验优化与 Passkey",
            items = listOf(
                "新增 Passkey（通行密钥）支持：借助 Google Play 服务完成通行密钥登录与创建，需安装可选的 GMS FIDO 模块（LSPosed 环境）；设置页提供一键安装、开关与卸载，首次遇到通行密钥网站会引导安装，未启用时给出友好提示而非闪退",
                "Gecko 内核插件接入 OTA 增量更新：插件升级改用增量补丁（约 80MB 全量降至数 MB），自动校验完整性，失败时回退完整包",
                "顶栏模式体验优化：地址栏底座与状态栏完全融合（直角、无描边、全宽）；网页内容不再超出地址栏，顶栏隐藏时网页延伸至屏幕顶部、顶栏显示时立即收回其下方",
                "修复 Gecko 内核首次访问部分网站时页面被显示为一串 Cookie 字符的问题"
            )
        ),
        ReleaseNote(
            version = "v1.0.11",
            tag = "扩展兼容与画中画",
            items = listOf(
                "新增 AdGuard 等扩展的 GeckoView 内核自动兼容补丁：安装 .xpi 前自动注入兼容垫片（webRequest 事件注册包装与 tabs.create 兜底），并写入签名校验绕过配置，广告拦截类扩展在 Redpill 内核下稳定工作",
                "新增画中画（PiP）：网页视频播放中按 Home / 多任务键自动进入悬浮小窗，纯音频不触发",
                "扩展系统增强：新增 webRequest 阻塞拦截管线与扩展桥接脚本升级，修复扩展弹窗、选项页与卸载相关问题",
                "新增 Gecko 内核插件版本落后检测：插件版本低于主应用时提示更新"
            )
        ),
        ReleaseNote(
            version = "v1.0.10",
            tag = "顶栏与媒体同步",
            items = listOf(
                "新增设置项「底栏移到顶部」：开启后地址栏与底部按钮组移至顶部悬浮显示（类 Chrome 风格），滚动网页时自动隐藏、上滑唤出",
                "新增媒体播放器同步系统：网页视频/音频播放状态自动同步到系统媒体会话，通知栏与锁屏可直接控制播放/暂停/定位，双内核均支持",
                "新增双内核 Cookie 同步：页面加载后自动将 WebView 中该站点的非 HttpOnly Cookie 迁移到 GeckoView，切换内核后登录状态尽量跟随（HttpOnly Cookie 因安全限制无法迁移）",
                "新增主页顶部更新公告横幅：发现新版本时一键查看更新详情，支持按版本关闭或跳过",
                "新增主页天气组件（IP 定位 + Open-Meteo 免 Key 数据源，30 分钟缓存）与「问 AI」入口，支持直接提问并流式输出回答；二级菜单新增 AI 智能开关，一键全局开启/关闭 AI 功能（天气组件与问 AI 入口暂时下线，后续版本恢复）",
                "设置新增底栏按键大小调节（70%–150%），Gecko 内核进度桥接节流优化",
                "新增下载进度上岛胶囊：顶部实时显示下载进度与速度，点击进入下载管理；下载完成后前台自动跳转下载菜单",
                "二级菜单与标签页管理全面支持英文界面；修复书签/历史搜索提示文案",
                "修复增量更新后仍弹出全量更新的问题（OTA 同版本误报），跳过版本改为按版本号名称记忆",
                "修复跨标签页切换时旧页面短暂闪现、地址栏进度条无圆角、底栏低不透明度下可读性差等问题",
                "搜索框回车智能识别网址/搜索（支持端口、localhost、IPv4），搜索建议不再展示网址；GeckoView 内核性能调优，完善 Passkey 通行密钥支持"
            )
        ),
        ReleaseNote(
            version = "v1.0.9",
            tag = "玻璃与英文",
            items = listOf(
                "内核配色随药丸联动：Redpill（GeckoView）对应红色主题，Bluepill（System WebView）对应蓝色主题，Matrix Mode 下保持黑绿配色不变",
                "主页药丸点击特效：普通模式触发撒花动画并弹出《黑客帝国》经典台词，Matrix Mode 触发代码溢出故障视觉",
                "主页搜索栏可见时，底栏自动以书签/下载/扩展/设置快捷按钮替换地址栏，下滑隐藏搜索栏后恢复地址栏",
                "底栏液态玻璃不透明度支持 0-100% 无极调节（默认 80%）",
                "新增英文界面：可跟随系统或手动切换语言，AI 网页总结提示词同步适配英文"
            )
        ),
        ReleaseNote(
            version = "v1.0.8",
            tag = "药丸标识",
            items = listOf(
                "主页 neo 标识下方新增内核药丸图标（按当前内核展示蓝药丸或红药丸），支持点击触感反馈及长按/设置开关控制",
                "精简设置页文案，移除括号及冗余描述性文字；检查更新右侧直接展示当前更新状态（无更新时显示「已是最新版本」）"
            )
        ),
        ReleaseNote(
            version = "v1.0.7",
            tag = "Dark Reader 与精简",
            items = listOf(
                "集成 Dark Reader 网页深色引擎：设置内新增自适应深色模式开关与深色模式网页白名单管理（支持二级菜单快捷加白名单），应用 UI 与网页深色协同适配",
                "精简地址栏与手势交互：移除下拉刷新与地址栏 SSL 锁标志，将刷新网页/停止加载移至二级菜单，进一步提升纯白/暗色页面下液态玻璃与二级页滑块的可读性",
                "优化下载管理与设置排版：隐藏下载管理顶部批量操作卡，优化「切换回 System WebView」按钮对齐防止截断；OTA 更新弹窗支持跳过当前版本直至下一版本发布再提示"
            )
        ),
        ReleaseNote(
            version = "v1.0.6",
            tag = "历史记录重构",
            items = listOf(
                "历史记录重构为更紧凑的分时段卡片列表（最近 1 小时 / 今天凌晨·上午·下午·晚上 / 昨天 / 最近 7 天 / 更早），新增时段快捷筛选与多关键词空格匹配搜索"
            )
        ),
        ReleaseNote(
            version = "v1.0.5",
            tag = "液态玻璃与增量 OTA",
            items = listOf(
                "重构底栏与液态玻璃质感：移除后退和主页按钮，在非主页显示快速新建标签页 `+` 按钮，菜单改为更紧凑的三竖点并赋予底栏液态玻璃质感",
                "新增左右滑动手势：下载管理与书签/历史页支持左右滑动切换菜单，标签页管理支持左右滑动卡片快速关闭标签",
                "新增 OTA 更新与增量更新支持：启动时静默检查更新并弹窗提醒，设置内支持手动检查更新，支持二进制增量补丁合并与 SHA-256 校验"
            )
        ),
        ReleaseNote(
            version = "v1.0.4",
            tag = "功能与视觉",
            items = listOf(
                "设置内新增「版本特性」页面，完整展示每次小版本的更新记录",
                "AI 网页总结全量更换为 ChatGPT 图标，固定使用默认 ChatGPT 模型，移除 Cookie 设置与模型切换",
                "修复点击「页内查找」后输入框被底栏/输入法遮挡的问题，查找栏自动悬浮于底栏与键盘上方"
            )
        ),
        ReleaseNote(
            version = "v1.0.3",
            tag = "交互与 AI 增强",
            items = listOf(
                "重构标签页管理弹窗：展示实时缩略图与网页标题，不再显示网址，并随标签数自动向上放大视图",
                "新增国内外新闻/信息门户域名白名单（非首页文章默认弹出 10 秒快捷 AI 总结按钮），同步支持少图多文长页触发",
                "重构 AI 总结弹窗布局与跑马灯约束，仅包裹弹窗本身，默认占下半屏并随文本增长向上拉伸"
            )
        ),
        ReleaseNote(
            version = "v1.0.2",
            tag = "双内核架构",
            items = listOf(
                "新增 System WebView ↔ GeckoView (140 ESR) 双内核动态切换：主包轻量零预装，支持设置内一键下载/本地安装插件包并随时切回",
                "二级菜单接入 AssPilot 流式 AI 网页总结，支持在总结过程中随时打断生成",
                "重构首页与视觉细节：黑红风格 neo 矢量字标、预装搜索引擎 Favicon、全分辨率首屏完整展示双排书签、地址栏内置着色进度条与沉浸式状态栏",
                "修复返回主页后再访问网页闪现旧页面画面的问题；移除网页截图与地址栏扩展入口，精简关于页"
            )
        ),
        ReleaseNote(
            version = "v1.0.1",
            tag = "手势与版本同步",
            items = listOf(
                "支持 Android 预测性返回手势（Predictive Back）平滑缩放预览",
                "统一应用内展示版本号与安装包 Release 版本号读取逻辑"
            )
        ),
        ReleaseNote(
            version = "v1.0.0",
            tag = "首个正式版",
            items = listOf(
                "采用 OnePlus 风格单手交互设计、极简主页与后台自动拉取缓存书签 Favicon",
                "基于 System WebView 实现 Firefox .xpi 扩展桥接支持，预装 AdGuard 扩展",
                "内置 OkHttp 多线程（1/4/8 线程）断点续传下载管理器，最低适配 Android 8.1"
            )
        )
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeAccentHelper.applyEngineAccentTheme(this)
        enableEdgeToEdge()
        binding = ActivityChangelogBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val matrixEnabled = (application as NeoApp).browserRepository.settings.value.matrixThemeEnabled
        val versionHeaders = populateNotes(matrixEnabled)
        MatrixThemeManager.applySubActivityTheme(binding.root, matrixEnabled, binding.toolbar)
        val accent =
            if (matrixEnabled) MatrixThemeManager.ACCENT_CYAN else ContextCompat.getColor(this, R.color.neo_primary)
        versionHeaders.forEach { it.setTextColor(accent) }
    }

    private fun populateNotes(matrixEnabled: Boolean): List<TextView> {
        val versionViews = mutableListOf<TextView>()
        val d = resources.displayMetrics.density
        val pad16 = (16 * d).toInt()
        val gap14 = (14 * d).toInt()
        val gap6 = (6 * d).toInt()
        val primaryColor =
            if (matrixEnabled) MatrixThemeManager.ACCENT_CYAN else ContextCompat.getColor(this, R.color.neo_primary)
        val titleColor =
            if (matrixEnabled) MatrixThemeManager.TEXT_PRIMARY else ContextCompat.getColor(this, R.color.neo_on_surface)
        val mutedColor = if (matrixEnabled) MatrixThemeManager.TEXT_SECONDARY else ContextCompat.getColor(
            this,
            R.color.neo_on_surface_muted
        )
        val dividerColor =
            if (matrixEnabled) MatrixThemeManager.DIVIDER else ContextCompat.getColor(this, R.color.neo_divider)

        releaseHistory.forEachIndexed { idx, note ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad16, pad16, pad16, pad16)
                background = ContextCompat.getDrawable(this@ChangelogActivity, R.drawable.bg_card)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = if (idx == 0) (6 * d).toInt() else gap14
                }
            }

            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvVer = TextView(this).apply {
                text = note.version
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTypeface(null, Typeface.BOLD)
                setTextColor(primaryColor)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            versionViews.add(tvVer)
            val tvTag = TextView(this).apply {
                text = note.tag
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(mutedColor)
            }
            headerRow.addView(tvVer)
            headerRow.addView(tvTag)
            card.addView(headerRow)

            val div = View(this).apply {
                setBackgroundColor(dividerColor)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (0.5f * d).toInt().coerceAtLeast(1)
                ).apply {
                    topMargin = (10 * d).toInt()
                    bottomMargin = (10 * d).toInt()
                }
            }
            card.addView(div)

            note.items.forEachIndexed { i, bullet ->
                val tvItem = TextView(this).apply {
                    text = "•  $bullet"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setLineSpacing(0f, 1.35f)
                    setTextColor(titleColor)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (i > 0) topMargin = gap6
                    }
                }
                card.addView(tvItem)
            }

            binding.changelogContainer.addView(card)
        }
        return versionViews
    }
}
