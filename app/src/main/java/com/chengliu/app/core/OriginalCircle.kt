package com.chengliu.app.core

/**
 * 某聊天应用发图页「原图」复选框的像素判据。
 *
 * 背景：某聊天应用 8.0.80 起把整个应用的无障碍树关死了（真机实测：uiautomator 读出来是
 * 381 字节空树，TimeLeak 自己 readTree 也是 0 节点），文字/desc 判据全部失效。
 * 但截屏通道没被关（无 FLAG_SECURE），所以改从像素认这颗圆圈。
 *
 * 真机实测（Redmi K30S / 1080×2400 / 深色模式 / 某聊天应用 8.0.80），圆心 (488,2323)、
 * 半径 23，按「内圈 / 环带 / 外圈」三层取前景占比：
 *
 *   未勾选： core=0.000  ring=0.328  outer=0.000
 *   已勾选： core=1.000  ring=0.784  outer=0.000
 *   误报点： core=0.302  ring=0.448  outer=0.468   （缩略图边缘）
 *
 * 三个约束合起来才认：外圈必须是干净的背景（outer 低）、环带要有笔画、
 * 八个扇区都得有笔画（文字块总有空扇区）。深浅色主题都适用 —— 先取底部栏
 * 背景色，再按与背景的反差判前景，不写死"白"。
 */
object OriginalCircle {

    /** 定位结果：圆圈中心坐标 + 是否已勾选。 */
    data class Probe(val x: Int, val y: Int, val checked: Boolean)

    /** 搜索区域（按屏幕比例）：底部操作栏里「预览 | ○原图 | 发送」那一段。 */
    private const val Y_MIN_RATIO = 0.945f
    private const val Y_MAX_RATIO = 0.995f
    private const val X_MIN_RATIO = 0.330f
    private const val X_MAX_RATIO = 0.580f

    /** 圆圈半径按屏幕宽度取比例（1080 屏实测 23px ≈ 0.0213W）。 */
    private const val RADIUS_RATIO = 0.0213f
    private const val RADIUS_MIN = 8

    /** 三层取样范围（相对半径）。 */
    private const val CORE_OUT = 0.50f
    private const val RING_IN = 0.72f
    private const val RING_OUT = 1.20f
    private const val OUTER_IN = 1.35f
    private const val OUTER_OUT = 1.75f

    /** 前景判定：与背景色的通道差之和超过这个值才算"笔画"。 */
    private const val FG_DELTA = 90

    /** 外圈必须是干净背景：实测真圆圈 0.0，缩略图误报点 0.468。 */
    private const val OUTER_MAX = 0.15f

    /** 环带至少要有这么多笔画：实测空心环 0.328。 */
    private const val RING_MIN = 0.15f

    /** 八个扇区里最空的那个至少要有这么多笔画，用来排除文字块与偏心点。 */
    private const val SECTOR_MIN = 0.25f

    /** 内圈占比分界：实测未勾选 0.0、已勾选 1.0，取中间偏下。 */
    private const val CORE_CHECKED = 0.20f

    /**
     * 在截图里找「原图」圆圈。
     *
     * @param pixels ARGB_8888 像素数组，长度需 >= w*h
     * @return 找到返回 [Probe]；这一屏没有这个圆圈则返回 null（宁可不点）
     */
    fun locate(pixels: IntArray, w: Int, h: Int): Probe? {
        if (w <= 0 || h <= 0 || pixels.size < w * h) return null
        val r = (w * RADIUS_RATIO).toInt().coerceAtLeast(RADIUS_MIN)
        val yFrom = (h * Y_MIN_RATIO).toInt().coerceIn(0, h - 1)
        val yTo = (h * Y_MAX_RATIO).toInt().coerceIn(0, h - 1)
        val xFrom = (w * X_MIN_RATIO).toInt().coerceIn(0, w - 1)
        val xTo = (w * X_MAX_RATIO).toInt().coerceIn(0, w - 1)
        if (yTo <= yFrom || xTo <= xFrom) return null

        // 背景色：取搜索带最左一列的中位色，避开文字与圆圈。
        val bg = background(pixels, w, xFrom + 2, yFrom, yTo) ?: return null

        // 粗扫：选环带笔画最多的那个（真机实测：正中 0.324 / 偏心 0.258、0.209，
        // 用「最靠左」会选到偏心点，用「笔画最多」才落回圆心）。
        var best: Probe? = null
        var bestRing = 0f
        var y = yFrom
        while (y <= yTo) {
            var x = xFrom
            while (x <= xTo) {
                if (qualifies(pixels, w, h, x, y, r, bg)) {
                    val ring = ratio(pixels, w, h, x, y, r, RING_IN, RING_OUT, bg)
                    if (ring > bestRing) {
                        val core = ratio(pixels, w, h, x, y, r, 0f, CORE_OUT, bg)
                        bestRing = ring
                        best = Probe(x, y, core >= CORE_CHECKED)
                    }
                }
                x += 4
            }
            y += 4
        }
        val coarse = best ?: return null

        // 精修：在粗定位周围 ±(r/2) 内继续找环带笔画最多的点。
        var refined = coarse
        var refinedRing = bestRing
        val span = (r / 2).coerceAtLeast(2)
        for (dy in -span..span) {
            for (dx in -span..span) {
                val cx = coarse.x + dx
                val cy = coarse.y + dy
                if (!qualifies(pixels, w, h, cx, cy, r, bg)) continue
                val ring = ratio(pixels, w, h, cx, cy, r, RING_IN, RING_OUT, bg)
                if (ring > refinedRing) {
                    refinedRing = ring
                    refined = Probe(cx, cy, ratio(pixels, w, h, cx, cy, r, 0f, CORE_OUT, bg) >= CORE_CHECKED)
                }
            }
        }
        return refined
    }

