package com.chengliu.app.core

/**
 * 「上一次在这一页点中过谁」的极简记忆：包名 → 控件的 viewId。
 *
 * 只记 viewId，不记坐标：坐标会随素材、分辨率、横竖屏漂，而控件 id 通常跟着广告模板不变。
 * [SkipAdService] 的快路径按 id 直取节点，省掉整棵树遍历（真机实测 110ms 左右）；
 * 取到的仍是真节点，照样要过全部判定与点击前的二次验证——
 * 所以这里记错/记旧了，最坏结果只是「没命中，退回完整扫描」。
 */
object HitMemory {
    /** 最多记多少个包名；超出按最近最少使用淘汰。 */
    private const val MAX = 64

    private val map = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX
    }

    /**
     * 「上次点是哪一串字、在屏幕哪个位置」。
     *
     * viewId 记忆对某视频应用这类广告完全失效：它的跳过按钮是
     * `TextView text="跳过" clickable="false" resource-id=""` —— 没有 id 可记。
     * 于是每次都只能老老实实遍历整棵树（真机 ~260ms）再走一遍识别。
     *
     * 文字 + 归一化中心点这套只当**提示**：命中后同样要过 click() 的全部闸门和
     * 点击前二次验证，位置偏了就按失败处理退回完整扫描 —— 记错了最坏是多花一次查询。
     */
    private val textMap = object : LinkedHashMap<String, TextHint>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TextHint>?): Boolean =
            size > MAX
    }

    /** 文字固定的跳过按钮（「跳过」「关闭」「跳过广告」）。 */
    data class TextHint(
        val text: String,
        /** 归一化中心点，0~1，免得换分辨率就失效。 */
        val cxPct: Float,
        val cyPct: Float,
    )

    /** 记下一次成功点击的控件 id；不像 viewId 的串直接忽略。 */
    @Synchronized
    fun remember(pkg: String?, viewId: String?) {
        if (pkg.isNullOrEmpty() || viewId.isNullOrEmpty()) return
        if (!viewId.contains(":id/")) return
        map[pkg] = viewId
    }

    @Synchronized
    fun viewIdFor(pkg: String?): String? = if (pkg.isNullOrEmpty()) null else map[pkg]

    /**
     * 记下一次成功点击的控件文字与位置。
     *
     * 只记 1~6 个字的纯文字（跳过 / 关闭 / 跳过广告这类固定文案）：
     * 长文案多半是广告主自己的标题，换一条素材就对不上了。
     */
    @Synchronized
    fun rememberText(pkg: String?, text: String?, cx: Int, cy: Int, screenW: Int, screenH: Int) {
        if (pkg.isNullOrEmpty() || text.isNullOrEmpty()) return
        val t = text.trim()
        if (t.length !in 1..6) return
        if (screenW <= 0 || screenH <= 0) return
        textMap[pkg] = TextHint(t, cx.toFloat() / screenW, cy.toFloat() / screenH)
    }

    @Synchronized
    fun textHintFor(pkg: String?): TextHint? = if (pkg.isNullOrEmpty()) null else textMap[pkg]

    @Synchronized
    fun forgetText(pkg: String?) {
        if (pkg.isNullOrEmpty()) return
        textMap.remove(pkg)
    }

    /** 这一版页面里没有那个控件（或查得太慢）时忘掉它，下一轮回到完整扫描。 */
    @Synchronized
    fun forget(pkg: String?) {
        if (pkg.isNullOrEmpty()) return
        map.remove(pkg)
    }

    @Synchronized
    fun clear() {
        map.clear()
        textMap.clear()
    }

    @Synchronized
    fun size(): Int = map.size
}
