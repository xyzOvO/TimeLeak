package com.chengliu.app.core

/**
 * 几何判定：把「真正会被点到的是谁」这类问题从无障碍服务里抽出来。
 *
 * 纯算术、零 Android 依赖，可以在电脑上直接单测。
 *
 * 背景：开屏广告里常见一种骗法——画一个「跳过 3」的胶囊当诱饵，
 * 它自己不可点，唯一的可点祖先是铺满整屏的广告图。文案、位置、字号
 * 全和真按钮一样，静态特征分不出来，但「可点祖先的面积」分得出来。
 */
object HitGeometry {

    /** 可点祖先覆盖超过这个比例，就不当作跳过按钮，而是广告热区。 */
    const val TRAP_AREA_RATIO = 0.50f

    /** 窗口要占满屏幕到这个比例，几何猜测才认它是「整屏开屏广告」。 */
    const val FULL_SCREEN_RATIO = 0.80f

    /**
     * 放开猜的应用用这一档：开屏常常带一条底部品牌条，占满八成太严，
     * 只要画面主体占掉六成、其余边角是自家 UI，就够当「整屏广告」看了。
     */
    const val BOLD_FULL_RATIO = 0.60f

    /** 控件面积占屏幕的比例，0~1。参数为 0 时返回 0，调用方无需先校验。 */
    fun areaRatio(w: Int, h: Int, screenW: Int, screenH: Int): Float {
        if (w <= 0 || h <= 0 || screenW <= 0 || screenH <= 0) return 0f
        val total = screenW.toLong() * screenH.toLong()
        val area = w.toLong() * h.toLong()
        return (area.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * 假按钮判据：控件自己不可点，而唯一能点的祖先盖住了大半屏幕。
     *
     * 真跳过按钮要么自己可点，要么包在一个小容器里；一旦可点目标是
     * 整张广告图，点下去就是打开落地页，不能因为文案写着「跳过」就信。
     */
    fun isTrapAncestor(
        selfClickable: Boolean,
        ancestorW: Int,
        ancestorH: Int,
        screenW: Int,
        screenH: Int,
        /**
         * 文案本身就是明确的「跳过 / 关闭」时放行。
         *
         * 有些开屏（腾讯视频 8.0.80）把「跳过」做成整屏广告容器里的 TextView：
         * 容器自己 clickable=true（点任意处跳落地页），孩子只负责显示文字。
         * 这种布局和「文案写跳过、实际只能点广告图」的假按钮在几何上完全同形，
         * 面积比分不开。真正的区别只在点击后页面有没有变化 —— 那是效果复核的活，
         * 误判一次就进 DeadTargets 拉黑，代价可控。
         */
        explicitSkipText: Boolean = false,
    ): Boolean {
        if (selfClickable) return false
        if (explicitSkipText) return false
        return areaRatio(ancestorW, ancestorH, screenW, screenH) > TRAP_AREA_RATIO
    }

    /** 位置漂移时允许「按新坐标重锚」的最大位移，占屏幕宽/高的比例。 */
    const val REANCHOR_RATIO = 0.40f

    /**
     * 位置飘了还能不能按新坐标点。
     *
     * 背景：WebView 里的广告、入场动画、倒计时重排，都会让同一个按钮在几十毫秒内
     * 换个位置（真机上扫描到点击只隔 18ms 就飘出 16px）。飘了不等于换了东西，
     * 但也不能闭眼按新坐标点，所以要求两件事：尺寸基本没变、中心点没跑到屏幕别处。
     * 这两条不过，仍然按「控件位置变了」放弃。
     */
    fun canReanchor(
        oldW: Int, oldH: Int, oldCx: Int, oldCy: Int,
        newW: Int, newH: Int, newCx: Int, newCy: Int,
        screenW: Int, screenH: Int,
    ): Boolean {
        if (oldW <= 0 || oldH <= 0 || screenW <= 0 || screenH <= 0) return false
        val dw = kotlin.math.abs(newW - oldW)
        val dh = kotlin.math.abs(newH - oldH)
        if (dw > maxOf(8, oldW / 5) || dh > maxOf(8, oldH / 5)) return false
        val dx = kotlin.math.abs(newCx - oldCx)
        val dy = kotlin.math.abs(newCy - oldCy)
        return dx <= screenW * REANCHOR_RATIO && dy <= screenH * REANCHOR_RATIO
    }

    /** 内框是否完全落在外框里（含相等）。 */
    /**
     * 个头够小：自绘的跳过按钮通常只有屏宽的 5%~20%、屏高的 2%~10%。
     * 宽高任一项越界、或者面积超过屏面的 2.5%，都说明它更像卡片 / 列表项。
     */
    fun isSmallControl(w: Int, h: Int, screenW: Int, screenH: Int): Boolean {
        if (w <= 0 || h <= 0 || screenW <= 0 || screenH <= 0) return false
        if (w > screenW * 0.20f || h > screenH * 0.12f) return false
        val screenArea = screenW.toLong() * screenH.toLong()
        if (screenArea <= 0L) return false
        return w.toLong() * h.toLong() <= (screenArea * 0.025f).toLong()
    }

    /**
     * 贴在**上方**角落：真跳过按钮要么在左上，要么在右上。
     *
     * 早先这里也收下方 25%，真机上付了代价：左下角的小可点图标几乎全是普通 UI
     * （悬浮球 / 气泡 / 返回键 / tab 图标），两个根本没广告的应用先后被判成「开屏广告」。
     * 现在只认「纵向在上 25% 且横向落在左右 25% 之外」这一档；漏掉的只是「贴底又完全没有文字」
     * 的跳过按钮——带文案的底部跳过由文本轮负责。
     */
    fun isTopCornerBand(cx: Int, cy: Int, screenW: Int, screenH: Int): Boolean {
        if (screenW <= 0 || screenH <= 0) return false
        if (cy > screenH * 0.25f) return false
        return cx <= screenW * 0.25f || cx >= screenW * 0.75f
    }

    /**
     * 放开猜的应用用「四角」探索带：上下两排都算。
     *
     * 名单是用户按应用显式放行的，那类应用里「没有文字、贴着角落、个头很小、自身可点」
     * 的控件几乎只可能是广告自己画的跳过按钮（有的就在左下角），所以放开到四个角；
     * 没被放行的应用仍旧只认上方两角——底部那片几乎全是 tab / 返回 / 悬浮球。
     */
    fun isGuessBand(cx: Int, cy: Int, screenW: Int, screenH: Int, bold: Boolean): Boolean {
        if (screenW <= 0 || screenH <= 0) return false
        if (!bold) return isTopCornerBand(cx, cy, screenW, screenH)
        val vertical = cy <= screenH * 0.25f || cy >= screenH * 0.75f
        val horizontal = cx <= screenW * 0.22f || cx >= screenW * 0.78f
        return vertical && horizontal
    }

    /**
     * 窗口是不是铺满屏幕：几何猜测只在整屏开屏广告上做。
     *
     * 悬浮通知 / 气泡 / 小窗同样会带来窗口事件，也照样被当成「开屏窗」12 秒；
     * 不校验面积的话，它们里面的悬浮按钮就会被当成跳过按钮（真机误判过两次）。
     */
    fun coversScreen(
        w: Int,
        h: Int,
        screenW: Int,
        screenH: Int,
        ratio: Float = FULL_SCREEN_RATIO,
    ): Boolean {
        if (w <= 0 || h <= 0) return false
        if (screenW <= 0 || screenH <= 0) return false
        return areaRatio(w, h, screenW, screenH) >= ratio
    }

    fun contains(
        outerL: Int, outerT: Int, outerR: Int, outerB: Int,
        innerL: Int, innerT: Int, innerR: Int, innerB: Int,
    ): Boolean = innerL >= outerL && innerT >= outerT && innerR <= outerR && innerB <= outerB
}
