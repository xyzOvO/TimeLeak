package com.chengliu.app.export

/**
 * A 档观察包数据模型：纯 Kotlin data class，不 import 任何 Android / coroutines 类型。
 *
 * 字段口径见 docs/schema-v1.md §2–§6。所有"当前无数据"的段
 * （click / recheck / decision / feedback / drafts）在 A 档恒为空，
 * 由 builder 写入 export.degraded，绝不伪造。
 */

data class ObservationPackage(
    val schema: String,
    val schemaVersion: String,
    val packageId: String,
    val generatedAt: String,
    val generator: GenInfo,
    val source: SourceInfo,
    val export: ExportMeta,
    val dnsObservations: List<DnsObservation>,
    val a11yObservations: List<A11yObservation>,
    val userFeedback: List<UserFeedback>,
    val ruleDrafts: List<RuleDraft>,
)

data class GenInfo(
    val appVersion: String,
    val versionCode: Int,
    val buildType: String,
    val appName: String = "TimeLeak",
)

data class SourceInfo(
    val startedAt: String?,
    val endedAt: String?,
    val osMajor: Int?,
    val dataOrigin: String,
)

data class ExportMeta(
    val reason: String,
    val redactionProfile: String,
    val counts: Counts,
    val degraded: List<String>,
)

data class Counts(
    val dns: Int,
    val a11y: Int,
    val feedback: Int,
    val ruleDrafts: Int,
)

/** §1 引用对象；hint 仅人读，external 仅供 based_on 引用包外记录。 */
data class Reference(
    val refType: String,
    val refKind: String,
    val refId: String,
    val hint: Any? = null,
    val external: Boolean? = null,
)

data class Verdict(
    val rule: String,
    val source: String,
    val origin: String,
    val recognition: String,
    val match: String?,
)

data class DnsObservation(
    val eventId: String?,
    val eventKind: String,
    val at: String,
    val target: Reference,
    val verdict: Verdict,
    val bucket: Reference,
    val count: Long,
    val aggregated: Boolean,
    val mergedCount: Long,
)

data class A11yObservation(
    val eventId: String?,
    val at: String,
    val packageName: String,
    val appLabel: String,
    val stage: String,
    val scan: ScanSection? = null,
    val candidate: CandidateSection? = null,
    val decision: DecisionSection? = null,
    val click: ClickSection? = null,
    val recheck: RecheckSection? = null,
    val aggregated: Boolean = false,
    val mergedCount: Int? = null,
)

data class ScanSection(
    val nodes: Int,
    val candidates: Int,
    val beatStage: String,
    val result: String,
    val note: String,
    val costMs: Int,
    val treeMs: Int,
    val rootMs: Int,
    val verifyMs: Int,
    val fast: Boolean,
    val idMs: Int,
)

data class CandidateSection(
    val text: String?,
    val desc: String?,
    val id: String?,
    val clickable: Boolean,
    val hasText: Boolean = false,
)

data class DecisionSection(
    val score: Int,
    val level: String,
    val kind: String,
    val action: String,
    val rule: String,
    val reasons: List<String>,
    val policyAllowed: Boolean,
    val cooldownBlocked: Boolean,
    val upgraded: Boolean,
)

data class ClickSection(
    val targetKey: String,
    val actionApi: String,
    val gestureCallbackRecorded: Boolean = false,
)

data class RecheckSection(
    val verdict: String,
    val actChanged: Boolean?,
    val pkgChanged: Boolean?,
    val windowAdvanced: Boolean?,
    val stillVisible: Boolean?,
    val graceUsed: Boolean,
    val elapsedMs: Int,
)

data class UserFeedback(
    val feedbackId: String,
    val createdAt: String,
    val source: String,
    val ref: Reference?,
    val label: String,
    val note: String?,
    val engine: String,
)

data class RuleDraft(
    val draftId: String,
    val createdAt: String,
    val engine: String,
    val analysis: String?,
    val confidence: Double?,
    val basedOn: List<Reference>,
    val status: String,
    val proposal: Map<String, Any?>,
)

// ——— A 档中性输入快照：不 import 生产记录类，不读 StateFlow ———

data class DnsHitSnapshot(
    val key: String,
    val name: String,
    val owner: String,
    val kind: String,
    val what: String,
    val why: String,
    val domains: List<String>,
    val count: Long,
    val lastAt: Long,
    val source: String,
    val origin: String,
    val evidence: String,
    val rule: String,
    val recognition: String,
    val match: String,
)

data class ScanSnapshot(
    val at: Long,
    val pkg: String,
    val appLabel: String,
    val nodes: Int,
    val candidates: Int,
    val stage: String,
    val result: String,
    val note: String,
    val costMs: Int,
    val treeMs: Int,
    val rootMs: Int,
    val verifyMs: Int,
    val fast: Boolean,
    val idMs: Int,
)

data class BuilderInput(
    val dnsHits: List<DnsHitSnapshot>,
    val scanBeats: List<ScanSnapshot>,
    val genInfo: GenInfo,
    val generatedAt: String,
    val packageId: String,
    val redactionProfile: String,
    val osMajor: Int? = null,
    val observationStartedAt: String? = null,
    val observationEndedAt: String? = null,
)
