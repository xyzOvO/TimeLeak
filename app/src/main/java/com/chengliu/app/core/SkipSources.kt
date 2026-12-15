package com.chengliu.app.core

/**
 * 跳过广告的内置知识与默认规则源。
 *
 * 这个 file 决定了「装上就能用」：不依赖任何第三方 App 导出规则，
 * 也不要求用户自己去 GitHub 翻订阅地址。
 *
 * 参考的实现（GitHub）：
 *  - gkd-kit/gkd：按包名分组的订阅规则 + 选择器 + matchTime 时间窗。
 *  - zfdang/Android-Touch-Helper：关键词 / 控件 / 坐标三层兜底。
 *  - madeye/ad-skipper：开屏广告常在启动过渡后才渲染且不发无障碍事件，必须主动轮询。
 */
object SkipSources {

    /**
     * 默认订阅源（GKD 格式的 dist JSON5）。
     *
     * 官方 gkd-kit 订阅 2024-02 起已停止维护（v185 / 610 App），社区续更源
     * id667 接手后到 v662 / 1023 App / 2500+ 规则组，每日自动更新。
     * 用它自己的国内直连镜像（Cloudflare Pages），实测可直连拉到 1.4MB；
     * raw.githubusercontent / jsDelivr 在国内会被 TCP reset，不放进来。
     */
    val DEFAULT_SUBS: List<String> = listOf(
        "https://gkd-subscription-667.pages.dev/gkd.json5",
    )

    /**
     * 需要自动替换掉的旧源：一类是国内连不通的镜像，另一类是已停止维护的
     * 官方订阅。老用户升级后进了订阅页就会把这些换成 [DEFAULT_SUBS]。
     */
    fun isDeadSource(url: String): Boolean =
        url.contains("raw.githubusercontent.com") || url.contains("cdn.jsdelivr.net") ||
            url.contains("fastly.jsdelivr.net") ||
            url.contains("registry.npmmirror.com/@gkd-kit/subscription")

    /**
     * 广告 SDK 的「跳过按钮」控件 id 特征。
     *
     * 思路：与其为每个 App 单独写一条规则，不如直接认广告 SDK 自己的皮肤资源名。
     * 同一家 SDK 被几百个 App 接入，用的是同一批 id，而这些 id 绝不会出现在
     * 正常业务界面上 —— 命中率与安全性的性价比远高于匹配「跳过」两个字。
     *
     * 只取 id 的最后一段，转小写后做「包含」匹配。
     */
    private val SDK_ID_TOKENS: List<String> = listOf(
        // 穿山甲 / 字节：tt_splash_skip_btn、tt_splash_skip_text、tt_splash_skip_container
        "tt_splash_skip", "tt_skip_btn", "tt_skip_view",
        // 快手：ksad_skip_view、ksad_splash_skip_container
        "ksad_skip", "ksad_splash_skip",
        // 优量汇 / 腾讯广点通：gdt_skip、qqe_skip、skip_view
        "gdt_skip", "qqe_skip", "skip_container",
        // 百度：bd_splash_skip、bd_skip
        "bd_splash_skip", "bd_skip_",
        // 小米米盟 / Sigmob
        "mimo_skip", "sig_skip", "sigmob_skip",
        // 通用皮肤名（各家 SDK 常见命名）
        "splash_skip", "skip_view", "skip_btn", "skip_icon", "skip_text",
        "btn_skip", "iv_skip", "tv_skip", "ad_skip", "skip_ad",
        // 刻意不收录 jump_btn / btn_jump：那组名字在正常业务里就是「跳转」按钮，
        // 点下去会把用户带到别处，不能当广告特征用。
    )

    /**
     * 反例：这些词出现在 id 里说明是播放器的「下一集 / 片头 / 上一曲」，
     * 不是广告。宁可不点，也不能把用户正在看的视频切走。
     */
    private val SDK_ID_DENY: List<String> = listOf(
        "next", "prev", "forward", "rewind", "intro", "outro",
        "chapter", "episode", "playlist", "song", "track", "seek",
    )

    /** 该控件 id 是否属于广告 SDK 的跳过按钮。 */
    fun sdkHit(viewId: String): Boolean {
        if (viewId.isEmpty()) return false
        val seg = viewId.substringAfterLast('/').lowercase()
        if (seg.length < 4 || seg.length > 64) return false
        for (d in SDK_ID_DENY) if (seg.contains(d)) return false
        if (businessActionId(viewId)) return false
        for (t in SDK_ID_TOKENS) if (seg.contains(t)) return true
        return false
    }

