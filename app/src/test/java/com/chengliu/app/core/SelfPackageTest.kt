package com.chengliu.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dev 包与正式包共存时，两边都不能把对方当成第三方应用去点。
 * 回归自 2026-12-03 真机现象：dev 服务点掉了正式版主页的「跳过广告」入口。
 */
class SelfPackageTest {

    private val dev = "com.chengliu.app.dev"
    private val release = "com.chengliu.app"

    @Test
    fun samePackageIsSelf() {
        assertTrue(isSelfPackage(release, release))
        assertTrue(isSelfPackage(dev, dev))
    }

    @Test
    fun devServiceRecognizesReleaseUi() {
        assertTrue(isSelfPackage(release, dev))
    }

    @Test
    fun releaseServiceRecognizesDevUi() {
        assertTrue(isSelfPackage(dev, release))
    }

    @Test
    fun lookalikeThirdPartyIsNotSelf() {
        // 前缀相同但不是我们：这类应用必须照常扫描，否则等于漏跳。
        assertFalse(isSelfPackage("com.chengliu.app.other", release))
        assertFalse(isSelfPackage("com.chengliu.appx", release))
        assertFalse(isSelfPackage("com.chengliu", release))
    }

    @Test
    fun unrelatedAppIsNotSelf() {
        assertFalse(isSelfPackage("com.tencent.qqlive", dev))
        assertFalse(isSelfPackage("com.tencent.qqlive", release))
    }

    @Test
    fun emptyStringsAreNotSelf() {
        assertFalse(isSelfPackage("", release))
        assertFalse(isSelfPackage(release, ""))
    }
}
