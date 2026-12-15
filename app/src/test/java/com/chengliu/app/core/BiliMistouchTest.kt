package com.chengliu.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12-15 B 站播放器误触：订阅规则命中「关闭弹幕 / 更多操作 / 更多」
 * 这类业务控件，57 分 MID 靠 scopedRule 做二次证据升级成 HIGH 后被点击。
 *
 * 订阅规则是软证据（作者未必逐条验证过，源码注释自己也这么写），
 * 和坐标 / 纯推断同类，不能单独把 MID 刷成自动点击。
 */
class BiliMistouchTest {

    /** 复刻观察页那三条记录的原始事实：只有订阅规则，无任何硬信号。 */
    private fun playerNode(text: String, id: String) = NodeFacts(
        pkg = "tv.danmaku.bili",
        text = text,
        id = id,
        left = 900, top = 120, right = 980, bottom = 200,
        screenW = 1080, screenH = 2400,
        clickable = true,
        visible = true,
        inSplash = true,
        freshWindow = true,
        reason = HitReason.SUBSCRIPTION,
        kind = AdKind.SPLASH,
        scopedRule = true,
        // 三条都被点了 → 必然走过升级路径：二次出现 + 订阅规则。
        evidenceRepeat = true,
    )

    @Test
    fun subscriptionRuleCannotAloneUpgradeMidToClick() {
        for (node in listOf(
            playerNode("关闭弹幕", ""),
            playerNode("更多操作", "tv.danmaku.bili:id/more"),
            playerNode("更多", "tv.danmaku.bili:id/more"),
        )) {
            val d = DecisionCore.decide(node)
            assertFalse(
                "播放器业务控件不能被点：${node.label}，实际=${d.action} / ${d.reasons}",
                d.action == DecisionAction.CLICK,
            )
            assertNotEquals(Confidence.HIGH, d.level)
        }
    }

    @Test
    fun playerBusinessLabelsAreNotSafeTargets() {
        assertFalse("关闭弹幕 是播放器开关", SkipEngine.isSafeTarget("关闭弹幕", ""))
        assertFalse("关闭字幕 是播放器开关", SkipEngine.isSafeTarget("关闭字幕", ""))
    }

    @Test
    fun biliMoreIdIsBusinessControl() {
        assertTrue(":id/more 是播放器菜单", SkipSources.businessActionId("tv.danmaku.bili:id/more"))
    }
}
