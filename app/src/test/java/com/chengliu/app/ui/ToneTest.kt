package com.chengliu.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [toneOf] 是纯函数，但它的判断直接决定提示是红是绿：
 * 判错一次，用户就会看到「已清空」标红的红色警告。
 *
 * 这里的用例全部取自项目里真实存在的 message 文案。
 */
class ToneTest {

    @Test
    fun successCopyGoesGreen() {
        assertEquals(Tone.OK, toneOf("今日计数已清空"))
        assertEquals(Tone.OK, toneOf("更新完成：3/3 个来源，共 120 条规则"))
        assertEquals(Tone.OK, toneOf("已保存自定义规则，共 12 条"))
        assertEquals(Tone.OK, toneOf("已恢复默认订阅源，点「立即更新」生效"))
    }

    @Test
    fun failureCopyGoesRed() {
        assertEquals(Tone.WARN, toneOf("导出失败：no permission"))
        assertEquals(Tone.WARN, toneOf("更新失败：连不上订阅源，换个网络再试"))
        assertEquals(Tone.WARN, toneOf("本应用禁用明文 HTTP，订阅地址需要以 https:// 开头"))
        assertEquals(Tone.WARN, toneOf("这不像一个域名，请检查"))
        assertEquals(Tone.WARN, toneOf("请输入完整包名，例如 com.example.app"))
    }

    @Test
    fun mixedCopyFavoursFailure() {
        // 「已停止」同时沾「已」和失败语义，必须落在 WARN
        assertEquals(Tone.WARN, toneOf("过滤已停止"))
        assertEquals(Tone.WARN, toneOf("已加入失败"))
    }

    @Test
    fun plainGuidanceStaysNeutral() {
        assertEquals(Tone.INFO, toneOf("还没有订阅地址，先添加一个"))
        assertEquals(Tone.INFO, toneOf("长按这一行即可修改提示语"))
        assertEquals(Tone.INFO, toneOf(""))
    }

    @Test
    fun rollbackHintIsNotGreen() {
        // 这句原本带「成功」二字，会被误判成绿色成功态
        assertEquals(Tone.INFO, toneOf("没有可回滚的版本（要先应用一次才会有）"))
    }
}
