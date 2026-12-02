package com.chengliu.app.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 观察包组装：中性快照 → ObservationPackage。
 * 只验行为，不验常量；期望值全部 hand-derived。
 */
class ObservationBuilderTest {

    private fun dnsSnapshot(
        key: String = "svc:广告 SDK",
        domains: List<String> = listOf("ads.foo.tracker.net"),
        count: Long = 7,
        recognition: String = "CONFIRMED",
        match: String = "",
        rule: String = "tracker.net",
        source: String = "SUBSCRIPTION",
    ) = DnsHitSnapshot(
        key = key, name = "广告 SDK", owner = "某公司", kind = "AD",
        what = "做什么", why = "为什么拦", domains = domains, count = count,
        lastAt = 0L, source = source, origin = "内置规则", evidence = "",
        rule = rule, recognition = recognition, match = match,
    )

    private fun scanSnapshot(
        pkg: String = "com.example.thirdparty",
        result: String = "HIT",
    ) = ScanSnapshot(
        at = 1000L, pkg = pkg, appLabel = "某个第三方应用", nodes = 71,
        candidates = 3, stage = "SPLASH", result = result, note = "",
        costMs = 12, treeMs = 9, rootMs = 4, verifyMs = 0,
        fast = true, idMs = 2,
    )

    private fun input(
        dns: List<DnsHitSnapshot> = emptyList(),
        scan: List<ScanSnapshot> = emptyList(),
        profile: String = "standard",
    ) = BuilderInput(
        dnsHits = dns, scanBeats = scan,
        genInfo = GenInfo(appVersion = "1.8.2", versionCode = 40, buildType = "release"),
        generatedAt = "2026-12-02T10:41:12+08:00",
        packageId = "pkg-test-0001",
        redactionProfile = profile,
    )

    @Test
    fun dnsMapsVerdictBucketAndCount() {
        val pkg = ObservationBuilder.build(input(dns = listOf(dnsSnapshot())))
        val o = pkg.dnsObservations[0]
        assertNull(o.eventId)
        assertEquals("dns_block", o.eventKind)
        assertEquals("tracker.net", o.verdict.rule)
        assertEquals("SUBSCRIPTION", o.verdict.source)
        assertEquals("svc:广告 SDK", o.bucket.refId)
        assertEquals("aggregate_ref", o.bucket.refType)
        assertEquals(7L, o.count)
        assertTrue(o.aggregated)
        assertEquals(7L, o.mergedCount)
    }

    @Test
    fun dnsRecognitionInferredBecomesRootGuess() {
        val pkg = ObservationBuilder.build(input(dns = listOf(dnsSnapshot(recognition = "INFERRED"))))
        assertEquals("ROOT_GUESS", pkg.dnsObservations[0].verdict.recognition)
    }

    @Test
    fun dnsEmptyMatchBecomesNull() {
        val pkg = ObservationBuilder.build(input(dns = listOf(dnsSnapshot(match = ""))))
        assertNull(pkg.dnsObservations[0].verdict.match)
    }

    @Test
    fun dnsTargetIsLowercasedFirstDomain() {
        val pkg = ObservationBuilder.build(input(dns = listOf(dnsSnapshot(domains = listOf("ADS.Foo.TRACKER.net")))))
        assertEquals("ads.foo.tracker.net", pkg.dnsObservations[0].target.refId)
        assertEquals("target_ref", pkg.dnsObservations[0].target.refType)
        assertEquals("domain", pkg.dnsObservations[0].target.refKind)
    }

    @Test
    fun scanMapsStageFieldsAndKeepsPackageStandard() {
        val pkg = ObservationBuilder.build(input(scan = listOf(scanSnapshot())))
        val o = pkg.a11yObservations[0]
        assertEquals("scan", o.stage)
        assertEquals("com.example.thirdparty", o.packageName)
        assertEquals("某个第三方应用", o.appLabel)
        assertEquals(71, o.scan!!.nodes)
        assertEquals(3, o.scan!!.candidates)
        assertEquals("HIT", o.scan!!.result)
        assertEquals(9, o.scan!!.treeMs)
    }

    @Test
    fun missingStagesBecomeEmptyAndDegraded() {
        val pkg = ObservationBuilder.build(input())
        assertTrue(pkg.a11yObservations.isEmpty())
        assertTrue(pkg.userFeedback.isEmpty())
        assertTrue(pkg.ruleDrafts.isEmpty())
        assertTrue(pkg.export.degraded.any { it.contains("decision") })
        assertTrue(pkg.export.degraded.any { it.contains("click") })
        assertTrue(pkg.export.degraded.any { it.contains("recheck") })
    }

    @Test
    fun countsAreArrayLengthsNotSumOfCount() {
        val pkg = ObservationBuilder.build(input(
            dns = listOf(dnsSnapshot(count = 7), dnsSnapshot(key = "svc:另一个", count = 3)),
            scan = listOf(scanSnapshot()),
        ))
        assertEquals(2, pkg.export.counts.dns)
        assertEquals(1, pkg.export.counts.a11y)
        assertEquals(0, pkg.export.counts.feedback)
        assertEquals(0, pkg.export.counts.ruleDrafts)
    }

    @Test
    fun strictProfileRedactsDomainAndPackage() {
        val pkg = ObservationBuilder.build(input(
            dns = listOf(dnsSnapshot()),
            scan = listOf(scanSnapshot()),
            profile = "strict",
        ))
        // sha256("ads.foo.tracker.net")[:6]=9a5487 ; sha256("com.example.thirdparty")[:8]=f3088e8d
        assertEquals("9a5487.tracker.net", pkg.dnsObservations[0].target.refId)
        assertEquals("f3088e8d", pkg.a11yObservations[0].packageName)
    }
}
