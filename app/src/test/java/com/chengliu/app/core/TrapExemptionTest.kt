package com.chengliu.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「整屏可点祖先」豁免的收紧：2026-12-14 记录 3 的误触。
 *
 * 记录 3：文字「跳过」、自己不可点、可点祖先盖住整屏广告图。
 * 原来只凭裸「跳过」就把 trapAncestor 豁免掉，探针于是去点整屏广告图（落地页）。
 *
 * 豁免只该给「强广告证据」：命中广告 SDK 关闭控件 id，或明确写着
 * 「跳过广告 / 关闭广告」这类文案。光靠裸「跳过 / 关闭」两字不再豁免 ——
 * 普通 UI 里这两个字遍地都是，和假按钮在几何上完全同形。
 */
class TrapExemptionTest {

    @Test
    fun bareSkipDoesNotExempt() {
        assertFalse(
            "裸「跳过」不能豁免整屏热区判定",
            SkipSources.trapExemption("跳过", "", ""),
        )
        assertFalse(SkipSources.trapExemption("跳过 3", "", ""))
    }

    @Test
    fun bareCloseDoesNotExempt() {
        assertFalse("裸「关闭按钮」不能豁免", SkipSources.trapExemption("", "关闭按钮", ""))
        assertFalse(SkipSources.trapExemption("关闭", "", ""))
    }

    @Test
    fun explicitAdTextStillExempts() {
        assertTrue(SkipSources.trapExemption("跳过广告", "", ""))
        assertTrue(SkipSources.trapExemption("", "关闭此广告", ""))
        assertTrue(SkipSources.trapExemption("skip ad", "", ""))
    }

    @Test
    fun sdkCloseIdStillExempts() {
        assertTrue(
            SkipSources.trapExemption("", "", "com.example:id/tt_splash_close_btn"),
        )
        assertTrue(SkipSources.trapExemption("", "", "com.example:id/gdt_close"))
    }

    @Test
    fun systemUiCloseIdNeverExempts() {
        // Edge 翻译气泡即使在开屏窗内，也不是广告，不给豁免。
        assertFalse(
            SkipSources.trapExemption("", "关闭按钮", "com.microsoft.emmx:id/edge_translate_close_button"),
        )
    }
}
