package com.chengliu.app.core

/**
 * 跳过广告板块里的三个「附加动作」判定，全是纯数据逻辑，不依赖 Android。
 *
 * 它们点的不是广告，而是用户明确要求代点的非广告界面，所以默认大多关闭，
 * 且**不进** `classify()` / `DecisionCore` 的广告判定链（那条链会把「我知道了」
 * 「查看原图」一律判成 UNKNOWN 硬否决）。执行时仍复用 `verifyBeforeClick()`
 * 二次验证、`mark()` 冷却 / 计数 / 去重，不新增裸点击路径。
 *
 * 三条闸门的共同约束：唯一候选（同屏出现两个就整个放弃）、窄控件、用户空闲、
 * 观察模式下只识别不执行。任何一条不满足都返回 null。
 */
object ExtraRules {

    /** 节点树的纯数据快照，只保留判定需要的最小字段。 */
    data class Node(
        val text: String,
        val desc: String,
        val id: String,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val clickable: Boolean = false,
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    enum class Kind(val label: String) {
        TEEN_POPUP("青少年模式弹窗"),
        WECHAT_ORIGINAL("微信查看原图"),

        /** 发图选择页自动勾「原图」（原件发送，不压缩）。 */
        WECHAT_SEND_ORIGINAL("发送原图"),

        /** 流氓 App 劫持广告 SDK 后由商店静默安装时弹出的确认框。 */
        INSTALL_CANCEL("安装弹窗拦截"),
    }

    data class Hit(val kind: Kind, val index: Int, val label: String)

    data class Flags(
        val teenPopup: Boolean = false,
        val wechatOriginal: Boolean = false,
        val wechatSendOriginal: Boolean = false,
    )

    /** 圆形倒计时是否参与内置强信号；由 SkipAdService.syncEngine 跟随开关热更新。 */
    @Volatile
    var roundEnabled: Boolean = true

    const val WECHAT_PKG = "com.tencent.mm"

    /** 青少年模式提示语：同屏必须出现其中一个，才允许点关闭按钮。 */
    private val TEEN_HINT = listOf(
        "青少年模式", "未成年人模式", "青少年守护", "未成年人保护", "青少年保护",
    )

    /**
     * 弹窗的「我知道了」类按钮。这是完整白名单：刻意不含「开启 / 进入 / 设置」
     * 这类会改用户设置的词，所以不需要再加一层关键词黑名单 —— 早先的
     * `contains("开启")` 反而把「暂不开启」「暂不设置」这两个安全的拒绝按钮一起拦掉了。
     */
    private val TEEN_DISMISS = setOf(
        "我知道了", "我知道啦", "知道了", "好的", "好", "关闭", "跳过",
        "暂不开启", "以后再说", "暂不设置", "稍后再说", "取消",
    )

    /** 倒计时资源的最后一段：B 站的 `count_down`、各家的 `splash_countdown` 等。 */
    private val COUNTDOWN_ID = listOf(
        "count_down", "countdown", "skip_time", "ad_time", "splash_time",
        "time_skip", "ad_countdown", "skip_countdown", "tv_skip", "splash_skip",
    )

    /** 纯数字倒计时文本：`3` / `3s` / `3 秒` / `5"`，不含「跳过」二字。 */
    private val PURE_COUNT = Regex("""^\d{1,2}\s*[sS秒"']?$""")

    /**
     * 倒计时的文字语义。纯数字必须沾上其中之一才算跳过按钮：
     * 「2」可以是点赞数、未读数、集数，只有旁边写着跳过才说明它是个跳过键。
     */
    // 刻意不收裸「关闭」：Edge 翻译气泡的 desc 就是「关闭按钮」，加上它会让
    // 系统 UI 的关闭键在开屏窗内被误判成倒计时跳过键（2026-12-14 误触根因）。
    // 真正的广告关闭走 SkipSources.sdkCloseHit / explicitAdClose 那条独立判据。
    private val COUNTDOWN_WORDS = listOf("跳过", "skip")

    /**
     * 微信「查看原图」按钮，允许：
     *  - 旧版括号体积：`查看原图（2.3MB）`
     *  - 新版空格裸体积：`查看原图 221K`（2026-12-22 微信新版，实测左下角胶囊）
     * 前缀必须是「查看原图」且后面要么结束、要么跟空白/括号加体积单位，
     * 所以「查看原图并下载」这类业务按钮依然进不来。
     */
    private val ORIGINAL_BTN = Regex("""^查看原图(?:$|[\s（(][\d.]*\s*[KMGT]?B?[）)]?)""")

    /**
     * 在整棵节点树里找唯一一个附加动作目标。
     *
     * @param pkg 活动窗口真实包名（以根节点为准，不信事件里的）。
     * @param nodes 与 `Ref` 顺序一致，返回的 [Hit.index] 可直接回查节点。
     * @return 命中则返回目标；否则 null。一次最多返回一个，避免连点。
     */
    fun match(
        pkg: String,
        nodes: List<Node>,
        screenW: Int,
        screenH: Int,
        flags: Flags,
    ): Hit? {
        if (nodes.isEmpty() || screenW <= 0 || screenH <= 0) return null
        if (flags.teenPopup) {
            val h = matchTeen(nodes, screenW)
            if (h != null) return h
        }
        if (flags.wechatOriginal && pkg == WECHAT_PKG) {
            val h = matchOriginal(nodes, screenW)
            if (h != null) return h
        }
        if (flags.wechatSendOriginal && pkg == WECHAT_PKG) {
            val h = matchSendOriginal(nodes, screenW)
            if (h != null) return h
        }
        return null
    }

    /**
     * 发图选择页的「原图」复选框。
     *
     * 真机实测（`AlbumPreviewUI`）：复选框节点 `content-desc` 直接带状态——
     * 「未选中,原图,复选框」/「已选中,原图,复选框」，控件本身 54×57、clickable，
     * 旁边还有一个纯文字「原图」标签。所以判据只认这颗带状态的复选框：
     * 已勾选就不动（幂等），同屏出现多个也不动，避免误点相册里的图片勾选框。
     */
    private fun matchSendOriginal(nodes: List<Node>, screenW: Int): Hit? {
        // 只在「发图选择页」出手：同屏必须有那颗「发送」按钮。没有它的页面
        // （设置项、收藏、表情面板）即使出现同名复选框也不动，避免误勾。
        val hasSend = nodes.any { it.clickable && it.text.trim() == "发送" }
        if (!hasSend) return null
        val boxes = nodes.withIndex().filter { (_, n) ->
            n.desc.contains("原图") && n.desc.contains("复选框")
        }
        if (boxes.isEmpty()) return null
        // 同一颗复选框在树里会出现两次：图标节点（text 为空）+ 旁边那行「原图」文字
        // 节点（text="原图"，也继承了同样的 desc）。**只能按 text 区分**——真机上量到
        // 图标的 bounds 会被窗口底边裁成 54×151、文字标签是 92×62，尺寸反而区分不开。
        val tappable = boxes.filter { (_, n) ->
            n.text.isEmpty() && n.width >= 24 && n.height >= 24
        }
        if (tappable.isEmpty()) return null
        val unchecked = tappable.filter { (_, n) -> n.desc.contains("未选中") }
        if (unchecked.size != 1) return null
        val (i, n) = unchecked.first()
        if (n.width > screenW * 0.45f) return null
        return Hit(Kind.WECHAT_SEND_ORIGINAL, i, "已勾选原图")
    }

    private fun matchTeen(nodes: List<Node>, screenW: Int): Hit? {
        // 必须有「青少年模式」这类提示语同屏，否则「我知道了」在普通对话框里遍地都是。
        val hasHint = nodes.any { n ->
            TEEN_HINT.any { h -> n.text.contains(h) || n.desc.contains(h) }
        }
        if (!hasHint) return null
        val cands = ArrayList<Pair<Int, Node>>(2)
        for ((i, n) in nodes.withIndex()) {
            val s = n.text.ifEmpty { n.desc }.trim()
            if (s.isEmpty() || s.length > 8) continue
            // 弹窗主按钮常是整宽样式，不能用「悬浮跳过按钮」那种窄判据。
            // 真机实测（虎牙 11.8.2，1080 屏）：弹窗 769px、黄色主按钮 576px，
            // 旧阈值 45%(=486) 直接把「我知道了」筛掉，是这条规则一直点不动的原因。
            if (n.width >= screenW * 0.92f) continue
            if (!TEEN_DISMISS.contains(s)) continue
            cands.add(i to n)
            if (cands.size > 1) return null // 两个就放弃，宁可不点
        }
        val (i, n) = cands.singleOrNull() ?: return null
        return Hit(Kind.TEEN_POPUP, i, n.text.ifEmpty { n.desc })
    }

    /** 屏幕坐标点（px）。 */
    data class Point(val x: Int, val y: Int)

    /**
     * 图片预览页的坐标兜底。
     *
     * 有的版本把「查看原图」画在自绘视图里，无障碍树里连 text / desc / id 都没有
     * （真机实测：整页 25 个节点，只有底部四个按钮的 desc），文字匹配永远命中不了。
     * 这时只认结构、不认文字，三条同时满足才出手：
     *   ① 树里有一块铺满屏幕的可点容器（预览层的 ViewGroup）；
     *   ② 底部那一排至少 3 个可点小方块（搜一搜 / 下载 / 图片与视频 / 更多信息）；
     *   ③ 树里没有「查看原图」四个字，也没有可点控件压住目标点；
     *      ——有文字就交给文字轮，有别的按钮压着说明布局变了，宁可不点。
     *
     * 返回左下角「查看原图」所在位置；任何一条不满足都返回 null。
     */
    fun wechatGalleryTap(nodes: List<Node>, screenW: Int, screenH: Int): Point? {
        if (nodes.isEmpty() || screenW <= 0 || screenH <= 0) return null
        val fullW = screenW * 0.95f
        val fullH = screenH * 0.95f
        var fullClickable = false
        var bottomButtons = 0
        var hasOriginalText = false
        var boundPill: Node? = null
        for (n in nodes) {
            if (n.text.contains("查看原图") || n.desc.contains("查看原图")) {
                // 树里出现完整「查看原图」文案 → 交给文字轮，兜底不出手（旧版语义不变）。
                hasOriginalText = true
                continue
            }
            if (n.clickable && n.width >= fullW && n.height >= fullH) fullClickable = true
            if (n.clickable && n.height in 1..240 && n.bottom >= (screenH * 0.90f).toInt() &&
                n.width in 20..(screenW * 0.45f).toInt()
            ) {
                bottomButtons++
                val cx = (n.left + n.right) / 2
                val cy = (n.top + n.bottom) / 2
                // 左下角、不带文字的可点小胶囊，就是自绘的「查看原图」本体。
                if (cx < screenW * 0.45f && cy > screenH * 0.88f &&
                    n.text.isEmpty() && n.desc.isEmpty() && boundPill == null
                ) {
                    boundPill = n
                }
            }
        }
        if (hasOriginalText || !fullClickable || bottomButtons < 3 || boundPill == null) return null
        // 先试旧版常量点，落在胶囊里就按它走；新版胶囊更高、常量点落在下方，退回胶囊中心。
        val x = (screenW * 0.11f).toInt()
        val y = (screenH * 0.965f).toInt()
        if (x in boundPill.left..boundPill.right && y in boundPill.top..boundPill.bottom) {
            return Point(x, y)
        }
        return Point((boundPill.left + boundPill.right) / 2, (boundPill.top + boundPill.bottom) / 2)
    }

    /**
     * 新版微信图片预览页兜底：树里能读到「查看原图 221K」文字节点，但胶囊本体没被标成
     * clickable（或 bounds 为 0）。此时不能立刻放弃——先用同屏底部 ≥3 个可点小按钮 +
     * 铺满屏的预览容器确认确实是图片预览页，再点左下胶囊位置。
     *
     * 返回左下胶囊的几何中心；没有结构签名就返回 null。
     */
    fun wechatGalleryTapUnclickablePill(
        nodes: List<Node>, screenW: Int, screenH: Int,
    ): Point? {
        if (nodes.isEmpty() || screenW <= 0 || screenH <= 0) return null
        val orig = "查看原图"
        val fullW = screenW * 0.95f
        // 新版微信预览容器只覆盖图片区域，并不铺到屏幕底部；按宽度 + 高度 >= 80% 屏高判定，
        // 仍排除小卡片，但容纳新版底部控件行上方的那层预览容器。
        val fullH = screenH * 0.80f
        var fullClickable = false
        var bottomButtons = 0
        var pill: Node? = null
        for (n in nodes) {
            if (n.clickable && n.width >= fullW && n.height >= fullH) fullClickable = true
            if (n.clickable && n.height in 1..240 && n.bottom >= (screenH * 0.90f).toInt() &&
                n.width in 20..(screenW * 0.45f).toInt()
            ) {
                bottomButtons++
                continue
            }
            if ((n.text.contains(orig) || n.desc.contains(orig)) &&
                n.width > 0 && n.height > 0 && n.width < (screenW * 0.45f).toInt() &&
                n.height in 1..240 && n.bottom >= (screenH * 0.90f).toInt()
            ) {
                val cx = (n.left + n.right) / 2
                val cy = (n.top + n.bottom) / 2
                if (cx < (screenW * 0.45f).toInt() && cy > (screenH * 0.88f).toInt()) pill = n
            }
        }
        if (!fullClickable || bottomButtons < 3 || pill == null) return null
        return Point((pill.left + pill.right) / 2, (pill.top + pill.bottom) / 2)
    }

    private fun matchOriginal(nodes: List<Node>, screenW: Int): Hit? {
        val cands = ArrayList<Pair<Int, Node>>(3)
        for ((i, n) in nodes.withIndex()) {
            val s = n.text.ifEmpty { n.desc }.trim()
            if (s.length > 20 || n.width >= screenW * 0.45f) continue
            if (!ORIGINAL_BTN.matches(s)) continue
            cands.add(i to n)
        }
        if (cands.isEmpty()) return null
        // 同一颗按钮在树里常常出现两次：文字节点自己一份，外层容器再用 contentDescription
        // 记一份。早先「看到第二个候选就放弃」把这种情况整个拒掉，真机上就是
        // 「大部分时候不点」。这里先按「位置基本重叠」把同一颗按钮合并，只留最内层
        // （面积最小）那个；合并之后仍有多个互不相干的目标才放弃。
        val inner = cands.minByOrNull { it.second.width.toLong() * it.second.height } ?: return null
        val conflict = cands.any { (_, n) -> n !== inner.second && !sameTarget(inner.second, n) }
        if (conflict) return null
        return Hit(Kind.WECHAT_ORIGINAL, inner.first, inner.second.text.ifEmpty { inner.second.desc })
    }

    /** 两个候选是不是同一颗按钮：互相包含，或交叠面积占较小者 70% 以上。 */
    private fun sameTarget(a: Node, b: Node): Boolean {
        if (a === b) return true
        val interW = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val interH = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        if (interW <= 0 || interH <= 0) return false
        val small = minOf(a.width.toLong() * a.height, b.width.toLong() * b.height)
        if (small <= 0L) return false
        return interW.toLong() * interH * 100 >= small * 70
    }

    /**
     * 安装确认界面上必然出现的那几个「安装」按钮文案，用来确认这不是别的对话框。
     * 刻意不含「下一步 / 继续」这类流程词，避免把安装向导的中间页误当成确认页。
     *
     * MIUI 把「首次安装」和「覆盖升级」拆成两套文案，真机实测：
     *   首次安装：继续安装 / 取消安装
     *   升级安装：继续更新 / 取消更新
     * 两套都必须收，否则漏掉一半场景。
     */
    private val INSTALL_CONFIRM = setOf(
        "安装", "立即安装", "继续安装", "安装应用", "确认安装", "一键安装", "安装并打开",
        "继续更新", "立即更新", "更新应用", "确认更新", "一键更新",
    )

    /**
     * 安装确认界面的拒绝按钮，是完整白名单。刻意不含「稍后」——它在安装向导里
     * 可能是「稍后重启」，点了反而推进流程。
     *
     * 「取消安装 / 取消更新」是 MIUI 的真实文案（真机抓取），不是「取消」两个字的
     * 变体，必须显式列出：这里是精确匹配，缺一个就整个拦截失效。
     */
    private val INSTALL_CANCEL = setOf(
        "取消", "暂不安装", "以后再说", "放弃安装", "拒绝",
        "取消安装", "取消更新", "暂不更新", "放弃更新",
    )

    /**
     * 安装弹窗拦截：流氓 App 劫持广告 SDK 后，会借应用商店的系统级安装能力
     * 拉起这个确认框。这是整条链路末端**唯一**能拦的一步。
     *
     * 安全约束比另外两条更严：
     * - 只在安装器包名下调用（包名由服务层把关，这里不管）
     * - 同屏必须出现「安装」按钮，否则不认，避免普通对话框的「取消」被误点
     * - 只点拒绝按钮，**永远不点「安装」**，候选多于一个就整个放弃
     *
     * @param screenW 屏幕宽，用于排除横跨大半屏的整行按钮。
     */
    fun matchInstall(nodes: List<Node>, screenW: Int): Hit? {
        if (nodes.isEmpty() || screenW <= 0) return null
        // 先确认这是安装确认界面：没有「安装」按钮就一定是别的东西。
        val hasConfirm = nodes.any { n ->
            val s = n.text.ifEmpty { n.desc }.trim()
            INSTALL_CONFIRM.contains(s)
        }
        if (!hasConfirm) return null
        val cands = ArrayList<Pair<Int, Node>>(2)
        for ((i, n) in nodes.withIndex()) {
            val s = n.text.ifEmpty { n.desc }.trim()
            if (s.isEmpty() || s.length > 6) continue
            if (n.width >= screenW * 0.45f) continue
            if (!INSTALL_CANCEL.contains(s)) continue
            // MIUI 的拒绝按钮是 LinearLayout(clickable) 套一个 TextView(clickable=false)，
            // collect() 收到的是里面那个文字节点，所以不能只认 clickable —— 真机上
            // 死卡这一条会让拦截 100% 失效。改用「尺寸像按钮」兜底：说明文字要么更窄
            // 要么更扁，能被这两条滤掉。实际点击由 extraClick 向上找可点父容器完成。
            if (!n.clickable && (n.width < screenW * 0.12f || n.height < 56)) continue
            cands.add(i to n)
            if (cands.size > 1) return null
        }
        val (i, n) = cands.singleOrNull() ?: return null
        return Hit(Kind.INSTALL_CANCEL, i, n.text.ifEmpty { n.desc })
    }

    /**
     * 圆形倒计时跳过按钮：开屏角落里一个近正方形的小时钟，文本常只有 `3` 或
     * `3s`，也可能带 `count_down` 这类资源名。现有 `BARE_SKIP` 只认「跳过 N」，
     * 纯数字的圆环认不出来 —— 这里补的是那一类，不是自绘坐标点击。
     *
     * 四个条件同时成立才算：开屏角落、够小、近正方形、有倒计时语义且可点。
     *
     * 「倒计时语义」必须来自文字/描述本身，不能只靠「这里有个能点的数字」。
     * 2026-12-12 B 站实测：视频页的 `tv.danmaku.bili:id/action1` 是**点赞**按钮，
     * 文字就是点赞数 `2`，几何形态和开屏角落的小圆倒计时一模一样 ——
     * 45 分「明确文案」+ 12 分开屏窗 + 8 分窄控件 + 5 分短文案 + 6 分可点 +
     * 3 分数字 = 79 分，直接过 70 分线，进一次视频页点一次赞。
     * B 站真正的开屏跳过是 `:id/count_down` + 文字「跳过 N」，走资源名那一支。
     */
    fun isRoundCountdown(n: Node, screenW: Int, screenH: Int): Boolean {
        if (!roundEnabled) return false
        if (screenW <= 0 || screenH <= 0) return false
        val w = n.width
        val h = n.height
        if (w <= 0 || h <= 0) return false
        if (w > screenW * 0.16f || h > screenH * 0.10f) return false
        val ratio = w.toFloat() / h.toFloat()
        if (ratio < 0.55f || ratio > 1.85f) return false
        val nearLeft = n.right < screenW * 0.30f
        val nearRight = n.left > screenW * 0.70f
        val nearTop = n.top < screenH * 0.30f
        val nearBottom = n.bottom > screenH * 0.78f
        if (!((nearLeft || nearRight) && (nearTop || nearBottom))) return false

        val seg = n.id.substringAfterLast('/').lowercase()
        val idHint = COUNTDOWN_ID.any { seg.contains(it) }
        val text = n.text.trim()
        val desc = n.desc.trim()
        // 文字或描述里得明写「跳过 / skip / 关闭」。只有数字时，它和点赞数、
        // 未读红点、消息角标没有任何区别 —— 宁可漏点一个没有资源名的自绘倒计时，
        // 也不拿用户的一个赞去换。
        val skipHint = COUNTDOWN_WORDS.any {
            text.contains(it, ignoreCase = true) || desc.contains(it, ignoreCase = true)
        }
        if (!idHint && !(skipHint && n.clickable)) return false
        return idHint || PURE_COUNT.matches(text) || skipHint
    }
}
