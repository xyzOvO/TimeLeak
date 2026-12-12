package com.chengliu.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 业务操作栏 id：B 站的 `tv.danmaku.bili:id/action1` 在开屏页当跳过、
 * 在视频页是点赞。只按 id 认它必然点错，所以 id 层先挡一道，
 * 决策层再兜一道硬否决。
 */
class BusinessActionIdTest {

    @Test
    fun recognisesBusinessActionIds() {
        assertTrue(SkipSources.businessActionId("tv.danmaku.bili:id/action1"))
        assertTrue(SkipSources.businessActionId("com.sina.weibo:id/action4"))
        assertTrue(SkipSources.businessActionId("com.example.app:id/like"))
        assertTrue(SkipSources.businessActionId("com.example.app:id/fav"))
        assertTrue(SkipSources.businessActionId("com.example.app:id/share_btn"))
    }

    @Test
    fun leavesAdSkipIdsAlone() {
        assertFalse(SkipSources.businessActionId("tv.danmaku.bili:id/count_down"))
        assertFalse(SkipSources.businessActionId("com.example.app:id/tt_splash_skip_btn"))
        assertFalse(SkipSources.businessActionId("com.example.app:id/skip"))
        assertFalse(SkipSources.businessActionId(""))
    }

    @Test
    fun selfDeclaredSkipIdsAreNotBusiness() {
        // 名字里自己写了跳过 / 关闭的，即使后半段像操作栏也不按业务控件处理，
        // 否则 skip_action1 这种真跳过按钮会被一票否决掉。
        assertFalse(SkipSources.businessActionId("com.example.app:id/skip_action1"))
        assertFalse(SkipSources.businessActionId("com.example.app:id/action2_close"))
        assertFalse(SkipSources.businessActionId("com.example.app:id/dismiss_like"))
        // 但真业务控件不能被豁免扩大化误放：
        assertTrue(SkipSources.businessActionId("tv.danmaku.bili:id/action1"))
    }

    @Test
    fun sdkHitIgnoresBusinessIds() {
        // 名字里就算带了 skip 字样，业务操作栏也不当广告控件。
        assertFalse(SkipSources.sdkHit("com.example.app:id/action1_skip"))
    }

    @Test
    fun decideRejectsBusinessControlEvenWithEveryOtherSignal() {
        // 2026-12-12 B 站实测那条 79 分记录的原始事实：文字「2」、描述里写着跳过、
        // 开屏窗内、窄控件、可点、带数字 —— 除了 businessId 全都齐了。
        val d = DecisionCore.decide(
            NodeFacts(
                pkg = "tv.danmaku.bili",
                text = "2",
                desc = "跳过广告",
                id = "tv.danmaku.bili:id/action1",
                left = 880, top = 100, right = 960, bottom = 180,
                screenW = 1080, screenH = 2400,
                clickable = true,
                visible = true,
                inSplash = true,
                reason = HitReason.EXPLICIT_TEXT,
                kind = AdKind.SPLASH,
                explicitText = true,
                businessId = true,
            ),
        )
        assertEquals(Confidence.LOW, d.level)
        assertEquals(DecisionAction.SKIP, d.action)
        assertFalse(d.policyAllowed)
        assertTrue(d.reasons.any { it.contains("业务操作栏") })
    }

    @Test
    fun sameFactsWithoutBusinessFlagWouldHaveClicked() {
        // 反向断言：没有这道否决时它确实是 79 分高置信度 —— 说明修的是真原因，
        // 不是靠别的减分顺手压下去的。
        val d = DecisionCore.decide(
            NodeFacts(
                pkg = "tv.danmaku.bili",
                text = "2",
                desc = "跳过广告",
                id = "tv.danmaku.bili:id/action1",
                left = 880, top = 100, right = 960, bottom = 180,
                screenW = 1080, screenH = 2400,
                clickable = true,
                visible = true,
                inSplash = true,
                reason = HitReason.EXPLICIT_TEXT,
                kind = AdKind.SPLASH,
                explicitText = true,
            ),
        )
        assertEquals(79, d.score)
        assertEquals(Confidence.HIGH, d.level)
    }
}