    /**
     * 业务操作栏的 id 命名：`action1`…`action9`、点赞 / 投币 / 收藏 / 分享 / 评论。
     *
     * 国产 App 的底部操作栏几乎是同一套命名，而这些 id 和广告控件长得完全不像；
     * 问题在**同一个 id 在别的页面可以是别的东西**：B 站的
     * `tv.danmaku.bili:id/action1` 在开屏页当跳过、在视频页就是点赞，
     * 2026-12-12 实测被判成 79 分开屏广告、连点两下把赞改了。
     *
     * 所以这一类 id 一律不进广告判定，不管证据来自规则、记忆还是几何。
     */
    private val BUSINESS_ID = Regex(
        "(^|[_.-])(action[1-9]|like|liked|digg|thumbup|thumb_up|coin|fav|favorite|" +
            "collect|share|comment|danmaku|follow|subscribe|more|menu|dislike|" +
            "action0|action1[0-9])($|[_.-])",
    )

    /**
     * 强业务词：即使 id 里同时带 skip / close 这类"自述跳过"修饰，也仍然是业务控件。
     *
     * 2026-12-15 全量审计发现 [BUSINESS_EXEMPT] 是 `containsMatchIn` 无差别子串匹配：
     * `skip_btn_settings`、`close_ad_settings` 含 skip/close 就被永久豁免业务保护，
     * 又被 SDK_ID_TOKENS 的 "skip_btn" / "close_ad" 当广告控件命中，点了就是改设置。
     * 这里让强业务词优先于豁免。刻意**不收** like / action —— 那是豁免要保住的
     * `skip_action1` / `action2_close` 真跳过按钮。
     */
    private val STRONG_BUSINESS = Regex(
        "(^|[_.-])(settings?|menu|more|profile|user|cart|order|search|" +
            "fullscreen|speed|quality|subtitle|vip|member|download|cache|" +
            "refresh|tab|image|avatar|back|cancel|confirm|ok|submit|" +
            "play|pause|prev|next|episode|danmaku)($|[_.-])",
    )

    /** 驼峰 id（`moreBtn` / `btnSettings`）转下划线，保住正则的词边界语义。 */
    private val CAMEL_BOUNDARY = Regex("(?<=[a-z0-9])(?=[A-Z])")

    /**
     * 反例：id 里自己写着「跳过 / 关闭」的，名字再像操作栏也不是操作栏。
     * `skip_action1`、`action2_close` 这类命名在国产 App 里确实存在，
     * 一票否决会把真跳过按钮也挡掉。
     */
    private val BUSINESS_EXEMPT = Regex("skip|close|dismiss|cancel")

    /** 该控件 id 是否属于业务操作栏（点了就是改用户数据，不是跳过广告）。 */
    fun businessActionId(viewId: String): Boolean {
        if (viewId.isEmpty()) return false
        val raw = viewId.substringAfterLast('/').substringAfterLast(':')
        val seg = CAMEL_BOUNDARY.replace(raw, "_").lowercase()
        if (seg.isEmpty() || seg.length > 32) return false
        if (STRONG_BUSINESS.containsMatchIn(seg)) return true
        if (BUSINESS_EXEMPT.containsMatchIn(seg)) return false
        return BUSINESS_ID.containsMatchIn(seg)
    }

    /**
     * 广告 SDK 的「关闭」控件 id。
     *
     * 只收带 ad / splash / SDK 前缀的命名，不收泛化的 `close_btn`、`iv_close`：
     * 后者在普通对话框里遍地都是，点掉的就是用户自己要用的功能。
     */
    private val SDK_CLOSE_TOKENS: List<String> = listOf(
        "ad_close", "close_ad", "splash_close", "splash_x", "tt_splash_close",
        "ksad_close", "gdt_close", "banner_close", "interstitial_close",
        "promotion_close", "ad_x_btn", "ad_close_btn", "close_promotion",
    )

    /** 该控件 id 是否属于广告 SDK 的关闭按钮（含 DENY 过滤）。 */
    fun sdkCloseHit(viewId: String): Boolean {
        if (viewId.isEmpty()) return false
        val seg = viewId.substringAfterLast('/').lowercase()
        if (seg.length < 4 || seg.length > 64) return false
        for (d in SDK_ID_DENY) if (seg.contains(d)) return false
        if (businessActionId(viewId)) return false
        for (t in SDK_CLOSE_TOKENS) if (seg.contains(t)) return true
        return false
    }

    /**
     * 「明确的广告关闭信号」——应用内弹窗轮唯一的入场券。
     * 纯 `×` 图标不算：信息流「不感兴趣」、图片关闭、购物车移除都长这样。
     */
    private val EXPLICIT_AD_CLOSE = listOf(
        "关闭广告", "关闭此广告", "关闭该广告", "广告关闭", "跳过广告", "跳过此广告",
        "关闭推广", "关闭该推广", "推广关闭", "关闭插屏", "跳过推广",
        "close ad", "skip ad", "skip ads", "close advertisement",
    )

    fun explicitAdClose(text: String, desc: String, id: String): Boolean {
        if (sdkCloseHit(id)) return true
        for (raw in arrayOf(text, desc)) {
            val s = raw.trim().lowercase()
            if (s.isEmpty() || s.length > 12) continue
            if (EXPLICIT_AD_CLOSE.any { s.contains(it) }) return true
        }
        return false
    }

