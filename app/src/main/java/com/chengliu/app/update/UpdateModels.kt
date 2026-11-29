package com.chengliu.app.update

import com.chengliu.app.core.Json5

/**
 * 服务器发布信息。字段与仓库根 update.json 对齐；
 * 用项目自带的纯 Kotlin Json5 解析，便于 JVM 单测，不依赖 Android 的 org.json stub。
 */
data class ReleaseInfo(
    val version: String,
    val versionCode: Long,
    val changelog: List<String>,
    val downloadUrl: String,
    val sha256: String,
    val fileSize: Long,
    val publishedAt: String,
) {
    /** 供 SharedPreferences 缓存；字段名与 update.json 一致，回读时复用 parse。 */
    fun toJson(): String {
        fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
        val arr = changelog.joinToString(",") { "\"" + esc(it) + "\"" }
        return buildString {
            append("{\"version\":\"").append(esc(version)).append("\"")
            append(",\"versionCode\":").append(versionCode)
            append(",\"changelog\":[").append(arr).append("]")
            append(",\"downloadUrl\":\"").append(esc(downloadUrl)).append("\"")
            append(",\"sha256\":\"").append(esc(sha256)).append("\"")
            append(",\"fileSize\":").append(fileSize)
            append(",\"publishedAt\":\"").append(esc(publishedAt)).append("\"}")
        }
    }
}

object UpdateInfoParser {
    private val SHA64 = Regex("^[0-9a-f]{64}$")

    /** 必填字段缺失、下载地址非 HTTPS、哈希非法时安全失败，返回 null。 */
    fun parse(json: String): ReleaseInfo? {
        return try {
            val root = Json5.parse(json) as? Map<*, *> ?: return null
            val version = (root["version"] as? String).orEmpty().removePrefix("v").trim()
            if (version.isEmpty()) return null
            val code = asLong(root["versionCode"])
            if (code <= 0L) return null
            // 兼容旧格式：没有 downloadUrl 时退回 apk 字段
            var url = (root["downloadUrl"] as? String).orEmpty().trim()
            if (url.isEmpty()) url = (root["apk"] as? String).orEmpty().trim()
            if (!isHttps(url)) return null
            val sha = (root["sha256"] as? String).orEmpty().trim().lowercase()
            if (!SHA64.matches(sha)) return null
            val size = asLong(root["fileSize"])
            val published = (root["publishedAt"] as? String).orEmpty().trim()
            val notes = when (val n = root["changelog"]) {
                is List<*> -> n.mapNotNull { it?.toString()?.trim()?.takeIf { t -> t.isNotEmpty() } }
                is String -> n.lines().map { it.trim() }.filter { it.isNotEmpty() }
                else -> emptyList()
            }.ifEmpty {
                (root["notes"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList()
            }
            ReleaseInfo(version, code, notes, url, sha, size, published)
        } catch (_: Exception) {
            null
        }
    }

    /** 下载地址必须是 HTTPS，防止明文中间人替换安装包。 */
    fun isHttps(url: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) return false
        return try {
            val parsed = java.net.URL(url)
            parsed.protocol.equals("https", ignoreCase = true) && parsed.host.isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    private fun asLong(v: Any?): Long = when (v) {
        is Number -> v.toLong()
        is String -> v.toLongOrNull() ?: 0L
        else -> 0L
    }
}

/** 版本新旧判断：优先整数构建号，构建号相等时再用语义化版本名兜底。a>b 返回正。 */
object VersionCompare {
    fun compare(aCode: Long, aName: String, bCode: Long, bName: String): Int {
        if (aCode != bCode) return if (aCode > bCode) 1 else -1
        return semantic(aName, bName)
    }

    fun semantic(a: String, b: String): Int {
        val pa = a.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return if (x > y) 1 else -1
        }
        return 0
    }
}
