package com.chengliu.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Edge 翻译气泡关闭键的第二种形态：ID 为空，只剩 desc「关闭按钮」。
 *
 * 2026-12-15 真机记录 2：`builtin:关闭` 拿到「明确跳过 / 关闭文案 +45」+ 四角 +12
 * 共 88 分被自动点击。ID 为空时 isSystemUiClose 盖不到它 —— 这是真漏网路径。
 *
 * 「关闭 / 关闭按钮 / close」是通用关闭键措辞，不是跳过广告。只有带广告 SDK id
 * 或写着「关闭广告」这类明确文案才放行。纯图标「×」不在此列（真开屏靠它跳过）。
 */
class EdgeCloseLabelTest {

    @Test
    fun bareCloseDescIsNotAd() {
        assertTrue(SkipSources.isBareCloseLabel("", "关闭按钮", ""))
        assertTrue(SkipSources.isBareCloseLabel("关闭", "", ""))
        assertTrue(SkipSources.isBareCloseLabel("", "close button", ""))
    }

    @Test
    fun explicitAdTextStillPasses() {
        assertFalse(SkipSources.isBareCloseLabel("关闭广告", "", ""))
        assertFalse(SkipSources.isBareCloseLabel("", "跳过广告", ""))
    }

    @Test
    fun adSdkIdStillPasses() {
        assertFalse(SkipSources.isBareCloseLabel("", "关闭按钮", "com.example:id/tt_splash_close"))
        assertFalse(SkipSources.isBareCloseLabel("", "关闭按钮", "com.example:id/gdt_close"))
    }

    @Test
    fun iconCrossIsNotBareCloseText() {
        // 纯图标跳过按钮靠四角 + 圆倒计时判据，不能被这条拦掉。
        assertFalse(SkipSources.isBareCloseLabel("×", "", ""))
        assertFalse(SkipSources.isBareCloseLabel("", "✕", ""))
    }

    @Test
    fun decisionCoreRejectsBareClose() {
        val f = NodeFacts(
            text = "",
            desc = "关闭按钮",
            id = "",
            reason = HitReason.EXPLICIT_TEXT,
            kind = AdKind.SPLASH,
            explicitText = true,
            bareCloseLabel = true,
            corner = true,
        )
        val d = DecisionCore.decide(f)
        assertFalse("裸关闭措辞不允许自动点击", d.action == DecisionAction.CLICK)
        assertFalse(d.policyAllowed)
    }
}
