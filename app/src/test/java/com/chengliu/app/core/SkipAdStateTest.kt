package com.chengliu.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 无障碍服务连接态回归。
 *
 * 背景：connected 曾是 `liveToken != 0 || now - lastEventAt < 60_000L`，
 * onDisconnected 只清 liveToken 不清 lastEventAt —— 服务销毁后 60 秒内
 * UI 仍显示「正在工作」（Health / DetailScreen / ExtraPages 三处消费方都被骗）。
 */
class SkipAdStateTest {

    @Test
    fun disconnectImmediatelyDropsConnectedEvenWithRecentEvent() {
        val token = SkipAdState.onConnected()
        SkipAdState.lastEventAt = System.currentTimeMillis()
        assertTrue(SkipAdState.connected)

        SkipAdState.onDisconnected(token)
        // 服务已销毁：即使刚才有事件，也不能再报告「正在工作」。
        assertFalse(SkipAdState.connected)
    }

    @Test
    fun staleDisconnectDoesNotClearNewerConnection() {
        val old = SkipAdState.onConnected()
        val fresh = SkipAdState.onConnected()
        SkipAdState.onDisconnected(old)
        // 旧实例的 onDestroy 迟到，不能误清新实例。
        assertTrue(SkipAdState.connected)
        SkipAdState.onDisconnected(fresh)
        assertFalse(SkipAdState.connected)
    }
}
