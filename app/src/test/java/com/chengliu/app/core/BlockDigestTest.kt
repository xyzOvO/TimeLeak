package com.chengliu.app.core

import com.chengliu.app.data.ServiceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 拦截记录的查询与统计口径。
 *
 * 这一层会被人拿来当证据（「到底拦了哪些域名、各分类多少次」），所以口径必须
 * 只有一份实现、只按纯函数算，页面不参与统计。
 */
class BlockDigestTest {

    private fun hit(
        name: String,
        owner: String = "某公司",
        kind: ServiceKind = ServiceKind.AD,
        domains: List<String> = emptyList(),
        count: Long = 1,
        key: String = "svc:$name",
        recognition: Recognition = Recognition.CONFIRMED,
        rule: String = "example.com",
        match: String = "",
    ) = BlockHit(
        key = key,
        name = name,
        owner = owner,
        kind = kind,
        what = "它做什么",
        why = "为什么拦",
        domains = domains,
        count = count,
        lastAt = 0L,
        source = RuleSource.BUILTIN,
        origin = "内置规则",
        rule = rule,
        recognition = recognition,
        match = match,
    )

    @Test
    fun summarizeByRecognition() {
        val hits = listOf(
            hit("A", recognition = Recognition.CONFIRMED, count = 5),
            hit("B", recognition = Recognition.INFERRED, count = 3),
            hit("C", recognition = Recognition.UNKNOWN, count = 2),
        )
        val s = BlockDigest.summarize(hits)
        assertEquals(
            listOf(Recognition.CONFIRMED to 5L, Recognition.INFERRED to 3L, Recognition.UNKNOWN to 2L),
            s.byRecognition,
        )
    }

    @Test
    fun searchMatchesRuleAndMatch() {
        val a = hit("A", rule = "||ads.track.com^")
        val b = hit("B", match = "beacon")
        assertEquals(a, BlockDigest.search(listOf(a, b), "ads.track").single())
        assertEquals(b, BlockDigest.search(listOf(a, b), "beacon").single())
    }

    @Test
    fun summarizeCountsByKind() {
        val hits = listOf(
            hit("A", kind = ServiceKind.AD, count = 5),
            hit("B", kind = ServiceKind.AD, count = 3),
            hit("C", kind = ServiceKind.TRACK, count = 2),
        )
        val s = BlockDigest.summarize(hits)
        assertEquals(10L, s.total)
        assertEquals(3, s.services)
        assertEquals(listOf(ServiceKind.AD to 8L, ServiceKind.TRACK to 2L), s.byKind)
    }

    @Test
    fun summarizeKeepsOnlyPositiveKinds() {
        val hits = listOf(hit("A", kind = ServiceKind.AD, count = 4))
        val s = BlockDigest.summarize(hits)
        assertTrue(s.byKind.none { it.second <= 0L })
        assertEquals(1, s.byKind.size)
    }

    @Test
    fun domainCountSumsPerService() {
        val hits = listOf(
            hit("A", domains = listOf("a.com", "b.com")),
            hit("B", domains = listOf("c.com")),
            hit("C"),
        )
        assertEquals(3, BlockDigest.domainCount(hits))
        assertEquals(3, BlockDigest.summarize(hits).domains)
    }

    @Test
    fun searchMatchesDomain() {
        val hits = listOf(
            hit("A", domains = listOf("ad.example.com")),
            hit("B", domains = listOf("stats.example.org")),
        )
        val r = BlockDigest.search(hits, "ad.example")
        assertEquals(1, r.size)
        assertEquals("A", r[0].name)
    }

    @Test
    fun searchMatchesNameAndOwner() {
        val hits = listOf(
            hit("广告联盟", owner = "某广告公司"),
            hit("埋点", owner = "某统计平台"),
        )
        assertEquals(1, BlockDigest.search(hits, "联盟").size)
        assertEquals(1, BlockDigest.search(hits, "统计平台").size)
        assertEquals(0, BlockDigest.search(hits, "查不到的词").size)
    }

    @Test
    fun searchFiltersByKind() {
        val hits = listOf(
            hit("A", kind = ServiceKind.AD),
            hit("B", kind = ServiceKind.TRACK),
        )
        assertEquals(1, BlockDigest.search(hits, "", ServiceKind.TRACK).size)
        assertEquals(2, BlockDigest.search(hits, "", null).size)
    }

    @Test
    fun blankQueryKeepsEverything() {
        val hits = listOf(hit("A"), hit("B"))
        assertEquals(2, BlockDigest.search(hits, "   ").size)
    }

    @Test
    fun domainLabelReadsNaturally() {
        assertEquals("暂无域名", BlockDigest.domainLabel(hit("A")))
        assertEquals("a.com", BlockDigest.domainLabel(hit("A", domains = listOf("a.com"))))
        assertEquals(
            "共 2 个域名",
            BlockDigest.domainLabel(hit("A", domains = listOf("a.com", "b.com"))),
        )
    }
}
