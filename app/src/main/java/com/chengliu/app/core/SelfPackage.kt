package com.chengliu.app.core

/**
 * 判断某个前台包名是不是「我们自己的应用」。
 *
 * 为什么需要单独一个函数：debug 版带 `applicationIdSuffix = ".dev"`，包名是
 * `com.chengliu.app.dev`，与正式版 `com.chengliu.app` 不是同一个字符串。
 * 两个包同时装在手机上时，dev 版的跳过广告服务会把**正式版的界面**当成第三方
 * 应用去扫描 —— 真机实测（2026-12-03 01:11）：点掉了正式版主页的「跳过广告」
 * 入口，日志是 `点击已发出 跳过: geom|跳过广告||821,1363 分数=70 规则=builtin:跳过广告`。
 * 用户看到的现象就是「进设置页后总开关被关掉」。
 *
 * 判据：候选包名等于自身、等于自身去掉 `.dev`、或等于自身加上 `.dev`，都算自己。
 * 其余一律不算 —— 不按前缀模糊匹配，避免把 `com.chengliu.app.xxx` 之类真第三方
 * 应用误认成自己（那会直接漏跳）。
 */
internal fun isSelfPackage(candidate: String, selfPackage: String): Boolean {
    if (candidate.isEmpty() || selfPackage.isEmpty()) return false
    if (candidate == selfPackage) return true
    if (candidate == selfPackage.removeSuffix(".dev")) return true
    return candidate == "$selfPackage.dev"
}
