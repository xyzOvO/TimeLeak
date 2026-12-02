package com.chengliu.app.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导出脱敏：standard / strict 两档，逐字段 hand-derived 期望值。
 * 哈希字面量由外部 sha256 算出，不用被测代码自己算（避免镜像断言）。
 */
class RedactionTest {

    @Test
    fun domainStandardKeepsFullDomain() {
        assertEquals("ads.foo.tracker.net", Redaction.domain("ads.foo.tracker.net", "standard"))
    }

    @Test
    fun domainStrictHashesSubdomainKeepsLastTwoSegments() {
        // sha256("ads.foo.tracker.net")[:6] = 9a5487
        assertEquals("9a5487.tracker.net", Redaction.domain("ads.foo.tracker.net", "strict"))
    }

    @Test
    fun domainStrictKeepsTwoSegmentDomainAsIs() {
        assertEquals("example-ad.net", Redaction.domain("example-ad.net", "strict"))
    }

    @Test
    fun packageStandardKeepsAsIs() {
        assertEquals("com.example.thirdparty", Redaction.packageName("com.example.thirdparty", "standard"))
    }

    @Test
    fun packageStrictHashesToEightChars() {
        // sha256("com.example.thirdparty")[:8] = f3088e8d
        assertEquals("f3088e8d", Redaction.packageName("com.example.thirdparty", "strict"))
    }

    @Test
    fun appLabelStrictHashesToEightChars() {
        // sha256("某个第三方应用")[:8] = 8082a935
        assertEquals("8082a935", Redaction.appLabel("某个第三方应用", "strict"))
    }

    @Test
    fun textStandardKeepsFirstEightAndLength() {
        val r = Redaction.text("跳过广告跳过广告跳过广告", "standard")
        assertEquals("跳过广告跳过广告…(12)", r.text)
        assertTrue(r.hasText)
    }

    @Test
    fun textStandardDropsPureDigits() {
        val r = Redaction.text("5", "standard")
        assertEquals("", r.text)
        assertFalse(r.hasText)
    }

    @Test
    fun textStandardDropsCountdown() {
        val r = Redaction.text("00:05", "standard")
        assertEquals("", r.text)
        assertFalse(r.hasText)
    }

    @Test
    fun textStrictClearsTextButKeepsHasText() {
        val r = Redaction.text("跳过广告", "strict")
        assertNull(r.text)
        assertTrue(r.hasText)
    }

    @Test
    fun targetKeyStandardClearsTextSegments() {
        assertEquals("btn_close|||0,100", Redaction.targetKey("btn_close|关闭|skip123|0,100", "standard"))
    }

    @Test
    fun targetKeyStrictHashesWholeKey() {
        // sha256("btn_close|关闭|0,100")[:8] = 70c9be76
        assertEquals("70c9be76", Redaction.targetKey("btn_close|关闭|0,100", "strict"))
    }
}
