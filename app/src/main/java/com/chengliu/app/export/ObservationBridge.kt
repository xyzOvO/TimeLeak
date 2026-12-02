package com.chengliu.app.export

import com.chengliu.app.core.BlockHit
import com.chengliu.app.core.ScanBeat

/**
 * C 档桥接层：把生产记录类（纯 data class + 纯 enum）搬进 A 档的中性快照，
 * 再串起 Builder → JSON writer 产出完整观察包。
 *
 * 这是唯一允许 import core 记录类的地方；因为 BlockHit / ScanBeat 及其枚举
 * 都是纯 Kotlin 类型（不持有 Android / StateFlow），整个桥接层可在 JVM 单测里直接跑。
 * 取 StateFlow 当前值、写文件、UI 入口都在更外层（UI），不在这里。
 */
object ObservationBridge {

    /** BlockHit → 中性 DNS 快照；枚举统一取 .name，避免把 label 中文写进包。 */
    fun snapshotDns(hits: List<BlockHit>): List<DnsHitSnapshot> = hits.map { h ->
        DnsHitSnapshot(
            key = h.key,
            name = h.name,
            owner = h.owner,
            kind = h.kind.name,
            what = h.what,
            why = h.why,
            domains = h.domains,
            count = h.count,
            lastAt = h.lastAt,
            source = h.source.name,
            origin = h.origin,
            evidence = h.evidence,
            rule = h.rule,
            recognition = h.recognition.name,
            match = h.match,
        )
    }

    /** ScanBeat → 中性扫描快照；枚举同样取 .name。 */
    fun snapshotScan(beats: List<ScanBeat>): List<ScanSnapshot> = beats.map { b ->
        ScanSnapshot(
            at = b.at,
            pkg = b.pkg,
            appLabel = b.appLabel,
            nodes = b.nodes,
            candidates = b.candidates,
            stage = b.stage.name,
            result = b.result.name,
            note = b.note,
            costMs = b.costMs,
            treeMs = b.treeMs,
            rootMs = b.rootMs,
            verifyMs = b.verifyMs,
            fast = b.fast,
            idMs = b.idMs,
        )
    }

    /** 全链路：快照 → BuilderInput → 观察包 → JSON 字符串。 */
    fun exportJson(
        dnsHits: List<BlockHit>,
        scanBeats: List<ScanBeat>,
        appVersion: String,
        versionCode: Int,
        buildType: String,
        generatedAt: String,
        packageId: String,
        redactionProfile: String,
        osMajor: Int? = null,
        observationStartedAt: String? = null,
        observationEndedAt: String? = null,
    ): String {
        val input = BuilderInput(
            dnsHits = snapshotDns(dnsHits),
            scanBeats = snapshotScan(scanBeats),
            genInfo = GenInfo(
                appVersion = appVersion,
                versionCode = versionCode,
                buildType = buildType,
            ),
            generatedAt = generatedAt,
            packageId = packageId,
            redactionProfile = redactionProfile,
            osMajor = osMajor,
            observationStartedAt = observationStartedAt,
            observationEndedAt = observationEndedAt,
        )
        return ObservationJson.write(ObservationBuilder.build(input))
    }
}
