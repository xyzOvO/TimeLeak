package com.chengliu.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12-21「很多跳过广告失效」回归。
 *
 * 根因：builtinHit 的中文词表漏了「立即跳过 / 马上跳过」这类高频 CTA，
 * 拿不到 explicitText 硬信号 → 只剩订阅软证据 → 卡在 57 分 MID → WAIT，
 * 只记录不点击。误触防线（safeTarget / businessId / DENY / DecisionCore 升级闸门）
 * 一律不动，这里只补内置词表。
 */
class SkipCtaRegressionTest {

    @Test
    fun commonChineseSkipCtaHitsBuiltin() {
        for (cta in listOf(
            "立即跳过", "马上跳过", "立刻跳过", "跳过 >>", "跳过>>>", "skip now",
        )) {
            assertTrue("高频跳过 CTA 必须命中内置词表：$cta",
                SkipEngine.builtinHit(cta, "", ""))
        }
    }

    @Test
    fun watchOperationsStillNotMistakenForSkip() {
        for (cta in listOf(
            "跳过片头", "跳过此章", "跳过验证", "skip intro", "skip chapter", "关闭弹幕",
        )) {
            assertFalse("观看 / 业务操作不能当成跳过：$cta",
                SkipEngine.builtinHit(cta, "", ""))
        }
    }

    @Test
    fun explicitSkipCtaGetsClickedEndToEnd() {
        // 端到端：文案命中 builtin → explicitText 硬信号 → 决策层自动点击。
        val f = NodeFacts(
            pkg = "com.example.app",
            text = "立即跳过",
            left = 900, top = 120, right = 980, bottom = 200,
            screenW = 1080, screenH = 2400,
            clickable = true, visible = true, inSplash = true, freshWindow = true,
            reason = HitReason.EXPLICIT_TEXT,
            kind = AdKind.SPLASH,
            mode = PolicyMode.FULL,
            safeTarget = SkipEngine.isSafeTarget("立即跳过", ""),
            explicitText = SkipEngine.builtinHit("立即跳过", "", ""),
        )
        val d = DecisionCore.decide(f)
        assertTrue("明确跳过 CTA 应能自动点击：$d", d.action == DecisionAction.CLICK)
    }
}
