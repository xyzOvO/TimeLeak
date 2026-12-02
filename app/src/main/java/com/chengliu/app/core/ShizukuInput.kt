package com.chengliu.app.core

import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.util.concurrent.TimeUnit

/**
 * 用 Shizuku（shell uid）注入触摸。
 *
 * 为什么需要第二条注入通道：某视频应用这类开屏广告会拒掉无障碍通道的点击。
 * 真机对照实验（同一轮冷启动、同一坐标 977,161）：
 * - `performAction(ACTION_CLICK)`（整屏祖先 / 跳过节点自身）→ 返回 true，页面不动
 * - `dispatchGesture(坐标)` → 返回 true，页面不动
 * - `adb shell input tap 977 161` → 4 秒后画面切到首页，跳过成功
 *
 * 第一版实现走 `IInputManager.injectInputEvent`（经 ShizukuBinderWrapper 转发），
 * 真机上 inject 返回 true、日志也打出了「坐标点击走 Shizuku 通道」，但页面同样
 * 纹丝不动，和 `input` 命令的结果对不上。为了和已经验证有效的那条路完全等价，
 * 这里改成直接让 Shizuku 起一个 `input tap` 子进程 —— 它就是 adb shell 跑的那条
 * 命令本身，省掉推断 MotionEvent 参数是否被系统丢弃的风险。
 *
 * 代价是每次点击 fork 一个进程（实测百毫秒量级），落在一个本该几百毫秒完成的
 * 点击链路上可以接受。拿不到权限、Shizuku 没运行、子进程失败时一律返回 false，
 * 调用方退回原来的无障碍路径。
 */
object ShizukuInput {

    /** 授权后由 UI 层调用；Shizuku 的重启会清掉权限，调用前都要重新判一次。 */
    const val REQUEST_CODE = 4213

    /** 子进程最多等这么久，超时按失败处理，免得把扫描线程挂死。 */
    private const val TIMEOUT_MS = 1500L

    /**
     * `Shizuku.newProcess` 在 13.1.5 里是 private static（编译期直接调会报
     * "Cannot access 'newProcess': it is private in 'Shizuku'"），只能反射。
     * 它本身不是隐藏 API，只是库作者没公开，反射拿到的仍是同一个实现。
     */
    @Volatile
    private var newProcessMethod: java.lang.reflect.Method? = null

    /** 一旦确认这条路走不通（没有权限 / 子进程起不来），本次进程内不再重试。 */
    @Volatile
    private var disabled = false

    fun available(): Boolean {
        if (disabled) return false
        return try {
            if (!Shizuku.pingBinder()) return false
            Shizuku.checkSelfPermission() == 0
        } catch (t: Throwable) {
            false
        }
    }

    /** 没授权时向用户要一次；必须在主线程调用。 */
    fun requestPermission() {
        try {
            if (!Shizuku.pingBinder()) return
            if (Shizuku.isPreV11() || Shizuku.checkSelfPermission() == 0) return
            Shizuku.requestPermission(REQUEST_CODE)
        } catch (t: Throwable) {
            android.util.Log.w("SkipAd", "Shizuku 授权请求失败: ${t.javaClass.simpleName}")
        }
    }

    /** @return true 表示这次点击已经被 Shizuku 通道发出并成功返回。 */
    fun tap(x: Float, y: Float): Boolean {
        if (!available()) return false
        return try {
            val proc = newProcess(
                arrayOf("input", "tap", x.toInt().toString(), y.toInt().toString()),
            )
            val finished = proc.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val code = if (finished) proc.exitValue() else -1
            if (!finished) proc.destroy()
            if (code != 0) {
                android.util.Log.w(
                    "SkipAd",
                    "Shizuku input tap 异常退出: finished=$finished code=$code",
                )
            }
            code == 0
        } catch (t: Throwable) {
            android.util.Log.w(
                "SkipAd",
                "Shizuku 注入失败，退回无障碍通道: ${t.javaClass.simpleName} ${t.message}",
            )
            disabled = true
            false
        }
    }

    private fun newProcess(cmd: Array<String>): Process {
        val m = newProcessMethod ?: run {
            val arrCls = Array<String>::class.java
            Class.forName("rikka.shizuku.Shizuku")
                .getDeclaredMethod("newProcess", arrCls, arrCls, String::class.java)
                .also {
                    it.isAccessible = true
                    newProcessMethod = it
                }
        }
        return m.invoke(null, cmd, null, null) as Process
    }
}
