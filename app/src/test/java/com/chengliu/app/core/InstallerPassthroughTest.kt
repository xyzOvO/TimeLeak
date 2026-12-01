package com.chengliu.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 安装器窗口分流回归（真机 B1 2026-12-01 发现）。
 *
 * com.miui.packageinstaller 同时在 SKIP_PKGS 与 INSTALLER_PKGS 里。
 * 旧逻辑把 isSkipPkg 的 SELF 判定排在安装拦截之前，导致安装拦截分支永远走不到，
 * scanInstall() 从未执行 —— 即使「拦截安装弹窗」开关已打开。
 */
class InstallerPassthroughTest {

    private fun installer() = shouldAbortAsSelf(
        isSkipPkg = true,
        isInstallerPkg = true,
        extraInstall = true,
        observe = false,
    )

    @Test
    fun installerWithBlockEnabledMustNotAbortAsSelf() {
        // 安装拦截开启、非观察：安装器包必须放过 SELF，落到 INSTALLER_PKGS 分支。
        assertFalse(installer())
    }

    @Test
    fun installerWithBlockDisabledStillAbortsAsSelf() {
        val abort = shouldAbortAsSelf(
            isSkipPkg = true,
            isInstallerPkg = true,
            extraInstall = false,
            observe = false,
        )
        // 开关关闭：维持原样，按系统窗口跳过，不做无谓扫描。
        assertTrue(abort)
    }

    @Test
    fun installerInObserveModeStillAbortsAsSelf() {
        val abort = shouldAbortAsSelf(
            isSkipPkg = true,
            isInstallerPkg = true,
            extraInstall = true,
            observe = true,
        )
        // 观察模式：不执行任何点击，也不需要取树，按 SELF 跳过。
        assertTrue(abort)
    }

    @Test
    fun nonInstallerSkipPkgAlwaysAbortsAsSelf() {
        val abort = shouldAbortAsSelf(
            isSkipPkg = true,
            isInstallerPkg = false,
            extraInstall = true,
            observe = false,
        )
        // 普通系统窗口（桌面/状态栏）即使在拦截模式也要跳过。
        assertTrue(abort)
    }

    @Test
    fun nonSkipInstallerDoesNotAbortAsSelf() {
        val abort = shouldAbortAsSelf(
            isSkipPkg = false,
            isInstallerPkg = true,
            extraInstall = true,
            observe = false,
        )
        // 不在 SKIP_PKGS 的安装器包本就不该被 SELF 拦。
        assertFalse(abort)
    }
}
