package com.chengliu.app.export

import com.chengliu.app.core.BeatResult
import com.chengliu.app.core.BeatStage
import com.chengliu.app.core.BlockHit
import com.chengliu.app.core.Recognition
import com.chengliu.app.core.RuleSource
import com.chengliu.app.core.ScanBeat
import com.chengliu.app.data.ServiceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C 档桥接层：生产记录类 → 中性快照 → 观察包 → JSON。
 *
 * 只验行为，期望值全部 hand-derived；哈希字面量由外部工具算出。
 * 这里直接构造 BlockHit / ScanBeat（纯 data class + 纯 enum），
 * 不触碰持有 StateFlow 的 BlockLog / ScanLog object，保持纯 JVM 可测。
 */
class ObservationBridgeTest {

    private fun hit() = BlockHit(
        key = "svc:广告 SDK",
        name = "广告 SDK",
        owner = "某公司",
        kind = ServiceKind.AD,
        what = "做什么",
        why = "为什么拦",
        domains = listOf("ads.foo.tracker.net"),
        count = 7L,
        lastAt = 1700000000000L,
        source = RuleSource.SUBSCRIPTION,
        origin = "内置规则",
        evidence = "公开资料",
        rule = "tracker.net",
        recognition = Recognition.INFERRED,
        match = "tracker",
    )

    private fun beat() = ScanBeat(
        at = 1700000000000L,
        pkg = "com.example.thirdparty",
        appLabel = "某个第三方应用",
        nodes = 71,
        candidates = 3,
        stage = BeatStage.SPLASH,
        result = BeatResult.HIT,
        note = "命中",
        costMs = 12,
        treeMs = 9,
        rootMs = 4,
        verifyMs = 0,
        fast = true,
        idMs = 2,
    )

    private fun json(profile: String = "standard") = ObservationBridge.exportJson(
        dnsHits = listOf(hit()),
        scanBeats = listOf(beat()),
        appVersion = "1.8.2",
        versionCode = 40,
        buildType = "release",
        generatedAt = "2026-12-02T11:30:00Z",
        packageId = "test-package-001",
        redactionProfile = profile,
        osMajor = 33,
    )

    @Test
    fun snapshotDns_mapsEnumNamesAndFields() {
        val s = ObservationBridge.snapshotDns(listOf(hit())).single()
        assertEquals("AD", s.kind)
        assertEquals("SUBSCRIPTION", s.source)
        assertEquals("INFERRED", s.recognition)
        assertEquals("svc:广告 SDK", s.key)
        assertEquals("tracker.net", s.rule)
        assertEquals("tracker", s.match)
        assertEquals(listOf("ads.foo.tracker.net"), s.domains)
        assertEquals(7L, s.count)
    }

    @Test
    fun snapshotScan_mapsEnumNamesAndFields() {
        val s = ObservationBridge.snapshotScan(listOf(beat())).single()
        assertEquals("SPLASH", s.stage)
        assertEquals("HIT", s.result)
        assertEquals("com.example.thirdparty", s.pkg)
        assertEquals(71, s.nodes)
        assertEquals(3, s.candidates)
        assertTrue(s.fast)
    }

    @Test
    fun exportJson_fullChain_mapsValuesCountsAndDegraded() {
        val out = json()
        assertTrue(out.contains("\"schema\":\"timeleak.observation_package\""))
        assertTrue(out.contains("\"dns\":1"))
        assertTrue(out.contains("\"a11y\":1"))
        // 枚举已映射成字符串，不伪造 stage
        assertTrue(out.contains("\"source\":\"SUBSCRIPTION\""))
        assertTrue(out.contains("\"recognition\":\"ROOT_GUESS\"")) // Builder: INFERRED -> ROOT_GUESS
        assertTrue(out.contains("\"beat_stage\":\"SPLASH\""))
        assertTrue(out.contains("\"result\":\"HIT\""))
        // 无持久化数据的 stage 只记 degraded，不伪造内容
        assertTrue(out.contains("a11y_click"))
        assertTrue(out.contains("a11y_decision"))
        assertTrue(out.contains("a11y_recheck"))
    }

    @Test
    fun exportJson_strictProfile_redactsDomainPackageAndLabel() {
        val out = json("strict")
        // domain strict: sha[:6] + 尾两段
        assertTrue(out.contains("9a5487.tracker.net"))
        assertFalse(out.contains("ads.foo.tracker.net"))
        // package / appLabel strict: sha[:8]
        assertTrue(out.contains("f3088e8d"))
        assertFalse(out.contains("com.example.thirdparty"))
        assertTrue(out.contains("8082a935"))
    }
}
