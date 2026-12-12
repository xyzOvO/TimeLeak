package com.chengliu.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateModelsTest {
    private fun json(
        version: String = "2.0.0",
        code: Long = 42,
        url: String = "https://example.com/app.apk",
        sha: String = "a".repeat(64),
        changelog: String = "[\"新增功能\",\"修复问题\"]",
        extras: String = "",
    ) = """{"version":"$version","versionCode":$code,"changelog":$changelog,"downloadUrl":"$url","sha256":"$sha","fileSize":12345,"publishedAt":"2026-11-30T08:00:00+08:00"$extras}"""

    @Test
    fun parsesFullInfo() {
        val info = UpdateInfoParser.parse(json())
        assertNotNull(info)
        assertEquals("2.0.0", info!!.version)
        assertEquals(42L, info.versionCode)
        assertEquals(listOf("新增功能", "修复问题"), info.changelog)
        assertEquals("https://example.com/app.apk", info.downloadUrl)
        assertEquals(12345L, info.fileSize)
        assertEquals("2026-11-30T08:00:00+08:00", info.publishedAt)
    }

    @Test
    fun legacyApkFieldIsAccepted() {
        val s = json().replace("\"downloadUrl\":\"https://example.com/app.apk\"", "\"apk\":\"https://example.com/app.apk\"")
        assertEquals("https://example.com/app.apk", UpdateInfoParser.parse(s)!!.downloadUrl)
    }

    @Test
    fun rejectsNonHttpsUrl() {
        assertNull(UpdateInfoParser.parse(json(url = "http://example.com/app.apk")))
    }

    @Test
    fun rejectsInvalidSha() {
        assertNull(UpdateInfoParser.parse(json(sha = "xyz")))
    }

    @Test
    fun rejectsMissingFields() {
        assertNull(UpdateInfoParser.parse("{}"))
        assertNull(UpdateInfoParser.parse(json(version = "")))
        assertNull(UpdateInfoParser.parse(json(code = 0)))
    }

    @Test
    fun malformedJsonFailsSafely() {
        assertNull(UpdateInfoParser.parse("{ broken }"))
    }

    @Test
    fun emptyChangelogIsAllowed() {
        val info = UpdateInfoParser.parse(json(changelog = "[]"))
        assertNotNull(info)
        assertTrue(info!!.changelog.isEmpty())
    }

    @Test
    fun notesFallbackWhenNoChangelog() {
        val s = json(changelog = "[]", extras = ",\"notes\":\"综合说明\"")
        assertEquals(listOf("综合说明"), UpdateInfoParser.parse(s)!!.changelog)
    }

    @Test
    fun roundTripCache() {
        val info = UpdateInfoParser.parse(json())!!
        val restored = UpdateInfoParser.parse(info.toJson())
        assertEquals(info, restored)
    }

    @Test
    fun parsesRealRepoUpdateJson() {
        // 钉死 v1.8.4/v1.8.5 回归：仓库根 update.json 必须带 sha256，否则应用内更新「格式不对」
        val real = """{"version":"1.8.5","versionCode":43,"changelog":["修复"],"downloadUrl":"https://cdn.jsdelivr.net/gh/xyzOvO/TimeLeak@main/app-release.apk","sha256":"9f43aa815843e73e2e4bb75c5a1c114eceb7c09f4732f79131549f24fa87fb4b","fileSize":8165962,"publishedAt":"2026-12-12","notes":"说明","apk":"https://cdn.jsdelivr.net/gh/xyzOvO/TimeLeak@main/app-release.apk"}"""
        val info = UpdateInfoParser.parse(real)
        assertNotNull(info)
        assertEquals("1.8.5", info!!.version)
        assertEquals(43L, info.versionCode)
        assertEquals(8165962L, info.fileSize)
    }

    @Test
    fun realRepoJsonWithoutShaIsRejected() {
        // 回归根因：v1.8.4 的 update.json 删掉 sha256 后解析为 null
        val noSha = """{"version":"1.8.5","versionCode":43,"changelog":["修复"],"downloadUrl":"https://cdn.jsdelivr.net/gh/xyzOvO/TimeLeak@main/app-release.apk"}"""
        assertNull(UpdateInfoParser.parse(noSha))
    }
}

