package com.chengliu.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 文字记忆：给没有 resource-id 的跳过按钮（腾讯视频那类）留的加速线索。
 */
class HitMemoryTest {

    @Test
    fun rememberTextStoresNormalizedPosition() {
        HitMemory.clear()
        HitMemory.rememberText("com.example.app", "跳过", 909, 127, 1080, 2400)

        val hint = HitMemory.textHintFor("com.example.app")
        assertNotNull(hint)
        assertEquals("跳过", hint!!.text)
        assertEquals(909f / 1080f, hint.cxPct, 0.0001f)
        assertEquals(127f / 2400f, hint.cyPct, 0.0001f)
        HitMemory.clear()
    }

    @Test
    fun longTextIsIgnored() {
        HitMemory.clear()
        // 广告主自己的标题会换素材，记住它只会误导下一轮。
        HitMemory.rememberText("com.example.app", "点击跳转详情页面或第三方应用", 10, 10, 1080, 2400)
        assertNull(HitMemory.textHintFor("com.example.app"))
        HitMemory.clear()
    }

    @Test
    fun emptyScreenSizeDoesNotRecord() {
        HitMemory.clear()
        HitMemory.rememberText("com.example.app", "跳过", 100, 100, 0, 0)
        assertNull(HitMemory.textHintFor("com.example.app"))
        HitMemory.clear()
    }

    @Test
    fun unknownPackageHasNoHint() {
        HitMemory.clear()
        assertNull(HitMemory.textHintFor("com.never.seen"))
        HitMemory.clear()
    }

    @Test
    fun clearWipesBothMemoryKinds() {
        HitMemory.clear()
        HitMemory.remember("com.example.app", "com.example.app:id/skip", "跳过")
        HitMemory.rememberText("com.example.app", "关闭", 100, 200, 1080, 2400)

        HitMemory.clear()

        assertNull(HitMemory.viewIdFor("com.example.app"))
        assertNull(HitMemory.textHintFor("com.example.app"))
    }

    @Test
    fun viewIdIsRememberedTogetherWithItsText() {
        HitMemory.clear()
        HitMemory.remember("com.example.app", "com.example.app:id/skip", "跳过")

        val entry = HitMemory.entryFor("com.example.app")
        assertNotNull(entry)
        assertEquals("com.example.app:id/skip", entry!!.viewId)
        assertEquals("跳过", entry.text)
        HitMemory.clear()
    }

    @Test
    fun nonSkipTextIsNotRemembered() {
        HitMemory.clear()
        // B 站视频页的 :id/action1 文字是点赞数「74」。拿它当锚点，
        // 下次同 id 的控件会被判成「上次点过的那个」，62 分直接过线。
        HitMemory.remember("com.example.app", "tv.danmaku.bili:id/action1", "74")
        assertNull(HitMemory.entryFor("com.example.app"))
        HitMemory.clear()
    }

    @Test
    fun nonSkipTextAlsoClearsStaleEntry() {
        HitMemory.clear()
        HitMemory.remember("com.example.app", "com.example.app:id/skip", "跳过")
        HitMemory.remember("com.example.app", "tv.danmaku.bili:id/action1", "74")
        // 后一条不记，前一条也不能留：这一页已经证明同 id 会串到别的控件上。
        assertNull(HitMemory.entryFor("com.example.app"))
        HitMemory.clear()
    }
}
