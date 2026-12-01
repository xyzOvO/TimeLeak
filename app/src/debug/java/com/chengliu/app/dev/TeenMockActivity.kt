package com.chengliu.app.dev

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 只在 debug 构建里存在的验证用弹窗，不进 release 包。
 *
 * 形态是照虎牙那个「青少年模式」弹窗捏的（真机实测数据）：
 *   - 整窗 770×819 px（在 1080 宽、density 2.75 的机器上 ≈ 280×298 dp）
 *   - 主按钮 576×120 px（≈ 209×44 dp），黄色圆角，文字「我知道了」
 *   - 另有一个「设置青少年模式」文字，它**不该**被点（不在白名单里）
 *
 * 点击后关窗并记一笔，这样「跳过引擎真的点中了」是可见的，而不是只看日志。
 */
class TeenMockActivity : Activity() {

    private var dlg: Dialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showMock()
    }

    override fun onResume() {
        super.onResume()
        if (dlg?.isShowing != true) showMock()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun showMock() {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        d.setCanceledOnTouchOutside(false)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(26), dp(30), dp(26), dp(26))
            gravity = Gravity.CENTER_HORIZONTAL
        }

        root.addView(TextView(this).apply {
            text = "青少年模式"
            textSize = 19f
            setTextColor(Color.parseColor("#1A1A1A"))
            gravity = Gravity.CENTER
        })

        root.addView(TextView(this).apply {
            text = "为呵护未成年人健康成长，特别推出青少年模式，该模式下部分功能无法正常使用。" +
                "请监护人主动选择，并设置监护密码。"
            textSize = 14f
            setTextColor(Color.parseColor("#666666"))
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(4))
        })

        // 这个不该被点：它不在 TEEN_DISMISS 白名单里。
        root.addView(TextView(this).apply {
            text = "设置青少年模式"
            textSize = 15f
            setTextColor(Color.parseColor("#E6A23C"))
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(16))
            setOnClickListener {
                Toast.makeText(this@TeenMockActivity, "⚠ 点到了「设置青少年模式」（不该发生）", Toast.LENGTH_LONG).show()
            }
        })

        root.addView(Button(this).apply {
            text = "我知道了"
            textSize = 17f
            setTextColor(Color.parseColor("#3A2E00"))
            isAllCaps = false
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(Color.parseColor("#FDD34E"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(209), dp(44))
            setOnClickListener {
                Toast.makeText(this@TeenMockActivity, "✓ 跳过引擎点中了「我知道了」", Toast.LENGTH_SHORT).show()
                d.dismiss()
            }
        })

        d.setContentView(root)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(dp(280), dp(298))
            setGravity(Gravity.CENTER)
        }
        d.show()
        dlg = d
    }
}
