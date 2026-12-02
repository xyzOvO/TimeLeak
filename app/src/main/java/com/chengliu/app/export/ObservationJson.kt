package com.chengliu.app.export

/**
 * 最小 JSON writer：把 ObservationPackage 输出为标准 JSON（无第三方依赖）。
 *
 * 不做解析、不做格式化美化；只保证：
 * - 合法 JSON 转义（引号 / 反斜杠 / 控制字符 / Unicode）
 * - V1 schema 常量、V7 counts 对账在写出前强制校验
 */
object ObservationJson {

    private const val SCHEMA = "timeleak.observation_package"

    fun write(pkg: ObservationPackage): String {
        validate(pkg)
        val sb = StringBuilder()
        obj(sb, 0, listOf(
            "schema" to str(SCHEMA),
            "schema_version" to str(pkg.schemaVersion),
            "package_id" to str(pkg.packageId),
            "generated_at" to str(pkg.generatedAt),
            "generator" to objOf(listOf(
                "app_name" to str(pkg.generator.appName),
                "app_version" to str(pkg.generator.appVersion),
                "version_code" to num(pkg.generator.versionCode),
                "build_type" to str(pkg.generator.buildType),
            )),
            "source" to objOf(listOf(
                "observation_window" to objOf(listOf(
                    "started_at" to nullableStr(pkg.source.startedAt),
                    "ended_at" to nullableStr(pkg.source.endedAt),
                )),
                "os_major" to nullableNum(pkg.source.osMajor),
                "data_origin" to str(pkg.source.dataOrigin),
            )),
            "export" to objOf(listOf(
                "reason" to str(pkg.export.reason),
                "redaction_profile" to str(pkg.export.redactionProfile),
                "counts" to objOf(listOf(
                    "dns" to num(pkg.export.counts.dns),
                    "a11y" to num(pkg.export.counts.a11y),
                    "feedback" to num(pkg.export.counts.feedback),
                    "rule_drafts" to num(pkg.export.counts.ruleDrafts),
                )),
                "degraded" to arr(pkg.export.degraded.map { str(it) }),
            )),
            "dns_observations" to arr(pkg.dnsObservations.map { dnsObj(it) }),
            "a11y_observations" to arr(pkg.a11yObservations.map { a11yObj(it) }),
            "user_feedback" to arr(pkg.userFeedback.map { feedbackObj(it) }),
            "rule_drafts" to arr(pkg.ruleDrafts.map { draftObj(it) }),
        ))
        return sb.toString()
    }

    private fun validate(pkg: ObservationPackage) {
        require(pkg.schema == SCHEMA) { "V1: unexpected schema ${pkg.schema}" }
        val c = pkg.export.counts
        require(c.dns == pkg.dnsObservations.size) { "V7: counts.dns mismatch" }
        require(c.a11y == pkg.a11yObservations.size) { "V7: counts.a11y mismatch" }
        require(c.feedback == pkg.userFeedback.size) { "V7: counts.feedback mismatch" }
        require(c.ruleDrafts == pkg.ruleDrafts.size) { "V7: counts.rule_drafts mismatch" }
    }

    private fun dnsObj(o: DnsObservation) = objOf(listOf(
        "event_id" to nullableStr(o.eventId),
        "event_kind" to str(o.eventKind),
        "at" to str(o.at),
        "target" to refObj(o.target),
        "verdict" to objOf(listOf(
            "rule" to str(o.verdict.rule),
            "source" to str(o.verdict.source),
            "origin" to str(o.verdict.origin),
            "recognition" to str(o.verdict.recognition),
            "match" to nullableStr(o.verdict.match),
        )),
        "bucket" to refObj(o.bucket),
        "count" to num(o.count),
        "aggregated" to bool(o.aggregated),
        "merged_count" to num(o.mergedCount),
    ))

    private fun refObj(r: Reference): String {
        val parts = mutableListOf(
            "ref_type" to str(r.refType),
            "ref_kind" to str(r.refKind),
            "ref_id" to str(r.refId),
        )
        if (r.external != null) parts += "external" to bool(r.external)
        return objOf(parts)
    }

