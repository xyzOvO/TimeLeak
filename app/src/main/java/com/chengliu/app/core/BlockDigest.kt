package com.chengliu.app.core

import com.chengliu.app.data.ServiceKind

/**
 * 拦截记录的查询与统计规则：纯函数，不碰 Android，可以在 JVM 单测里直接跑。
 *
 * 页面只负责把结果画出来，统计口径全在这里。这样「按分类看次数」「搜域名」
 * 这类会被人拿来当证据的东西，只有一份实现，页面和以后的导出不会算出两个数。
 */
/** 一条拦截记录的识别程度：归属已确认 / 只按词根推断 / 完全未识别。 */
enum class Recognition(val label: String) {
    CONFIRMED("已确认归属"),
    INFERRED("按词根推断"),
    UNKNOWN("未识别"),
}

object BlockDigest {

    /** 分类汇总：total 是拦截次数，services / domains 是去重后的条目数。 */
    data class Summary(
        val total: Long,
        val services: Int,
        val domains: Int,
        val byKind: List<Pair<ServiceKind, Long>>,
        val byRecognition: List<Pair<Recognition, Long>>,
    )

    fun summarize(hits: List<BlockHit>): Summary {
        val byKind = hits
            .groupBy { it.kind }
            .map { (kind, list) -> kind to list.sumOf { it.count } }
            .filter { it.second > 0L }
            // 次数多的在前；次数相同按枚举声明顺序，保证刷新前后行序不会自己跳
            .sortedWith(compareByDescending<Pair<ServiceKind, Long>> { it.second }.thenBy { it.first.ordinal })
        return Summary(
            total = hits.sumOf { it.count },
            services = hits.size,
            domains = domainCount(hits),
            byKind = byKind,
            byRecognition = Recognition.values().associateWith { r ->
                hits.filter { it.recognition == r }.sumOf { it.count }
            }.filter { it.value > 0L }.toList(),
        )
    }

    /** 各服务已记域名的合计条数（服务之间各自去重）。 */
    fun domainCount(hits: List<BlockHit>): Int = hits.sumOf { it.domains.size }

    /**
     * 按关键字与分类过滤。
     * @param query 命中服务名 / 归属 / 内部 key / 任意一个已记域名，空串表示不过滤
     * @param kind  只看某一分类，null 表示全部
     */
    fun search(hits: List<BlockHit>, query: String, kind: ServiceKind? = null): List<BlockHit> {
        val q = query.trim().lowercase()
        return hits.filter { hit ->
            (kind == null || hit.kind == kind) && (q.isEmpty() || hit.matches(q))
        }
    }

    private fun BlockHit.matches(q: String): Boolean =
        name.lowercase().contains(q) ||
            owner.lowercase().contains(q) ||
            key.lowercase().contains(q) ||
            rule.lowercase().contains(q) ||
            match.lowercase().contains(q) ||
            domains.any { it.lowercase().contains(q) }

    /** 卡片上「域名」那一行的短标签，避免在 UI 里各写一份。 */
    fun domainLabel(hit: BlockHit): String = when (hit.domains.size) {
        0 -> "暂无域名"
        1 -> hit.domains[0]
        else -> "共 ${hit.domains.size} 个域名"
    }
}
