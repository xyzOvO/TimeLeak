package com.chengliu.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 订阅内容形状检查：域名名单与 JSON5 订阅的判据必须分开。
 *
 * 起因：GKD 的默认订阅在 npmmirror 上是 minify 过的单行文件（548K / 最长行
 * 514127 字符），用「一行超过 2000 字符」去拦它，等于让它永远无法更新 ——
 * 界面还能算出「1294 条 vs 1294 条、新增 0 移除 0」，然后不许应用。
 */
class SubGuardShapeTest {

    @Test
    fun minifiedJson5OnSingleLineIsAccepted() {
        // 模拟现网形态：整个 JSON 一行，长度远超 2000。
        val json = "{" + (1..4000).joinToString(",") { "id:$it" } + "}"
        assertNull(SubGuard.shapeBlock(json))
    }

    @Test
    fun overlongLineInDomainListIsBlocked() {
        val list = "0.0.0.0 " + "a".repeat(2001)
        assertEquals("存在超过 2000 字符的超长行", SubGuard.shapeBlock(list))
    }

    @Test
    fun normalDomainListIsAccepted() {
        val list = "0.0.0.0 ads.example.com\n0.0.0.0 tracker.example.org\n"
        assertNull(SubGuard.shapeBlock(list))
    }

    @Test
    fun oversizedJsonIsBlocked() {
        // 8MB 上限：给现网 548K 留十几倍余量，同时挡住「整份规则撑爆内存」。
        val huge = "{" + "a".repeat(8 * 1024 * 1024) + "}"
        assertEquals("订阅体积超过 8MB", SubGuard.shapeBlock(huge))
    }

    @Test
    fun minifiedJson5StillCountsRules() {
        // 差异预览那行「1294 条」也必须是真数：GKD 的 matches 是不带引号的 key 加单引号值，
        // 少认一种写法就会在「形状检查已放行」之后紧接着被 `after == 0` 拦下来。
        val body = "{id:0,name:'默认订阅',version:186,globalGroups:[" +
            (1..1294).joinToString(",") {
                "{name:'g$it',rules:[{matches:'[id=\"x.y:id/v$it\"][text=\"跳过\"]'}]}"
            } + "]}"
        assertEquals(1294, SubGuard.countRules(body))
        assertNull(SubGuard.shapeBlock(body))
    }

    @Test
    fun emptyContentIsNotAShapeProblem() {
        // 空内容由调用方的 `after == 0` 那条拦，形状检查不管。
        assertNull(SubGuard.shapeBlock(""))
    }

    @Test
    fun anyMatchesCountsAsRulesButExcludeMatchesDoesNotDoubleCount() {
        // 社区续更源用 anyMatches 数组表达「或」选择器；只认 matches 会把
        // 只用 anyMatches 的订阅判成 0 条、触发「没有解析出任何规则」误拦。
        // 同一条规则里 excludeMatches 是排除条件，不能当成两条规则重复计。
        val body = "{globalGroups:[{rules:[" +
            "{matches:'[text=\"跳过\"]',excludeMatches:'[text=\"跳过片\"]'}," +
            "{anyMatches:['[text=\"跳过广告\"]']}" +
            "]}]}"
        assertEquals(2, SubGuard.countRules(body))
    }
}
