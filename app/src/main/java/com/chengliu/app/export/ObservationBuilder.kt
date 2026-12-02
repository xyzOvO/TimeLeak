package com.chengliu.app.export

/**
 * A 档核心：中性快照 → ObservationPackage。
 *
 * 只做映射、脱敏、降级、counts 对账；不 import 生产记录类、不读 StateFlow。
 * 缺失 stage（decision / click / recheck）恒空数组 + degraded，绝不伪造。
 */
object ObservationBuilder {

    fun build(input: BuilderInput): ObservationPackage {
        val profile = input.redactionProfile

        val dns = input.dnsHits.map { h -> mapDns(h, profile) }

        val a11y = input.scanBeats.map { s -> mapScan(s, profile) }

        val degraded = mutableListOf<String>()
        if (input.dnsHits.isNotEmpty()) {
            degraded += "dns_observations: no stable event_id, event_id=null (E3)"
        }
        if (input.scanBeats.isNotEmpty()) {
            degraded += "a11y_scan_beat: no stable id, downgraded to target_ref(package)"
        }
        degraded += "a11y_decision: no persisted record in v1, empty"
        degraded += "a11y_click: no persisted record in v1, empty"
        degraded += "a11y_recheck: no persisted record in v1, empty"

        return ObservationPackage(
            schema = "timeleak.observation_package",
            schemaVersion = "1.0.0",
            packageId = input.packageId,
            generatedAt = input.generatedAt,
            generator = input.genInfo,
            source = SourceInfo(
                startedAt = input.observationStartedAt,
                endedAt = input.observationEndedAt,
                osMajor = input.osMajor,
                dataOrigin = "in_memory",
            ),
            export = ExportMeta(
                reason = "manual",
                redactionProfile = profile,
                counts = Counts(
                    dns = dns.size,
                    a11y = a11y.size,
                    feedback = 0,
                    ruleDrafts = 0,
                ),
                degraded = degraded,
            ),
            dnsObservations = dns,
            a11yObservations = a11y,
            userFeedback = emptyList(),
            ruleDrafts = emptyList(),
        )
    }

    private fun mapDns(h: DnsHitSnapshot, profile: String): DnsObservation {
        val domain = h.domains.firstOrNull()?.lowercase().orEmpty()
        return DnsObservation(
            eventId = null,
            eventKind = "dns_block",
            at = "",
            target = Reference("target_ref", "domain", Redaction.domain(domain, profile)),
            verdict = Verdict(
                rule = h.rule,
                source = h.source,
                origin = h.origin,
                recognition = when (h.recognition) {
                    "INFERRED" -> "ROOT_GUESS"
                    else -> h.recognition
                },
                match = h.match.ifEmpty { null },
            ),
            bucket = Reference("aggregate_ref", "dns_service_bucket", h.key),
            count = h.count,
            aggregated = true,
            mergedCount = h.count,
        )
    }

    private fun mapScan(s: ScanSnapshot, profile: String): A11yObservation {
        return A11yObservation(
            eventId = null,
            at = "",
            packageName = Redaction.packageName(s.pkg, profile),
            appLabel = Redaction.appLabel(s.appLabel, profile),
            stage = "scan",
            scan = ScanSection(
                nodes = s.nodes,
                candidates = s.candidates,
                beatStage = s.stage,
                result = s.result,
                note = s.note,
                costMs = s.costMs,
                treeMs = s.treeMs,
                rootMs = s.rootMs,
                verifyMs = s.verifyMs,
                fast = s.fast,
                idMs = s.idMs,
            ),
            aggregated = false,
            mergedCount = 1,
        )
    }
}
