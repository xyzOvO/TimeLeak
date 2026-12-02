package com.chengliu.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * `ExtraRules.matchInstall` 的正反例。
 *
 * 只验证判据本身，不改生产逻辑。目的是回答一个问题：
 * **如果把调用入口的包名限制放开，普通应用里的「取消」「暂不更新」会不会被误认成安装弹窗？**
 *
 * 判据有两条硬约束，正反例围绕它们展开：
 *   ① 同屏必须出现 `INSTALL_CONFIRM` 里的「安装 / 更新」类按钮；
 *   ② 拒绝按钮白名单精确匹配，候选多于一个就整个放弃。
 */
class ExtraRulesInstallTest {

    private val screenW = 1080

    private fun node(
        text: String = "",
        desc: String = "",
        id: String = "",
        w: Int = 220,
        h: Int = 96,
        left: Int = 40,
        top: Int = 1200,
        clickable: Boolean = true,
    ) = ExtraRules.Node(
        text = text,
        desc = desc,
        id = id,
        left = left,
        top = top,
        right = left + w,
        bottom = top + h,
        clickable = clickable,
    )

    // ---------- 正例 ----------

    @Test
    fun miuiFirstInstallHits() {
        val hit = ExtraRules.matchInstall(
            listOf(node(text = "继续安装"), node(text = "取消安装", left = 560)),
            screenW,
        )
        assertEquals(ExtraRules.Kind.INSTALL_CANCEL, hit?.kind)
        assertEquals("取消安装", hit?.label)
    }

    @Test
    fun miuiUpgradeHits() {
        val hit = ExtraRules.matchInstall(
            listOf(node(text = "继续更新"), node(text = "取消更新", left = 560)),
            screenW,
        )
        assertEquals("取消更新", hit?.label)
    }

    @Test
    fun dialogTextNodeNestedInClickableParentStillHits() {
        // MIUI 的拒绝按钮是 clickable 容器套一个不可点 TextView，
        // collect() 收到的是里面那个文字节点，尺寸像按钮就得放行。
        val hit = ExtraRules.matchInstall(
            listOf(
                node(text = "继续安装"),
                node(text = "取消安装", w = 260, h = 96, clickable = false, left = 560),
            ),
            screenW,
        )
        assertEquals("取消安装", hit?.label)
    }

    // ---------- 反例：普通应用场景 ----------

    @Test
    fun plainDialogWithoutInstallButtonNeverHits() {
        // 普通对话框：取消 / 确定。没有「安装」按钮 → 整条判据不成立。
        assertNull(
            ExtraRules.matchInstall(
                listOf(node(text = "确定"), node(text = "取消", left = 560)),
                screenW,
            )
        )
    }

    @Test
    fun paymentConfirmNeverHits() {
        assertNull(
            ExtraRules.matchInstall(
                listOf(node(text = "确认支付", w = 300), node(text = "取消", left = 560)),
                screenW,
            )
        )
    }

    @Test
    fun adPopupCloseNeverHits() {
        assertNull(
            ExtraRules.matchInstall(
                listOf(node(text = "跳过广告"), node(text = "关闭", left = 560)),
                screenW,
            )
        )
    }

    @Test
    fun updateDialogWithLaterButtonNeverHits() {
        // 「稍后」不在拒绝白名单里：安装向导中它可能是「稍后重启」，点了反而推进流程。
        assertNull(
            ExtraRules.matchInstall(
                listOf(node(text = "立即更新"), node(text = "稍后", left = 560)),
                screenW,
            )
        )
    }

    @Test
    fun twoCancelCandidatesNeverHits() {
        // 同屏两个拒绝候选 → 整个放弃，宁可不点。
        assertNull(
            ExtraRules.matchInstall(
                listOf(
                    node(text = "继续安装"),
                    node(text = "取消", left = 400),
                    node(text = "取消安装", left = 640),
                ),
                screenW,
            )
        )
    }

    @Test
    fun fullWidthButtonNeverHits() {
        // 整行样式（>= 45% 屏宽）不是按钮，是列表项或说明条。
        assertNull(
            ExtraRules.matchInstall(
                listOf(node(text = "继续安装", w = 400), node(text = "取消安装", w = 700, left = 40)),
                screenW,
            )
        )
    }

    @Test
    fun tinyNonClickableTextNeverHits() {
        // 说明文字里出现「取消更新」四个字，又窄又扁又不可点 → 不是按钮。
        assertNull(
            ExtraRules.matchInstall(
                listOf(
                    node(text = "继续更新"),
                    node(text = "取消更新", w = 100, h = 40, clickable = false, left = 560),
                ),
                screenW,
            )
        )
    }

    @Test
    fun duplicateLabelsCollapseToSingleCandidate() {
        // 同一个词出现两次（虚拟子节点重复收集）在这种判据下会被判成两个候选而放弃 ——
        // 这是既有行为，记录在此，防止有人以为它一定会命中。
        assertNull(
            ExtraRules.matchInstall(
                listOf(
                    node(text = "取消安装"),
                    node(text = "取消安装", left = 600),
                ),
                screenW,
            )
        )
    }
}
