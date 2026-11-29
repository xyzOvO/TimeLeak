package com.chengliu.app.update

import android.content.Context
import java.io.File
import java.security.MessageDigest

enum class VerifyFail { NONE, SHA_MISMATCH, PACKAGE_MISMATCH, VERSION_MISMATCH, VERSION_NOT_NEWER, UNREADABLE }

data class VerifyResult(val ok: Boolean, val fail: VerifyFail = VerifyFail.NONE)

/** 安装前校验：完整性、包名、目标版本、是否真的更新。签名由系统安装器最终裁决。 */
object UpdateVerifier {
    /** 纯逻辑比对，JVM 可单测。actualCode<=0 视为读包失败。 */
    fun compare(
        expectedSha: String,
        actualSha: String,
        expectedCode: Long,
        actualCode: Long,
        expectedPkg: String,
        actualPkg: String,
        currentCode: Long,
    ): VerifyResult {
        if (expectedSha.isNotEmpty() && !expectedSha.equals(actualSha, ignoreCase = true))
            return VerifyResult(false, VerifyFail.SHA_MISMATCH)
        if (actualPkg.isNotEmpty() && actualPkg != expectedPkg)
            return VerifyResult(false, VerifyFail.PACKAGE_MISMATCH)
        if (actualCode <= 0L) return VerifyResult(false, VerifyFail.UNREADABLE)
        // 必须恰好是服务器声明的目标版本，挡住多源兜底拿回的旧包/错包
        if (expectedCode > 0L && actualCode != expectedCode)
            return VerifyResult(false, VerifyFail.VERSION_MISMATCH)
        if (actualCode <= currentCode)
            return VerifyResult(false, VerifyFail.VERSION_NOT_NEWER)
        return VerifyResult(true)
    }

    fun sha256(file: File): String = try {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            var n: Int
            while (input.read(buf).also { n = it } >= 0) md.update(buf, 0, n)
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) {
        ""
    }

    /** Android 侧读候选包的包名与 versionCode，交给 compare 裁决。 */
    @Suppress("DEPRECATION")
    fun verifyApk(context: Context, apk: File, info: ReleaseInfo, currentCode: Long): VerifyResult {
        val archive = try {
            context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        } catch (_: Exception) {
            null
        } ?: return VerifyResult(false, VerifyFail.UNREADABLE)
        val pkg = archive.packageName.orEmpty()
        val code = if (android.os.Build.VERSION.SDK_INT >= 28) {
            archive.longVersionCode
        } else {
            archive.versionCode.toLong()
        }
        return compare(info.sha256, sha256(apk), info.versionCode, code, context.packageName, pkg, currentCode)
    }
}
