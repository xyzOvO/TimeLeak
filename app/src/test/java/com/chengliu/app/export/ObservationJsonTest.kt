package com.chengliu.app.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 最小 JSON writer：输出标准 JSON，可被外部工具解析。
 * 断言全部 hand-derived，不用被测代码自己生成期望串。
 */
class ObservationJsonTest {

    private fun minimalPackage(
        appLabel: String = "某个第三方应用",
        dnsCount: Int = 1,
    ): ObservationPackage {
        val dns = (1..dnsCount).map { i ->
            DnsObservation(
                eventId = null,
                eventKind = "dns_block",
                at = "2026-12-02T10:41:1${i}+08:00",
                target = Reference("target_ref", "domain", "example-ad.net", null, null),
                verdict = Verdict(rule = "example-ad.net", source = "BUILTIN",
                    origin = "内置规则", recognition = "CONFIRMED", match = null),
                bucket = Reference("aggregate_ref", "dns_service_bucket", "rule:example-ad.net", null, null),
                count = 7L, aggregated = true, mergedCount = 7L,
            )
        }
        return ObservationPackage(
            schema = "timeleak.observation_package",
            schemaVersion = "1.0.0",
            packageId = "pkg-0001",
            generatedAt = "2026-12-02T10:41:12+08:00",
            generator = GenInfo("1.8.2", 40, "release"),
            source = SourceInfo(startedAt = null, endedAt = "2026-12-02T10:41:12+08:00",
                osMajor = 33, dataOrigin = "in_memory"),
            export = ExportMeta(reason = "manual", redactionProfile = "standard",
                counts = Counts(dnsCount, 0, 0, 0), degraded = emptyList()),
            dnsObservations = dns,
            a11yObservations = emptyList(),
            userFeedback = emptyList(),
            ruleDrafts = emptyList(),
        )
    }

    @Test
    fun writesSchemaConstantAndVersion() {
        val json = ObservationJson.write(minimalPackage())
        assertTrue(json.contains("\"schema\":\"timeleak.observation_package\""))
        assertTrue(json.contains("\"schema_version\":\"1.0.0\""))
    }

    @Test
    fun escapesQuotesBackslashesAndControlChars() {
        // 特殊字符放在确定会输出的 verdict.rule 上（a11y 段此为恒空）
        val p = minimalPackage().copy(
            dnsObservations = minimalPackage().dnsObservations.map {
                it.copy(verdict = it.verdict.copy(rule = "a\"b\\c\nd"))
            }
        )
        val json = ObservationJson.write(p)
        assertTrue(json.contains("\"rule\":\"a\\\"b\\\\c\\nd\""))
    }

    @Test
    fun emitsNullForAbsentEventId() {
        val json = ObservationJson.write(minimalPackage())
        assertTrue(json.contains("\"event_id\":null"))
    }

    @Test
    fun emitsEmptyArraysForMissingStages() {
        val json = ObservationJson.write(minimalPackage())
        assertTrue(json.contains("\"a11y_observations\":[]"))
        assertTrue(json.contains("\"user_feedback\":[]"))
        assertTrue(json.contains("\"rule_drafts\":[]"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsForeignSchema() {
        val p = minimalPackage().copy(schema = "other.schema")
        ObservationJson.write(p)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsCountsMismatch() {
        val p = minimalPackage(dnsCount = 2).copy(
            export = minimalPackage().export.copy(
                counts = Counts(1, 0, 0, 0)
            )
        )
        ObservationJson.write(p)
    }
}
