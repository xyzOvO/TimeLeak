package com.chengliu.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleEngineTest {

    @Test
    fun parseSupportsCommonSubscriptionFormats() {
        val text = """
            # 注释
            ||Ads.Example.com^
            0.0.0.0 tracker.example.net
            DOMAIN-SUFFIX,metrics.example.org,REJECT
            - 'plain.example.io'
            @@||good.example.com^
            ! 注释
        """.trimIndent()
        val p = RuleParser.parseBoth(text)
        assertTrue(p.blocked.contains("ads.example.com"))
        assertTrue(p.blocked.contains("tracker.example.net"))
        assertTrue(p.blocked.contains("metrics.example.org"))
        assertTrue(p.blocked.contains("plain.example.io"))
        assertTrue(p.allowed.contains("good.example.com"))
    }

    @Test
    fun engineWalksSubdomainsAndAllowlistWins() {
        val e = RuleEngine()
        e.replace(listOf("example.com"), emptyList(), emptyList(), listOf("ok.example.com"))
        assertNotNull(e.decide("ads.example.com"))
        assertNull(e.decide("sub.ok.example.com"))
        assertNull(e.decide("other.com"))
        assertTrue(e.isAllowed("deep.ok.example.com"))
        assertFalse(e.isAllowed("ads.example.com"))
    }

    @Test
    fun publicSuffixIsNotTreatedAsRule() {
        val e = RuleEngine()
        e.replace(listOf("com"), emptyList(), emptyList(), emptyList())
        assertNull(e.decide("google.com"))
    }

    @Test
    fun normalizeRejectsNonDomains() {
        assertNull(normalizeDomain("1.2.3.4"))
        assertNull(normalizeDomain("localhost"))
        assertNull(normalizeDomain("a b.com"))
        assertNull(normalizeDomain("http://x.com"))
        assertEquals("ads.example.com", normalizeDomain("||Ads.Example.com^"))
    }

    @Test
    fun prefixWildcardMatchesOnlySubdomains() {
        val e = RuleEngine()
        e.replace(listOf("*.mmstat.com"), emptyList(), emptyList(), emptyList())
        // 子域命中；主域与无关域不能命中——旧实现剥掉 *. 会把主域也拦掉
        assertNotNull(e.decide("a.mmstat.com"))
        assertNull(e.decide("mmstat.com"))
        assertNull(e.decide("other.com"))
    }

    @Test
    fun embeddedWildcardRulesAreKept() {
        val e = RuleEngine()
        e.replace(listOf("adserver.*", "ad-*.com", "log.*.hunantv.com"), emptyList(), emptyList(), emptyList())
        // 旧实现字符集不含 *，这三条会被静默丢弃
        assertNotNull(e.decide("adserver.tracker.cn"))
        assertNotNull(e.decide("ad-foo.com"))
        assertNotNull(e.decide("log.xyz.hunantv.com"))
        assertNull(e.decide("normal.example.com"))
    }

    @Test
    fun wildcardAllowlistWinsOverBlock() {
        val e = RuleEngine()
        e.replace(listOf("360.cn"), emptyList(), emptyList(), listOf("profile*.se.360.cn", "tongji.*kuwo.cn"))
        assertNull(e.decide("profileabc.se.360.cn"))
        assertNull(e.decide("tongji.xyz.kuwo.cn"))
        // 没有命中放行通配的子域仍然按拦截走
        assertNotNull(e.decide("ads.se.360.cn"))
    }

    @Test
    fun allowlistIsTransitiveToSubdomains() {
        val e = RuleEngine()
        e.replace(listOf("example.com"), emptyList(), emptyList(), listOf("good.example.com"))
        // UI 承诺「放行始终优先于拦截」：放行父域后子域也必须放行
        assertNull(e.decide("ads.good.example.com"))
        assertNull(e.decide("deep.nested.good.example.com"))
        assertTrue(e.isAllowed("ads.good.example.com"))
    }

    @Test
    fun sourceIsReportedCorrectly() {
        val e = RuleEngine()
        e.replace(listOf("builtin.example"), listOf("custom.example"), listOf("sub.example"), emptyList())
        assertEquals(RuleSource.BUILTIN, e.decide("a.builtin.example")?.source)
        assertEquals(RuleSource.CUSTOM, e.decide("custom.example")?.source)
        assertEquals(RuleSource.SUBSCRIPTION, e.decide("x.sub.example")?.source)
    }

    // ---- 2026-12-01 全量审计修复回归 ----

    @Test
    fun singleStarWildcardStillMatches() {
        // 修多星上限/DOMAIN-KEYWORD 后，原有单星命中语义必须一字不差
        val e = RuleEngine()
        e.replace(listOf("adserver.*", "ad-*.com", "log.*.hunantv.com"), emptyList(), emptyList(), emptyList())
        assertNotNull(e.decide("adserver.tracker.cn"))
        assertNotNull(e.decide("ad-foo.com"))
        assertNotNull(e.decide("log.xyz.hunantv.com"))
        assertNull(e.decide("normal.example.com"))
    }

    @Test
    fun manyStarWildcardIsDroppedInsteadOfBacktracking() {
        // BUG-1：* 编译成 .* 且无数量上限，多星规则在热路径上形成回溯面。
        // 修法：超过阈值直接丢弃（少拦优于误拦 + 卡死 DNS）。
        val e = RuleEngine()
        e.replace(listOf("a*a*a*a*a*a*a*a*a*b.com"), emptyList(), emptyList(), emptyList())
        assertNull(e.decide("aaaaaaaaaa.com"))
        assertNull(e.decide("axaxaxaxaxaxaxaxab.com"))
    }

    @Test
    fun prefixWildcardReportsItsRealSource() {
        // BUG-3：*.foo.com 命中一律上报 BUILTIN，自定义/订阅来源被吞
        val custom = RuleEngine()
        custom.replace(emptyList(), listOf("*.custom.example"), emptyList(), emptyList())
        assertEquals(RuleSource.CUSTOM, custom.decide("a.custom.example")?.source)
        val sub = RuleEngine()
        sub.replace(emptyList(), emptyList(), listOf("*.sub.example"), emptyList())
        assertEquals(RuleSource.SUBSCRIPTION, sub.decide("a.sub.example")?.source)
    }

    @Test
    fun domainKeywordBecomesContainsWildcard() {
        // BUG-5：DOMAIN-KEYWORD 被通用 DOMAIN 分支吞成精确域名，语义从「包含」降级为「等于」
        val parsed = RuleParser.toDomain("DOMAIN-KEYWORD,doubleclick.net")
        assertEquals("*doubleclick.net*", parsed)
        val e = RuleEngine()
        e.replace(listOf(parsed!!), emptyList(), emptyList(), emptyList())
        assertNotNull(e.decide("ads.doubleclick.net"))
        assertNotNull(e.decide("doubleclick.net"))
    }

    @Test
    fun keywordWithoutDotIsRejected() {
        assertNull(RuleParser.toDomain("DOMAIN-KEYWORD,ad"))
    }

    @Test
    fun parseBothReportsSkippedLineNumbers() {
        // OPT-3：非法行静默丢弃，订阅格式变了只能看到总数变化，无法定位到行
        val text = """
            ||good.example.com^
            # 注释
            PROCESS-NAME,ad.exe
            a b.com
            ||also-good.example.org^
        """.trimIndent()
        val p = RuleParser.parseBoth(text)
        assertTrue(p.blocked.contains("good.example.com"))
        assertTrue(p.blocked.contains("also-good.example.org"))
        assertTrue(p.skipped.contains(3)) // PROCESS-NAME 非域名规则
        assertTrue(p.skipped.contains(4)) // a b.com 含空格，非法
        assertFalse(p.skipped.contains(2)) // 注释行是预期跳过，不算解析失败
        assertFalse(p.skipped.contains(1))
        assertFalse(p.skipped.contains(5))
    }
}
