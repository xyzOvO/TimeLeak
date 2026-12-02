package com.chengliu.app.core

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import java.util.concurrent.Executor

/**
 * 无障碍截屏通道。
 *
 * 某聊天应用 8.0.80 起无障碍树全空（实测 0 节点），但截屏没有 FLAG_SECURE，
 * `AccessibilityService.takeScreenshot()` 能拿到真实像素 —— 真机实测
 * （Redmi K30S / MIUI 13 / API 33）成功，且 `canTakeScreenshot` 声明后
 * dumpsys 里 capabilities 出现 32（CAN_TAKE_SCREENSHOT）。
 *
 * 这条通道只用来兜「树读不到」的某聊天应用发图页，其他场景一律不走。
 */
object GalleryShot {

    /** API 30 才有 takeScreenshot。 */
    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /**
     * 截一张，分析「原图」圆圈。
     *
     * 回调可能拿到 null：不支持、系统拒绝、截到全黑、或这一屏根本没有那个圆圈。
     * 调用方必须把 null 当成「不动手」，不能当成「没勾选」。
     */
    fun probe(
        svc: AccessibilityService,
        exec: Executor,
        callback: (OriginalCircle.Probe?) -> Unit,
    ) {
        if (!supported()) {
            callback(null)
            return
        }
        try {
            svc.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                exec,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        var bmp: Bitmap? = null
                        try {
                            val hb = result.hardwareBuffer
                            val wrapped = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                            bmp = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                            hb.close()
                            val b = bmp
                            if (b == null) {
                                callback(null)
                                return
                            }
                            val w = b.width
                            val h = b.height
                            val pixels = IntArray(w * h)
                            b.getPixels(pixels, 0, w, 0, 0, w, h)
                            callback(OriginalCircle.locate(pixels, w, h))
                        } catch (t: Throwable) {
                            android.util.Log.i("SkipAd", "截屏分析失败: ${t.javaClass.simpleName} ${t.message}")
                            callback(null)
                        } finally {
                            bmp?.recycle()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        android.util.Log.i("SkipAd", "截屏失败 errorCode=$errorCode")
                        callback(null)
                    }
                },
            )
        } catch (t: Throwable) {
            android.util.Log.i("SkipAd", "截屏调用异常: ${t.javaClass.simpleName} ${t.message}")
            callback(null)
        }
    }
}
