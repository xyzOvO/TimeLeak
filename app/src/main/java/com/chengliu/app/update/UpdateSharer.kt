package com.chengliu.app.update

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent

/** 分享文本生成：纯函数，可 JVM 单测；更新日志为空时不产生空白段落。 */
object ShareText {
    fun build(appName: String, version: String, url: String, changelog: List<String>): String {
        val sb = StringBuilder()
        sb.append(appName).append(" - ").append(version).append('\n')
        val lines = changelog.filter { it.isNotBlank() }
        if (lines.isNotEmpty()) {
            sb.append("\n更新内容：\n")
            lines.forEach { sb.append("- ").append(it).append('\n') }
        }
        sb.append("\n下载地址：\n").append(url)
        return sb.toString()
    }
}

object UpdateSharer {
    /** 系统原生分享面板；返回 false 表示没有可用分享应用，调用方降级为复制。 */
    fun share(context: Context, text: String): Boolean {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        return try {
            context.startActivity(Intent.createChooser(intent, "分享下载链接"))
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 只复制经过 HTTPS 校验的地址，非 HTTPS 直接拒绝。 */
    fun copy(context: Context, url: String): Boolean {
        if (!UpdateInfoParser.isHttps(url)) return false
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("下载链接", url))
            true
        } catch (_: Exception) {
            false
        }
    }
}
