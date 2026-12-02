package com.chengliu.app.export

import java.security.MessageDigest

/**
 * §7.3 脱敏：两套 profile，纯字符串变换，不改写原始内存记录。
 * 哈希字面量与 SubGuard.sha 同口径（SHA-256 / UTF-8 / 小写 hex），
 * 但这里独立实现，避免依赖 core 包。
 */
object Redaction {

    data class RedactedText(val text: String?, val hasText: Boolean)

    private val NUMERIC = Regex("[0-9:．.]+")

    private fun sha(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun domain(domain: String, profile: String): String {
        if (profile != "strict") return domain
        val parts = domain.split(".")
        if (parts.size <= 2) return domain
        return "${sha(domain).take(6)}.${parts.takeLast(2).joinToString(".")}"
    }

    fun packageName(pkg: String, profile: String): String =
        if (profile == "strict") sha(pkg).take(8) else pkg

    fun appLabel(label: String, profile: String): String =
        if (profile == "strict") sha(label).take(8) else label

    fun text(raw: String?, profile: String): RedactedText {
        val present = !raw.isNullOrBlank() && !NUMERIC.matches(raw.trim())
        if (!present) return RedactedText("", false)
        if (profile == "strict") return RedactedText(null, true)
        val s = raw!!
        return RedactedText("${s.take(8)}…(${s.length})", true)
    }

    fun targetKey(key: String, profile: String): String {
        if (profile == "strict") return sha(key).take(8)
        val parts = key.split("|")
        if (parts.size <= 2) return key
        val middle = (1 until parts.size - 1).joinToString("|") { "" }
        return "${parts[0]}|$middle|${parts.last()}"
    }
}
