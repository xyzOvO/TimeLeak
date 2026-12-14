package com.chengliu.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 观察界面展示的 label 必须与评分用的 label 一致：text 为空时取 desc。
 *
 * 2026-12-14 记录 1/2：界面显示「文本：(无)」，依据却是「明确跳过 +45」——
 * 因为评分 label = text.ifEmpty { desc }，而界面只显示 text。这里锁住
 * DecisionModel.label 的口径：text 空时必须回落到 desc，观察界面据此显示。
 */
class ObservationLabelTest {

    @Test
    fun labelFallsBackToDescWhenTextEmpty() {
        val f = NodeFacts(text = "", desc = "关闭按钮", id = "com.microsoft.emmx:id/edge_translate_close_button")
        assertEquals("关闭按钮", f.label)
    }

    @Test
    fun labelPrefersTextWhenPresent() {
        val f = NodeFacts(text = "跳过", desc = "关闭按钮", id = "")
        assertEquals("跳过", f.label)
    }
}