    /**
     * 四角关闭按钮：不写死「右上角」，允许不同 App 把按钮放在任意一角。
     * 但仍要求控件够小 —— 大面积的「×」多半是内容区，不是角落里的跳过按钮。
     */
    fun closeCornerHit(
        s: String,
        left: Int, top: Int, right: Int, bottom: Int,
        screenW: Int, screenH: Int,
    ): Boolean {
        val t = s.trim()
        if (t != "×" && t != "✕" && t != "x" && t != "X" && t != "✖" && t != "关闭") return false
        if (screenW <= 0 || screenH <= 0) return false
        if (right - left > screenW * 0.16f || bottom - top > screenH * 0.10f) return false
        val nearLeft = right < screenW * 0.30f
        val nearRight = left > screenW * 0.70f
        val nearTop = top < screenH * 0.30f
        val nearBottom = bottom > screenH * 0.78f
        return (nearLeft || nearRight) && (nearTop || nearBottom)
    }

    /**
     * 纯图标关闭按钮（"×" / "✕" / "X"）。
     * 只在开屏时间窗内、且位于屏幕右上角时才算数 —— 中间一个大叉多半是
     * 弹窗的「关闭内容」，不是广告的跳过。
     */
    fun cornerCloseHit(text: String, right: Int, top: Int, screenW: Int, screenH: Int): Boolean {
        val s = text.trim()
        if (s != "×" && s != "✕" && s != "x" && s != "X" && s != "✖") return false
        if (screenW <= 0 || screenH <= 0) return false
        return right > screenW * 0.6f && top < screenH * 0.35f
    }

    /**
     * 系统 / 浏览器自带 UI 的关闭按钮 —— 2026-12-14 Edge 翻译气泡误触。
     *
     * 这类控件的 id 是浏览器或系统组件的正常命名，和广告 SDK 的 `tt_splash_close`
     * 完全不是一回事。哪怕它在开屏时间窗内被扫到、几何像角落按钮、desc 写着
     * 「关闭按钮」，也不该进候选。只认明确的包名 + 命名组合，不泛化到普通 close。
     */
    fun isSystemUiClose(viewId: String): Boolean {
        if (viewId.isEmpty()) return false
        val seg = viewId.substringAfterLast('/').lowercase()
        val full = viewId.lowercase()
        if (seg.contains("edge_translate_close")) return true
        if (seg == "closebutton" && full.contains("android:id/")) return true
        if (full.startsWith("com.android.systemui:") && seg.contains("close")) return true
        if (full.startsWith("com.google.android.gms:") && seg.contains("close")) return true
        if (full.startsWith("com.microsoft.emmx:") && seg.contains("translate") && seg.contains("close")) return true
        return false
    }

    /**
     * 裸「关闭 / 关闭按钮 / close」措辞 —— 2026-12-15 真机记录 2 的漏网路径。
     *
     * 那次 ID 为空，只靠 desc「关闭按钮」命中 builtin 拿到 +45 被自动点击。
     * 通用关闭键在普通 UI 里遍地都是，和假按钮几何完全同形；只有广告 SDK id
     * 或「关闭广告」这类明确文案才放行。纯图标「×」不在此列（真开屏靠它跳过）。
     */
    private val BARE_CLOSE = Regex("""^(关闭|关闭按钮|close|close button)$""", RegexOption.IGNORE_CASE)
    private val ICON_CROSS = Regex("""^[×✕xX✖]$""")

    fun isBareCloseLabel(text: String, desc: String, id: String): Boolean {
        if (isSystemUiClose(id)) return true
        if (sdkCloseHit(id) || sdkHit(id)) return false
        for (raw in arrayOf(text, desc)) {
            val s = raw.trim().lowercase()
            if (s.isEmpty() || s.length > 12) continue
            if (ICON_CROSS.matches(s)) continue
            // 明确广告文案优先放行，不被裸关闭归一类。
            if (EXPLICIT_AD_CLOSE.any { s.contains(it) }) return false
            if (BARE_CLOSE.matches(s)) return true
        }
        return false
    }

    /**
     * 「整屏可点祖先」豁免的收紧判据：只给强广告证据，裸「跳过 / 关闭」不给。
     *
     * 普通 UI 里这两个字遍地都是，和假按钮的几何完全同形；记录 3 就是只凭
     * 裸「跳过」把 trapAncestor 豁免掉，探针于是去点了整屏广告图（落地页）。
     * 命中广告 SDK 关闭控件 id，或明确写着「跳过广告 / 关闭此广告」这类文案，
     * 才算强证据。系统 / 浏览器自带 close 一律不给豁免。
     */
    fun trapExemption(text: String, desc: String, id: String): Boolean {
        if (isSystemUiClose(id)) return false
        if (sdkCloseHit(id) || sdkHit(id)) return true
        for (raw in arrayOf(text, desc)) {
            val s = raw.trim().lowercase()
            if (s.isEmpty() || s.length > 12) continue
            if (EXPLICIT_AD_CLOSE.any { s.contains(it) }) return true
        }
        return false
    }
}
