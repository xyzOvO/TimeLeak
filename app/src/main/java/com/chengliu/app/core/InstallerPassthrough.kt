package com.chengliu.app.core

/**
 * readTree 的窗口分流判定（纯函数，便于回归测试）。
 *
 * 背景（真机 2026-12-01 B1 验证发现）：安装器包（如 com.miui.packageinstaller）
 * 同时存在于 SKIP_PKGS 与 INSTALLER_PKGS。旧的分支顺序里 SELF 判定排在安装拦截之前，
 * 于是安装器窗口一律被当成「系统窗口」直接跳过，安装拦截分支永远走不到。
 *
 * 这里把「是否按 SELF 跳过」收敛成一个纯判定：
 * 只有在安装拦截开启、且非观察模式时，才把安装器包从 SELF 里排除，
 * 让它落到 INSTALLER_PKGS 分支去跑 [ExtraRules.matchInstall]。
 * 其余情况（开关关闭 / 观察模式）维持原样，仍按 SELF 跳过。
 */
internal fun shouldAbortAsSelf(
    isSkipPkg: Boolean,
    isInstallerPkg: Boolean,
    extraInstall: Boolean,
    observe: Boolean,
): Boolean = isSkipPkg && !(extraInstall && !observe && isInstallerPkg)
