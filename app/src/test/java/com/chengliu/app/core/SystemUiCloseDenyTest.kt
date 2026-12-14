package com.chengliu.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 系统/浏览器自带 UI 的关闭按钮 DENY：2026-12-14 Edge 翻译气泡误触。
 *
 * `edge_translate_close_button` 这类 id 是浏览器正常界面的关闭键，不是广告控件。
 * 哪怕它在开屏时间窗内被扫到、几何像角落按钮、描述写着「关闭按钮」，也不进候选。
 */
class SystemUiCloseDenyTest {

    @Test
    fun browserTranslateCloseIsDenied() {
        assertTrue(SkipSources.isSystemUiClose("com.microsoft.emmx:id/edge_translate_close_button"))
    }

    @Test
    fun androidSystemCloseIdsAreDenied() {
        assertTrue(SkipSources.isSystemUiClose("android:id/closeButton"))
        assertTrue(SkipSources.isSystemUiClose("com.android.systemui:id/close_btn"))
        assertTrue(SkipSources.isSystemUiClose("com.google.android.gms:id/close_button"))
    }

    @Test
    fun adSdkCloseIsNotDenied() {
        // 反向断言：真正的广告 SDK 关闭控件不能被这条 DENY 挡掉。
        assertFalse(SkipSources.isSystemUiClose("com.example:id/tt_splash_close_btn"))
        assertFalse(SkipSources.isSystemUiClose("com.example:id/gdt_close"))
        assertFalse(SkipSources.isSystemUiClose("com.example:id/ad_close_btn"))
    }

    @Test
    fun plainCloseButtonIsNotDenied() {
        // 普通 id 不该被误伤，DENY 只认明确的系统/浏览器命名。
        assertFalse(SkipSources.isSystemUiClose("com.example:id/close"))
        assertFalse(SkipSources.isSystemUiClose(""))
    }
}
