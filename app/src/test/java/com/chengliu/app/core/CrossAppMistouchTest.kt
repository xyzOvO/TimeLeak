package com.chengliu.app.core

import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 跨 App 复用性回归：2026-12-15 的 B 站误触修复全在 core 公共判据里
 * （评分闸门 / DENY 词表 / 业务 id 表），所有 App 走同一条 click()→decide() 链。
 *
 * 本测试模拟「订阅规则命中 + 开屏窗 + 二次证据」这一最危险组合，
 * 覆盖多家 App 的播放器开关 / 业务菜单文案，验证任何一家都不会被点。
 * 只要评分闸门那道修复在，纯订阅软证据就升不成 HIGH —— 这是全局复用的核心。
 */
class CrossAppMistouchTest {

    private fun subscriptionCandidate(pkg: String, text: String, id: String) = NodeFacts(
        pkg = pkg,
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
        safeTarget = SkipEngine.isSafeTarget(text, ""),
        scopedRule = true,
        // 最危险组合：同一目标二次出现，证据没变强
        evidenceRepeat = true,
    )

    @Test
    fun noBusinessControlGetsClickedAcrossApps() {
        // 三元组：包名 / 文案 / id（id 为空模拟自绘或读不到 id 的版本）
        val cases = listOf(
            Triple("tv.danmaku.bili", "关闭弹幕", ""),
            Triple("tv.danmaku.bili", "更多操作", "tv.danmaku.bili:id/more"),
            Triple("com.tencent.qqlive", "关闭弹幕", ""),
            Triple("com.youku.phone", "更多", "com.youku.phone:id/more"),
            Triple("com.example.player", "倍速", ""),
            Triple("com.example.app", "更多操作", ""), // id 读不到，纯文案兜底
        )
        for ((pkg, text, id) in cases) {
            val d = DecisionCore.decide(subscriptionCandidate(pkg, text, id))
            assertFalse(
                "$pkg / $text 不应被点：${d.action} score=${d.score} reasons=${d.reasons}",
                d.action == DecisionAction.CLICK,
            )
        }
    }

    @Test
    fun genuineAdSkipStillClicksAfterFix() {
        // 反向保护：评分闸门收紧不能误伤真广告。带硬信号（SDK 关闭控件）
        // 的明确跳过，即使同样走二次证据，也必须照常点。
        val f = NodeFacts(
            pkg = "com.example.app",
            text = "跳过",
            id = "com.example.app:id/tt_splash_skip_btn",
            left = 900, top = 120, right = 980, bottom = 200,
            screenW = 1080, screenH = 2400,
            clickable = true, visible = true, inSplash = true,
            reason = HitReason.SDK_ID, kind = AdKind.SPLASH,
            sdkClose = true,
            explicitText = true,
            evidenceRepeat = true,
        )
        val d = DecisionCore.decide(f)
        assertFalse("真广告跳过不应被误挡：${d.reasons}", d.action != DecisionAction.CLICK)
    }
}
