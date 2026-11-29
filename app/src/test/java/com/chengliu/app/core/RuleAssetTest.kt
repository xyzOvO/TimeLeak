package com.chengliu.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置规则文件的头（!Rules）必须和 RuleParser 真正解析出来的条数一致。
 * 过去 normalizeDomain 丢了含 * 的规则，头写 3544 实际只生效 3538，
 * 这种漂移会让「到底装了多少条」的展示说假话，也掩盖解析回归。
 */
class RuleAssetTest {

    private fun checkHeader(path: String) {
        val text = java.io.File(path).readText()
        val header = text.lineSequence().firstOrNull { it.startsWith("!Rules:") }
            ?: throw AssertionError("$path 没有 !Rules 头")
        val declared = header.removePrefix("!Rules:").trim().toInt()
        val parsed = RuleParser.parseBoth(text)
        assertEquals(path, declared, parsed.blocked.size)
        // 放行例外不能混进拦截集合
        assertTrue(parsed.blocked.none { it.startsWith("@@") })
        assertTrue(parsed.allowed.isNotEmpty())
    }

    @Test
    fun mediumHeaderMatchesParsed() = checkHeader("app/src/main/assets/rules/medium.txt")

    @Test
    fun recommendedHeaderMatchesParsed() = checkHeader("app/src/main/assets/rules/recommended.txt")

    @Test
    fun strongHeaderMatchesParsed() = checkHeader("app/src/main/assets/rules/strong.txt")
}