    /** 三层约束全过才算「这是原图圆圈」。 */
    private fun qualifies(
        pixels: IntArray,
        w: Int,
        h: Int,
        cx: Int,
        cy: Int,
        r: Int,
        bg: Triple<Int, Int, Int>,
    ): Boolean {
        if (ratio(pixels, w, h, cx, cy, r, OUTER_IN, OUTER_OUT, bg) > OUTER_MAX) return false
        if (ratio(pixels, w, h, cx, cy, r, RING_IN, RING_OUT, bg) < RING_MIN) return false
        return minSector(pixels, w, h, cx, cy, r, bg) >= SECTOR_MIN
    }

    /** 取搜索带最左侧一列的中位色当作背景。纯黑（截屏没拿到内容）返回 null。 */
    private fun background(pixels: IntArray, w: Int, x: Int, yFrom: Int, yTo: Int): Triple<Int, Int, Int>? {
        val rs = ArrayList<Int>(8)
        val gs = ArrayList<Int>(8)
        val bs = ArrayList<Int>(8)
        var y = yFrom
        while (y <= yTo) {
            val p = pixels[y * w + x]
            rs.add((p shr 16) and 0xFF)
            gs.add((p shr 8) and 0xFF)
            bs.add(p and 0xFF)
            y += 8
        }
        if (rs.isEmpty()) return null
        rs.sort()
        gs.sort()
        bs.sort()
        val m = rs.size / 2
        val bg = Triple(rs[m], gs[m], bs[m])
        if (bg.first <= 4 && bg.second <= 4 && bg.third <= 4) return null
        return bg
    }

    /** 统计以 (cx,cy) 为中心、半径在 [inFrac*r, outFrac*r] 之间的前景占比。 */
    private fun ratio(
        pixels: IntArray,
        w: Int,
        h: Int,
        cx: Int,
        cy: Int,
        r: Int,
        inFrac: Float,
        outFrac: Float,
        bg: Triple<Int, Int, Int>,
    ): Float {
        val rIn = (r * inFrac).toInt()
        val rOut = (r * outFrac).toInt()
        val rIn2 = rIn * rIn
        val rOut2 = rOut * rOut
        var hit = 0
        var total = 0
        for (dy in -rOut..rOut) {
            val py = cy + dy
            if (py < 0 || py >= h) continue
            for (dx in -rOut..rOut) {
                val px = cx + dx
                if (px < 0 || px >= w) continue
                val d2 = dx * dx + dy * dy
                if (d2 < rIn2 || d2 > rOut2) continue
                total++
                if (isForeground(pixels[py * w + px], bg)) hit++
            }
        }
        if (total == 0) return 0f
        return hit.toFloat() / total
    }

    /**
     * 环带按 45° 分八片，返回最空那一片的占比。
     * 圆形环每一片都有笔画；文字笔画总有几个方向是空的。
     */
    private fun minSector(
        pixels: IntArray,
        w: Int,
        h: Int,
        cx: Int,
        cy: Int,
        r: Int,
        bg: Triple<Int, Int, Int>,
    ): Float {
        val rIn = (r * RING_IN).toInt()
        val rOut = (r * RING_OUT).toInt()
        val rIn2 = rIn * rIn
        val rOut2 = rOut * rOut
        val hit = IntArray(8)
        val total = IntArray(8)
        for (dy in -rOut..rOut) {
            val py = cy + dy
            if (py < 0 || py >= h) continue
            for (dx in -rOut..rOut) {
                val px = cx + dx
                if (px < 0 || px >= w) continue
                val d2 = dx * dx + dy * dy
                if (d2 < rIn2 || d2 > rOut2) continue
                // atan2 转 0..7 的扇区号
                val ang = Math.atan2(dy.toDouble(), dx.toDouble())
                val sector = (((ang + Math.PI) / (Math.PI / 4)).toInt()).coerceIn(0, 7)
                total[sector]++
                if (isForeground(pixels[py * w + px], bg)) hit[sector]++
            }
        }
        var min = 1f
        for (i in 0 until 8) {
            if (total[i] == 0) return 0f
            val v = hit[i].toFloat() / total[i]
            if (v < min) min = v
        }
        return min
    }

    private fun isForeground(p: Int, bg: Triple<Int, Int, Int>): Boolean {
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        val d = kotlin.math.abs(r - bg.first) + kotlin.math.abs(g - bg.second) + kotlin.math.abs(b - bg.third)
        return d >= FG_DELTA
    }
}