    private fun a11yObj(o: A11yObservation): String {
        val parts = mutableListOf(
            "event_id" to nullableStr(o.eventId),
            "at" to str(o.at),
            "package" to str(o.packageName),
            "app_label" to str(o.appLabel),
            "stage" to str(o.stage),
        )
        o.scan?.let { parts += "scan" to objOf(listOf(
            "nodes" to num(it.nodes), "candidates" to num(it.candidates),
            "beat_stage" to str(it.beatStage), "result" to str(it.result),
            "note" to str(it.note), "cost_ms" to num(it.costMs),
            "tree_ms" to num(it.treeMs), "root_ms" to num(it.rootMs),
            "verify_ms" to num(it.verifyMs), "fast" to bool(it.fast), "id_ms" to num(it.idMs),
        )) }
        o.candidate?.let { parts += "candidate" to objOf(listOf(
            "text" to nullableStr(it.text), "desc" to nullableStr(it.desc),
            "id" to nullableStr(it.id), "clickable" to bool(it.clickable),
            "has_text" to bool(it.hasText),
        )) }
        o.decision?.let { parts += "decision" to objOf(listOf(
            "score" to num(it.score), "level" to str(it.level), "kind" to str(it.kind),
            "action" to str(it.action), "rule" to str(it.rule),
            "reasons" to arr(it.reasons.map(::str)),
            "policy_allowed" to bool(it.policyAllowed),
            "cooldown_blocked" to bool(it.cooldownBlocked),
            "upgraded" to bool(it.upgraded),
        )) }
        o.click?.let { parts += "click" to objOf(listOf(
            "target_key" to str(it.targetKey),
            "action_api" to str(it.actionApi),
            "gesture_callback_recorded" to bool(it.gestureCallbackRecorded),
        )) }
        o.recheck?.let { parts += "recheck" to objOf(listOf(
            "verdict" to str(it.verdict),
            "act_changed" to nullableBool(it.actChanged),
            "pkg_changed" to nullableBool(it.pkgChanged),
            "window_advanced" to nullableBool(it.windowAdvanced),
            "still_visible" to nullableBool(it.stillVisible),
            "grace_used" to bool(it.graceUsed),
            "elapsed_ms" to num(it.elapsedMs),
        )) }
        parts += "aggregated" to bool(o.aggregated)
        parts += "merged_count" to nullableNum(o.mergedCount)
        return objOf(parts)
    }

    private fun feedbackObj(f: UserFeedback) = objOf(listOf(
        "feedback_id" to str(f.feedbackId),
        "created_at" to str(f.createdAt),
        "source" to str(f.source),
        "ref" to if (f.ref == null) "null" else refObj(f.ref),
        "label" to str(f.label),
        "note" to nullableStr(f.note),
        "engine" to str(f.engine),
    ))

    private fun draftObj(d: RuleDraft) = objOf(listOf(
        "draft_id" to str(d.draftId),
        "created_at" to str(d.createdAt),
        "engine" to str(d.engine),
        "analysis" to nullableStr(d.analysis),
        "confidence" to if (d.confidence == null) "null" else num(d.confidence),
        "based_on" to arr(d.basedOn.map(::refObj)),
        "status" to str(d.status),
        "proposal" to objOf(d.proposal.map { it.key to any(it.value) }),
    ))

    // ——— 原语 ———

    private fun str(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch < ' ') sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
            }
        }
        return sb.append('"').toString()
    }

    private fun nullableStr(s: String?) = if (s == null) "null" else str(s)
    private fun num(n: Number) = n.toString()
    private fun nullableNum(n: Number?) = n?.toString() ?: "null"
    private fun bool(b: Boolean) = if (b) "true" else "false"
    private fun nullableBool(b: Boolean?) = b?.let { if (it) "true" else "false" } ?: "null"
    private fun any(v: Any?): String = when (v) {
        null -> "null"
        is String -> str(v)
        is Boolean -> bool(v)
        is Number -> num(v)
        else -> str(v.toString())
    }

    private fun objOf(parts: List<Pair<String, String>>): String =
        parts.joinToString(",", "{", "}") { (k, v) -> "\"$k\":$v" }

    private fun arr(items: List<String>): String = items.joinToString(",", "[", "]")

    private fun obj(sb: StringBuilder, indent: Int, parts: List<Pair<String, String>>) {
        val pad = " ".repeat(indent)
        sb.append("{\n")
        parts.forEachIndexed { i, (k, v) ->
            sb.append("$pad  \"$k\":$v")
            if (i < parts.size - 1) sb.append(',')
            sb.append('\n')
        }
        sb.append("$pad}")
    }
}
