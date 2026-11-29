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
}
