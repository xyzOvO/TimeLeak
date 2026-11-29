package com.chengliu.app.update

/**
 * 更新信息地址集中在此处，便于以后更换更新服务器。
 * raw 为主、jsDelivr 为备；两个地址都指向仓库根的同一个 update.json。
 */
object UpdateConfig {
    const val APP_NAME = "Time Leak"
    const val GITHUB_RAW = "https://raw.githubusercontent.com/xyzOvO/TimeLeak/main/update.json"
    const val JSDELIVR = "https://cdn.jsdelivr.net/gh/xyzOvO/TimeLeak@main/update.json"
    val SOURCES = listOf(GITHUB_RAW, JSDELIVR)
    const val AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000
}
