package com.chengliu.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 「原图」圆圈像素判据的回归测试。
 *
 * 合成图尺寸照真机（1080×2400），圆心照真机实测 (488, 2323)、半径 24，
 * 底色用深色模式下的底部栏灰。这些数字不是随手编的：判据的比例阈值就是
 * 从这组真机数据反推出来的。
 */
class OriginalCircleTest {

    private val w = 1080
    private val h = 2400
    private val cx = 488
    private val cy = 2323
    private val r = 24

    private val darkBg = 0xFF282828.toInt()
    private val white = 0xFFFFFFFF.toInt()

    private fun blank(bg: Int) = IntArray(w * h) { bg }

    private fun putRing(px: IntArray, bg: Int, cx: Int, cy: Int, rad: Int, thick: Int, color: Int) {
        for (y in cy - rad - thick..cy + rad + thick) {
            if (y < 0 || y >= h) continue
            for (x in cx - rad - thick..cx + rad + thick) {
                if (x < 0 || x >= w) continue
                val d = hypot((x - cx).toDouble(), (y - cy).toDouble())
                if (d >= rad - thick / 2.0 && d <= rad + thick / 2.0) px[y * w + x] = color
            }
        }
    }

    private fun putCheck(px: IntArray, cx: Int, cy: Int, color: Int) {
        line(px, cx - 10, cy + 1, cx - 2, cy + 9, color)
        line(px, cx - 2, cy + 9, cx + 11, cy - 10, color)
    }

    private fun line(px: IntArray, x0: Int, y0: Int, x1: Int, y1: Int, color: Int) {
        val steps = maxOf(abs(x1 - x0), abs(y1 - y0)).coerceAtLeast(1)
        for (i in 0..steps) {
            val x = x0 + (x1 - x0) * i / steps
            val y = y0 + (y1 - y0) * i / steps
            for (dy in -1..1) for (dx in -1..1) {
                val py = y + dy
                val pxx = x + dx
                if (py in 0 until h && pxx in 0 until w) px[py * w + pxx] = color
            }
        }
    }

    @Test
    fun emptyRingIsUnchecked() {
        val px = blank(darkBg)
        putRing(px, darkBg, cx, cy, r, 3, white)
        val probe = OriginalCircle.locate(px, w, h)
        assertNotNull("空心环必须能被认出来", probe)
        probe!!
        assertTrue("圆心 x 偏差过大: ${probe.x}", abs(probe.x - cx) <= 8)
        assertTrue("圆心 y 偏差过大: ${probe.y}", abs(probe.y - cy) <= 8)
        assertEquals("空心环应判未勾选", false, probe.checked)
    }

    @Test
    fun ringWithCheckIsChecked() {
        val px = blank(darkBg)
        putRing(px, darkBg, cx, cy, r, 3, white)
        putCheck(px, cx, cy, white)
        val probe = OriginalCircle.locate(px, w, h)
        assertNotNull(probe)
        probe!!
        assertEquals("环里有对勾应判已勾选", true, probe.checked)
        assertTrue("圆心 x 偏差过大: ${probe.x}", abs(probe.x - cx) <= 8)
    }

    @Test
    fun lightThemeStillWorks() {
        // 浅色模式：浅底深笔画，判据不能写死「白」。
        val lightBg = 0xFFF2F2F2.toInt()
        val ink = 0xFF303030.toInt()
        val px = blank(lightBg)
        putRing(px, lightBg, cx, cy, r, 3, ink)
        val probe = OriginalCircle.locate(px, w, h)
        assertNotNull("浅色主题下也要能认出圆圈", probe)
        probe!!
        assertEquals("浅色主题下空心环同样判未勾选", false, probe.checked)
    }

    @Test
    fun textBlockIsNotMistakenForCircle() {
        // 只有「原图」两个字的实心笔画、没有圆圈时，必须返回 null 而不是误点。
        val px = blank(darkBg)
        val tx = 540
        val ty = cy
        for (y in ty - 14..ty + 14) {
            for (x in tx - 40..tx + 40) {
                // 竖向笔画
                if (x in tx - 30..tx - 24 || x in tx - 2..tx + 4 || x in tx + 26..tx + 32) {
                    px[y * w + x] = white
                }
            }
        }
        assertNull("实心文字块不能被当成圆圈", OriginalCircle.locate(px, w, h))
    }

    @Test
    fun blankScreenReturnsNull() {
        val px = IntArray(w * h) { 0 }
        assertNull("全黑截屏必须放弃", OriginalCircle.locate(px, w, h))
    }

    @Test
    fun tooSmallBufferReturnsNull() {
        assertNull(OriginalCircle.locate(IntArray(10), w, h))
        assertNull(OriginalCircle.locate(IntArray(w * h), 0, h))
    }
}
