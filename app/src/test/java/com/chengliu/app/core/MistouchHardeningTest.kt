package com.chengliu.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12-15 全量误触审计的回归锁。
 *
 * B 站「关闭弹幕 / 更多」误触修完后，四个维度（文案 / id / 评分 / 订阅）
 * 各自又找到同源漏网：业务控件或软证据绕过闸门被当广告点。这里把确认属实
 * 的每条都写成断言，先 RED 再 GREEN，防止以后改判据时悄悄退化。
 */
class MistouchHardeningTest {

    // ---------- id 维度：BUSINESS_ID 词表缺口 + BUSINESS_EXEMPT 扩大化 ----------

    @Test
    fun strongBusinessWordsBeatSkipExempt() {
        // 名字带 skip/close 修饰也还是业务控件：设置页「跳过引导」、
        // 广告位设置面板 —— 点了是改用户设置，不是跳广告。
        assertTrue(SkipSources.businessActionId("com.x:id/skip_btn_settings"))
        assertTrue(SkipSources.businessActionId("com.x:id/close_ad_settings"))
        // SDK 判据也不能被同样的方式骗过去。
        assertFalse(SkipSources.sdkHit("com.x:id/skip_btn_settings"))
        assertFalse(SkipSources.sdkCloseHit("com.x:id/close_ad_settings"))
    }

    @Test
    fun businessIdVocabularyCoversPlayerAndMenu() {
        assertTrue(SkipSources.businessActionId("tv.danmaku.bili:id/menu"))
        assertTrue(SkipSources.businessActionId("com.x:id/dislike"))
        assertTrue(SkipSources.businessActionId("com.x:id/action10"))
        // 播放器切集只在 SDK 层被挡，订阅层也要挡（同源漏网）。
        assertTrue(SkipSources.businessActionId("com.x:id/next_episode"))
        assertFalse(SkipSources.sdkHit("com.x:id/next_episode"))
    }

    @Test
    fun camelCaseBusinessIdIsRecognised() {
        // 部分 App 的 view id 用驼峰，lowercase 后词边界丢失。
        assertTrue(SkipSources.businessActionId("com.x:id/moreBtn"))
        assertTrue(SkipSources.businessActionId("com.x:id/btnSettings"))
    }

    @Test
    fun genuineSkipIdsStayUnaffected() {
        // 回归：B 站真跳过按钮与豁免语义不能被新判据破坏。
        assertFalse(SkipSources.businessActionId("com.example.app:id/skip_action1"))
        assertFalse(SkipSources.businessActionId("com.example.app:id/action2_close"))
        assertFalse(SkipSources.businessActionId("com.example.app:id/tt_splash_skip_btn"))
    }

    // ---------- 订阅维度：全局组混入 scopedHit / class 排除失效 ----------

    private fun loadGlobalSkipRule() {
        val gkd = """{"globalGroups":[{"matchTime":60000,"rules":[{"matches":"[text*=\"跳过\"]"}]}]}"""
        SkipEngine.ensureLoaded(gkd, "")
    }

    @Test
    fun globalRuleDoesNotImpersonateScopedRule() {
        loadGlobalSkipRule()
        // 全局组只该走 globalHit 弱证据，不能混进 scopedHit 当带包名强证据。
        assertNull(
            "全局规则不应出现在 scopedHit",
            SkipEngine.scopedHit("tv.danmaku.bili", null, "跳过", "", "", 3000L),
        )
        assertTrue(
            "全局规则应照常计入 globalRule",
            SkipEngine.globalHit("跳过", "", "", 3000L),
        )
    }

    private fun loadClassExcludedRule() {
        val gkd = """{"apps":[{"id":"com.demo","groups":[{"matchTime":9000,"rules":[
            {"matches":"[text*=\"跳过\"]","excludeMatches":"[name=\"PlayerMenuView\"]"}
        ]}]}]}"""
        SkipEngine.ensureLoaded(gkd, "")
    }

    @Test
    fun classBasedExcludeIsHonoured() {
        loadClassExcludedRule()
        // 作者用 class 排除玩家菜单；排除侧不该被 CLASS_HINT 白名单过滤丢掉。
        assertNull(
            "命中 class 排除就不该点",
            SkipEngine.scopedHit("com.demo", null, "跳过", "", "", 1000L, "PlayerMenuView"),
        )
        assertEquals(
            "没有排除的同类节点照常命中",
            SkipEngine.Action.CLICK,
            SkipEngine.scopedHit("com.demo", null, "跳过", "", "", 1000L, "SomeAdView"),
        )
    }

    // ---------- 文案维度：isSafeTarget 只看单字段 ----------

    @Test
    fun safeTargetChecksDescEvenWhenTextIsSafe() {
        // text 是短安全词、desc 藏着业务文案时，DESC 维度同样要查 DENY。
        assertFalse(SkipEngine.isSafeTarget("跳过", "跳过片头"))
        assertFalse(SkipEngine.isSafeTarget("更多", "关闭弹幕"))
        assertTrue(SkipEngine.isSafeTarget("跳过", ""))
    }

    @Test
    fun englishWatchOperationsAreNotSkip() {
        // Skip Intro / Skip Chapter 是正片观看操作，不是广告跳过。
        assertFalse(SkipEngine.builtinHit("Skip Intro", "", ""))
        assertFalse(SkipEngine.builtinHit("Skip Chapter", "", ""))
        assertFalse(SkipEngine.isSafeTarget("Skip Intro", ""))
        // 回归：单词 skip / 数字倒计时仍照常识别。
        assertTrue(SkipEngine.builtinHit("跳过", "", ""))
        assertTrue(SkipEngine.builtinHit("Skip 5", "", ""))
    }

    @Test
    fun adSettingsSuffixIsNotAdClose() {
        // 「关闭广告 + 业务后缀」是设置项，DENY 要在 DecisionCore 硬否决层兜住。
        assertFalse(SkipEngine.isSafeTarget("关闭广告推荐", ""))
        assertFalse(SkipEngine.isSafeTarget("关闭广告设置", ""))
        assertFalse(SkipEngine.isSafeTarget("关闭评论", ""))
        assertTrue(SkipEngine.isSafeTarget("跳过", ""))
    }

    private fun assertNull(msg: String, v: Any?) = org.junit.Assert.assertNull(msg, v)
}
