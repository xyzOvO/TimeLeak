package com.chengliu.app.update

import android.content.Context
import com.chengliu.app.BuildConfig
import com.chengliu.app.core.AppPrefs
import com.chengliu.app.core.UpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed interface CheckResult {
    object Latest : CheckResult
    data class Available(val info: ReleaseInfo) : CheckResult
    data class Error(val message: String) : CheckResult
    /** 距上次自动检查未满间隔，本次跳过（手动检查不会走到这里）。 */
    object Skipped : CheckResult
}

/** 更新模块门面：检查节流、下载去重、校验、分享文本生成；UI 只消费结果。 */
object UpdateManager {
    suspend fun check(prefs: AppPrefs, force: Boolean): CheckResult {
        // 真正的循环放在普通函数里：withContext 的 lambda 是 inline，里面不能用 continue
        return withContext(Dispatchers.IO) { checkImpl(prefs, force) }
    }

    private fun checkImpl(prefs: AppPrefs, force: Boolean): CheckResult {
        val now = System.currentTimeMillis()
        // 自动检查 24h 节流；失败也记时间，避免无网络时每次启动都请求
        if (!force && now - prefs.lastUpdateCheckAt < UpdateConfig.AUTO_CHECK_INTERVAL_MS) {
            return CheckResult.Skipped
        }
        prefs.lastUpdateCheckAt = now
        val currentCode = BuildConfig.VERSION_CODE.toLong()
        val currentName = BuildConfig.VERSION_NAME
        var lastError = ""
        for (url in UpdateConfig.SOURCES) {
            val text = try {
                UpdateChecker.fetchText(url)
            } catch (e: Exception) {
                lastError = e.message.orEmpty()
                null
            } ?: continue
            val info = UpdateInfoParser.parse(text)
            if (info == null) {
                lastError = "更新信息格式不对"
                continue
            }
            // 缓存供关于页展示更新日志/分享，不额外请求
            prefs.releaseInfoCache = info
            val newer = VersionCompare.compare(info.versionCode, info.version, currentCode, currentName) > 0
            val dismissed = !force && info.versionCode <= prefs.updateDismissedCode
            return if (newer && !dismissed) CheckResult.Available(info) else CheckResult.Latest
        }
        return CheckResult.Error(
            if (lastError.isNotBlank()) "暂时无法检查更新：$lastError"
            else "暂时无法检查更新，请检查网络后重试",
        )
    }

    /** 下载到专用缓存目录；下载失败清掉半截文件。同一个目标复用一份文件，不重复建任务。 */
    suspend fun download(context: Context, info: ReleaseInfo, onProgress: (Long, Long) -> Unit): File? =
        withContext(Dispatchers.IO) {
            val dest = File(context.cacheDir, "updates/release-${info.versionCode}.apk")
            dest.parentFile?.mkdirs()
            val ok = UpdateChecker.download(listOf(info.downloadUrl), dest, onProgress)
            if (ok) dest else {
                runCatching { dest.delete() }
                null
            }
        }

    fun shareText(info: ReleaseInfo): String =
        ShareText.build(UpdateConfig.APP_NAME, info.version, info.downloadUrl, info.changelog)

    /** 缓存里没有有效信息时返回 null，调用方据此禁用分享/复制入口。 */
    fun cached(prefs: AppPrefs): ReleaseInfo? = prefs.releaseInfoCache

    /** 用户点「暂不更新」后记住版本号，下次自动检查不再弹（手动检查仍弹）。 */
    fun dismiss(prefs: AppPrefs, code: Long) {
        prefs.updateDismissedCode = code
    }
}
