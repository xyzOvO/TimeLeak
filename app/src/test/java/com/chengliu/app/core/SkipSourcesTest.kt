package com.chengliu.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 默认订阅源切换到社区续更源，旧源要能被自动替换掉。 */
class SkipSourcesTest {

    @Test
    fun defaultSourceIsCommunityMirror() {
        assertTrue(
            SkipSources.DEFAULT_SUBS.any { it.contains("gkd-subscription-667.pages.dev") },
        )
        assertFalse(
            SkipSources.DEFAULT_SUBS.any { it.contains("registry.npmmirror.com/@gkd-kit") },
        )
    }

    @Test
    fun stoppedOfficialSourceIsDead() {
        assertTrue(
            SkipSources.isDeadSource(
                "https://registry.npmmirror.com/@gkd-kit/subscription/latest/files/dist/gkd.json5",
            ),
        )
    }

    @Test
    fun newDefaultSourceIsAlive() {
        SkipSources.DEFAULT_SUBS.forEach { assertFalse(SkipSources.isDeadSource(it)) }
    }
}
