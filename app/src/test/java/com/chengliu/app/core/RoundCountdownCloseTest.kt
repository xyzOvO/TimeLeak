package com.chengliu.app.core

import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 圆倒计时判据的误触点：2026-12-14 Edge 翻译气泡的关闭按钮被当成开屏跳过。
 *
 * Edge 的 `edge_translate_close_button` 描述是「关闭按钮」，desc 里那个裸「关闭」
 * 命中了 COUNTDOWN_WORDS，配上右上角小按钮的几何 + 可点，直接被判成圆形倒计时，
 * 于是开屏窗内把它点掉了 —— 那是浏览器正常 UI，不是广告。
 *
 * 倒计时语义只该来自「跳过 / skip」，不该来自裸「关闭」：
 * 「关闭」是通用关闭按钮的措辞，和倒计时没有任何关系。
 */
class RoundCountdownCloseTest {

    private fun edgeTranslateClose() = ExtraRules.Node(
        text = "",
        desc = "关闭按钮",
        id = "com.microsoft.emmx:id/edge_translate_close_button",
        left = 880, top = 100, right = 960, bottom = 180,
        clickable = true,
    )

    @Test
    fun translateCloseDescIsNotRoundCountdown() {
        // 右上角、80x80、近正方形、可点、desc 含「关闭」——几何全中，但语义不成立。
        assertFalse(
            "浏览器翻译气泡的关闭按钮不是倒计时，不能因为 desc 里有裸「关闭」就放行",
            ExtraRules.isRoundCountdown(edgeTranslateClose(), 1000, 2000),
        )
    }

    @Test
    fun realSkipCountdownStillMatches() {
        // 反向断言：真正的「跳过 3」圆倒计时还得认，别把判据整个删掉。
        val n = ExtraRules.Node(
            text = "跳过 3",
            desc = "",
            id = "com.example:id/count_down",
            left = 880, top = 100, right = 960, bottom = 180,
            clickable = true,
        )
        org.junit.Assert.assertTrue(ExtraRules.isRoundCountdown(n, 1000, 2000))
    }
}
