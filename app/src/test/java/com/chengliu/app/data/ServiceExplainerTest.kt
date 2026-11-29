package com.chengliu.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 域名词根推断的精度。
 *
 * 这里锁两件事：① 更具体的分类要先拿到命中（归因 > 上报 > 统计 > 广告 > P2P > CDN）；
 * ② 三个字母以内的短词必须整段相等，否则 download / catalog / head 会被 "ad" 误伤。
 * 说明文字一律标「按域名推断、未核实」，推断层不能冒充已确认的归属。
 */
class ServiceExplainerTest {

    private fun kind(domain: String): ServiceKind = ServiceExplainer.guess(domain, domain).kind

    @Test
    fun attributionBeatsAdvertising() {
        assertEquals(ServiceKind.ATTRIB, kind("appsflyer.example.com"))
        assertEquals(ServiceKind.ATTRIB, kind("install-referrer.example.com"))
    }

    @Test
    fun advertisingDomainIsAdvertising() {
        assertEquals(ServiceKind.AD, kind("ads.example.com"))
        assertEquals(ServiceKind.AD, kind("pangolin.example.com"))
    }

    @Test
    fun shortWordsNeedExactLabel() {
        // download / catalog / head 里都有 ad，但都不是整段，不能算广告
        assertEquals(ServiceKind.OTHER, kind("download.example.com"))
        assertEquals(ServiceKind.OTHER, kind("catalog.example.com"))
        assertEquals(ServiceKind.OTHER, kind("head.example.com"))
    }

    @Test
    fun pcdnIsRecognised() {
        assertEquals(ServiceKind.PCDN, kind("pcdn.example.net"))
        assertEquals(ServiceKind.PCDN, kind("swarm.example.net"))
    }

    @Test
    fun cdnIsRecognisedButYieldsToMoreSpecificKinds() {
        assertEquals(ServiceKind.CDN, kind("img.example.com"))
        assertEquals(ServiceKind.CDN, kind("static.example.com"))
        // 反例：静态资源域名不能被「stat」这个词根吞成统计追踪
        assertEquals(ServiceKind.TRACK, kind("stat.example.com"))
        // 既带 ad 又带 cdn：具体分类优先，不能被 CDN 吞掉
        assertEquals(ServiceKind.AD, kind("ad-cdn.example.com"))
    }

    @Test
    fun guessExposesHintAndRandomness() {
        val g = ServiceExplainer.guess("ads.example.com", "example.com")
        assertEquals("ads", g.match)
        assertEquals(false, g.random)
        val r = ServiceExplainer.guess("3yx95kv3at.example.com", "example.com")
        assertEquals(true, r.random)
        assertEquals("", r.match)
    }

    @Test
    fun traceAlwaysSaysInferred() {
        val g = ServiceExplainer.guess("ads.example.com", "example.com")
        assertTrue(g.what.contains("推断"))
        assertTrue(g.what.contains("未核实"))
        assertEquals("按名称推断", g.owner)
    }

    @Test
    fun randomLabelGetsItsOwnExplanation() {
        val g = ServiceExplainer.guess("3yx95kv3at.example.com", "example.com")
        assertEquals(ServiceKind.OTHER, g.kind)
        assertTrue(g.what.contains("随机"))
    }
}
