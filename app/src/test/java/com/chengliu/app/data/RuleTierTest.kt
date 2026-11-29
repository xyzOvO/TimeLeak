package com.chengliu.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 档位选择是纯逻辑，守住「没有存过就按推荐档」「存坏了也回推荐档」这两条。 */
class RuleTierTest {

    @Test
    fun blankKeyFallsBackToRecommended() {
        assertEquals(RuleTier.RECOMMENDED, RuleTier.of(null))
        assertEquals(RuleTier.RECOMMENDED, RuleTier.of(""))
        assertEquals(RuleTier.RECOMMENDED, RuleTier.of("no-such-tier"))
    }

    @Test
    fun storedKeyIsHonoured() {
        assertEquals(RuleTier.WEAK, RuleTier.of("weak"))
        assertEquals(RuleTier.MEDIUM, RuleTier.of("medium"))
        assertEquals(RuleTier.RECOMMENDED, RuleTier.of("recommended"))
        assertEquals(RuleTier.STRONG, RuleTier.of("strong"))
    }

    @Test
    fun everyTierHasDistinctKeyAndAsset() {
        val keys = RuleTier.entries.map { it.key }
        val assets = RuleTier.entries.map { it.asset }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(assets.size, assets.toSet().size)
        assertTrue(RuleTier.entries.all { it.asset.startsWith("rules/") && it.asset.endsWith(".txt") })
        assertTrue(RuleTier.entries.all { it.desc.isNotBlank() && it.label.isNotBlank() })
    }

    @Test
    fun recommendedIsBetweenMediumAndStrongInSize() {
        val order = RuleTier.entries.map { it.key }
        assertTrue(order.indexOf("recommended") > order.indexOf("medium"))
        assertTrue(order.indexOf("recommended") < order.indexOf("strong"))
    }
}