class VersionCompareTest {
    @Test
    fun codeTakesPriorityOverName() {
        assertTrue(VersionCompare.compare(20, "9.9.9", 19, "1.0.0") > 0)
        assertTrue(VersionCompare.compare(18, "99.0", 19, "1.0") < 0)
    }

    @Test
    fun equalCodeFallsBackToSemantic() {
        assertTrue(VersionCompare.compare(1, "1.10.0", 1, "1.9.0") > 0)
        assertTrue(VersionCompare.compare(1, "v2.0", 1, "1.99") > 0)
        assertEquals(0, VersionCompare.compare(1, "1.0.0", 1, "1.0"))
    }
}

class UpdateVerifierLogicTest {
    private val sha = "b".repeat(64)

    @Test
    fun allChecksPass() {
        val r = UpdateVerifier.compare(sha, sha, 42, 42, "com.x", "com.x", 41)
        assertTrue(r.ok)
    }

    @Test
    fun shaMismatchRejected() {
        val r = UpdateVerifier.compare(sha, "c".repeat(64), 42, 42, "com.x", "com.x", 41)
        assertFalse(r.ok)
        assertEquals(VerifyFail.SHA_MISMATCH, r.fail)
    }

    @Test
    fun packageMismatchRejected() {
        val r = UpdateVerifier.compare(sha, sha, 42, 42, "com.x", "com.evil", 41)
        assertFalse(r.ok)
        assertEquals(VerifyFail.PACKAGE_MISMATCH, r.fail)
    }

    @Test
    fun versionMismatchRejected() {
        val r = UpdateVerifier.compare(sha, sha, 42, 41, "com.x", "com.x", 40)
        assertFalse(r.ok)
        assertEquals(VerifyFail.VERSION_MISMATCH, r.fail)
    }

    @Test
    fun olderOrSamePackageRejected() {
        // 目标版本与实际版本一致（否则先命中 VERSION_MISMATCH），但都不比当前版本新
        val r = UpdateVerifier.compare(sha, sha, 41, 41, "com.x", "com.x", 41)
        assertFalse(r.ok)
        assertEquals(VerifyFail.VERSION_NOT_NEWER, r.fail)
    }

    @Test
    fun unreadablePackageRejected() {
        val r = UpdateVerifier.compare(sha, sha, 42, 0, "com.x", "com.x", 41)
        assertFalse(r.ok)
        assertEquals(VerifyFail.UNREADABLE, r.fail)
    }
}

class ShareTextTest {
    @Test
    fun includesNameVersionAndUrl() {
        val s = ShareText.build("Demo App", "2.0.0", "https://example.com/app.apk", listOf("新增 A", "优化 B"))
        assertTrue(s.contains("Demo App - 2.0.0"))
        assertTrue(s.contains("- 新增 A"))
        assertTrue(s.contains("- 优化 B"))
        assertTrue(s.contains("https://example.com/app.apk"))
    }

    @Test
    fun emptyChangelogProducesNoBlankSection() {
        val s = ShareText.build("Demo App", "2.0.0", "https://example.com/app.apk", emptyList())
        assertFalse(s.contains("更新内容"))
        assertFalse(s.contains("\n\n\n"))
    }

    @Test
    fun blankLinesAreSkipped() {
        val s = ShareText.build("Demo App", "2.0.0", "https://example.com/app.apk", listOf("", "  称   ", "有效"))
        assertFalse(s.contains("- \n"))
        assertTrue(s.contains("- 有效"))
    }
}

class HttpsUrlTest {
    @Test
    fun acceptsHttps() {
        assertTrue(UpdateInfoParser.isHttps("https://example.com/app.apk"))
    }

    @Test
    fun rejectsHttpAndJunk() {
        assertFalse(UpdateInfoParser.isHttps("http://example.com/app.apk"))
        assertFalse(UpdateInfoParser.isHttps("file:///tmp/app.apk"))
        assertFalse(UpdateInfoParser.isHttps("https://"))
        assertFalse(UpdateInfoParser.isHttps("not a url"))
    }
}
