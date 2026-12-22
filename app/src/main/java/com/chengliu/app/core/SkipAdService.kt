package com.chengliu.app.core

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.chengliu.app.BuildConfig

/**
 * 自动跳过开屏广告 / 弹窗 + 摇一摇落地页回退。
 *
 * 三条来自开源实现（GKD / Android-Touch-Helper / ad-skipper）的关键经验：
 *
 *  1. **不能只靠事件驱动**。开屏广告往往在启动过渡结束之后才渲染，而且不发
 *     任何无障碍事件，只监听 `TYPE_WINDOW_CONTENT_CHANGED` 会整场错过。
 *     所以进入新窗口后有一段时间的主动轮询（见 [pollTask]）。
 *  2. **启动过渡期间屏幕上是上一次会话的快照**，换窗口那次 force 扫描本来
 *     就拿不到按钮，所以主动轮询只需等 [FIRST_POLL_DELAY_MS] 让动画过去。
 *  3. **点完要复查**。命中后如果按钮还在，说明那一下没生效（常见于倒计时
 *     控件吞掉了点击），下一轮继续试，但同一个控件最多 [MAX_SAME_CLICKS] 次，
 *     避免在页面上反复戳同一个位置。
 *
 * 所有判断都在本机完成，不读取、不上传、不落盘任何界面内容。
 */
class SkipAdService : AccessibilityService() {

    /**
     * 节点树的**短期快照**：全部是纯数据，不持有 AccessibilityNodeInfo。
     * 真正的节点只在本次扫描期间放在 [scanNodes] 里，扫描结束后统一释放。
     */
    private data class Ref(
        val nodeIndex: Int,
        val text: String,
        val desc: String,
        val id: String,
        val bounds: Rect,
        val cls: String,
        val clickable: Boolean,
    )

    private val prefs by lazy { AppPrefs(this) }
    private val handler = Handler(Looper.getMainLooper())

    /** 规则解析单线程：几百 KB 的订阅不能在主线程解析，否则抬手就是 ANR。 */
    @Volatile
    private var ruleLoader = newRuleLoader()

    /** 规则线程池：destroy 后同实例可能被重新 bind，池子已经 shutdown，用前必须确认活着。 */
    @Synchronized
    private fun ruleRunner(): java.util.concurrent.ExecutorService {
        val cur = ruleLoader
        if (!cur.isShutdown) return cur
        val made = newRuleLoader()
        ruleLoader = made
        android.util.Log.i("SkipAd", "规则线程已重建")
        return made
    }

    /**
     * 取树专用线程。`rootInActiveWindow` 与节点属性全是跨进程调用，单次 2~645ms，
     * 必须离开无障碍主线程，否则事件处理和点击都被堵在队列后面。
     * 单线程是有意的：同一时刻只让一棵树在被读。
     */
    @Volatile
    private var scanWorker: java.util.concurrent.ExecutorService = newScanWorker()

    /**
     * 系统会在冷启动/装框时把无障碍服务 destroy 掉再 rebind，实例可能还是同一个。
     * [onDestroy] 已经 shutdownNow 的线程池不会自己复活，所以每次派活前确认还活着，
     * 关了就新起一个 —— 否则 rebind 之后扫描整段静默（真机踩过：连续十余条「线程已关闭」）。
     */
    @Synchronized
    private fun worker(): java.util.concurrent.ExecutorService {
        val w = scanWorker
        if (!w.isShutdown) return w
        val fresh = newScanWorker()
        scanWorker = fresh
        android.util.Log.i("SkipAd", "扫描线程已重建")
        return fresh
    }

    private var curPkg: String? = null
    private var curAct: String? = null

    /** 当前窗口的切换时刻，用来算「开屏时间窗」。 */
    private var windowAt = 0L

    /** 前台应用切换时刻（给摇一摇判定用）。 */
    private var fgAt = 0L
    private var lastInteractAt = 0L
    @Volatile
    private var lastScanAt = 0L
    private var lastGestureAt = 0L

    /** 上次「记忆直点」的时间。同一个窗口只提前点一次，别连点。 */
    private var lastMemoryTapAt = 0L
    private var lastBackAt = 0L
    private var lastClickKey = ""
    private var lastClickAt = 0L

    /** 上次点击控件「不含位置」的标识与左上角，用来按容差认同一个控件。 */
    private var lastClickBase = ""
    private var lastClickLeft = 0
    private var lastClickTop = 0

    /** 同一个控件本次窗口内点了几次。 */
    private val clickCounts = HashMap<String, Int>()

    /** 本次窗口累计点击次数，封顶后不再折腾。 */
    private var sessionClicks = 0
    @Volatile
    private var scanning = false
    /** 占住扫描槽位的时刻；worker 卡死时靠它把槽位抢回来。 */
    @Volatile
    private var scanningSince = 0L
    /** 服务已销毁：此后任何事件都不要再派活（否则会把刚 shutdown 的线程池又建起来）。 */
    @Volatile
    private var destroyed = false
    private var lastCache = ""
    private var lastCustom = ""
    private var lastSyncAt = 0L
    private var eventCount = 0
    private var isPolling = false

    /**
     * 存活心跳：真机出现过「进程在、Bound services 在、prefs 开着，但一条日志都不出」的静默。
     * 只靠事件日志分不清是「没收到事件」还是「收到了但全被闸门挡掉」——那行日志有
     * eventCount < 20 的限制。这里每 30 秒无条件留一句，用于判断事件链还通不通。
     */
    private var beatEvents = 0


    /** 本次服务实例在 [SkipAdState] 里的令牌，销毁时只清自己。 */
    private var stateToken = 0

    /** 当前应用的跳过策略；用户在界面改档位后最多 5 秒生效。 */
    private var currentPolicy = SkipPolicy(PolicyMode.FULL)
    private var policyPkg = ""
    private var policyAt = 0L

    /** 本次扫描的上下文，click() 用它做广告类型判定。无障碍回调都在主线程。 */
    private var scanInSplash = false
    private var scanScreenW = 0
    private var scanScreenH = 0

    /** 应用内弹窗每个会话最多关一次，且必须避开用户正在操作的时候。 */
    private var popupClicks = 0
    private var lastPopupScanAt = 0L

    private var lastRejectLogAt = 0L

    // ---------------- 评分 / 观察 / 冷却 / 扫描优化 ----------------

    /** 点击成功后进入冷却，同窗口内不再点；换窗口（fresh）时清零。 */
    private var cooldownUntil = 0L

    // ---------------- 点击效果复核 ----------------
    // 「点到了」和「跳过了」是两件事：performAction 返回 true 只说明控件接受了动作。
    // 点击后隔 [EFFECT_CHECK_MS] 回来复核页面有没有真的变化，变了才算跳过成功。

    /** 已发出、等待复核的那次点击。 */
    private var pendingDecision: Decision? = null
    private var pendingPkg: String? = null
    private var pendingAct: String? = null
    private var pendingViewId = ""
    private var pendingKey = ""
    private var pendingAt = 0L
    private var pendingWindowAt = 0L
    private var pendingVerifyMs = 0

    /** 第一次复核还挂着控件时，是否已经放过宽限轮。 */
    private var pendingGraceUsed = false

    private val effectCheck = object : Runnable {
        override fun run() {
            verifyEffect()
        }
    }

    /** 本窗口是不是「从外部新进来的」，评分时用来决定是否重置冷却。 */
    private var windowFresh = false

    /** 本次扫描是不是「12 秒之后的弹窗轮」。 */
    private var scanPopupRound = false

    /** 安全观察模式缓存值，由 syncEngine() 跟随配置热更新。 */
    @Volatile
    private var observe = false
    /** 快路径：按上一轮命中的控件 id 直取节点，省掉整棵树遍历。 */
    @Volatile
    private var fastPath = true
    /** 几何猜测：无文字可点的小控件也当候选（自绘跳过按钮只能这么跳）。 */
    // 与 AppPrefs.skipGeoTap 保持一致：默认关。几何猜测在真机上误判过两次
    // （普通设置页右上角的「去设置」被当成自绘跳过按钮），要开必须由用户手动打开。
    @Volatile
    private var geoTap = false
    /** 允许猜无文字跳过按钮的应用白名单，由 syncFlags() 跟随配置热更新。 */
    @Volatile
    private var guessApps: Set<String> = emptySet()
    /** 本开屏窗口已经猜过几次；换窗口清零，上限由 [GuessTargets.maxTries] 决定。 */
    private var geoTries = 0

    /** 高级开关缓存：附加动作、圆形倒计时、手势兜底、跳过提示。每次事件同步一次。 */
    private var extraTeen = false
    private var extraWechat = false
    private var extraSendOriginal = false

    /** 上次替用户勾「原图」的时刻。
     *
     *  用户可能是**故意**取消勾选（想省流量、想发压缩图）。勾过一次之后
     *  [SEND_ORIGINAL_GAP_MS] 内不再勾回，免得跟用户较劲；用时间窗而不是布尔量，
     *  是因为微信点一下复选框就会发窗口状态事件，布尔标记会被反复复位。 */
    private var lastSendOriginalAt = 0L
    @Volatile
    private var extraInstall = false
    /** 安装拦截测试模式：只放开安装拦截的 2 次上限，300ms 冷却与 600ms 扫描节流仍在。 */
    private var installTestMode = false
    private var gestureFallback = true
    private var skipToast = true
    private var toastText = ""
    private var lastToastAt = 0L

    /** 附加动作节流，避免每轮轮询都做一次全树扫描。 */
    private var lastExtraAt = 0L

    // 附加动作（查看原图 / 青少年弹窗）自己的一套记账。
    // 它们点的不是广告，绝不能借用广告会话的 sessionClicks / cooldownUntil：
    // 那两个数字的口径是「一个开屏窗最多点两个广告」，借用之后同一个应用里
    // 点第三下就再也不点了，而且只有从外部重新进入该应用才会清零。
    private var lastExtraClickAt = 0L
    private var extraWindowClicks = 0
    private var lastExtraToastAt = 0L
    /** 同一个附加目标（key）两次点击的最小间隔，取代原来的 clickCounts 次数上限。 */
    private val extraSameAt = HashMap<String, Long>()

    /** 安装弹窗节流：安装器窗口自己一套，不占广告扫描的节流。 */
    private var lastInstallAt = 0L

    /** 本次遍历的绝对截止时刻，超过就停，避免畸形界面把主线程拖住。 */
    private var scanDeadline = 0L

    /** 中置信度等待二次证据：key -> (上次时间, 上次分数)。 */
    private val evidence = HashMap<String, Pair<Long, Int>>()

    /** 观察记录按目标去重：key -> 上次记录时间。 */
    private val lastRecordAt = HashMap<String, Long>()

    /** 本轮扫描命中的规则名；扫描结束时用它把心跳结论标成「命中」。 */
    private var scanHitRule: String? = null
    /** 本轮扫描里二次验证累计花掉的毫秒，只为诊断。 */
    private var scanVerifyMs = 0

    /**
     * 空转退避：连续几轮扫不到任何候选，就把内容变化事件的合并窗口拉长。
     * 逻辑全在 [ScanPacer] 里（纯函数、可单测），这里只负责喂结果。
     */
    private val pacer = ScanPacer(SCAN_MERGE_MS, SCAN_MERGE_MS, SCAN_MERGE_MAX_MS)

    /** 当前窗口有没有已经因为「内容变化」扫过一次：第一次立即扫，之后按退避走。 */
    private var contentSeenInWindow = false

    /** 最近一次内容变化事件的时刻：日志里用它算「事件 → 点击」的真实延迟。 */
    private var lastContentAt = 0L

    /**
     * 桌面过渡期补扫状态。
     *
     * 冷启动那一瞬，事件里的包名已经是目标应用，活动窗口却还停在桌面：
     * 直接丢掉这一轮，等于白丢开屏窗最早的一次机会（v1.4.0 真机实测丢掉 19 次，
     * 斗鱼 / 百度地图 / 高德 / 飞猪都中招）。补扫不换树、不放宽任何闸门，
     * 只是 180ms 后再走一次正常的 rootInActiveWindow + verifyBeforeClick。
     */
    private var launcherRetryPkg: String? = null
    private var launcherRetryAt = 0L
    private var launcherRetryCount = 0
    // 预览页专用补扫：按钮只亮两三秒，必须第一时间扫，不能等内容变化事件。
    private val extraRescan = object : Runnable {
        override fun run() {
            val p = curPkg ?: return
            scan(p, curAct, force = true)
        }
    }

    private val galleryRescan = object : Runnable {
        override fun run() {
            val p = curPkg ?: return
            scan(p, curAct, force = true)
        }
    }

    private val launcherRetry = object : Runnable {
        override fun run() {
            val p = launcherRetryPkg ?: return
            launcherRetryPkg = null
            scan(p, curAct, force = true)
        }
    }

    /** 应用名缓存：心跳每条都要显示应用名，不能每次都问 PackageManager。 */
    private val labelCache = HashMap<String, String>()

    /**
     * 本次扫描期间持有的节点引用。Ref 只存这里的下标，扫描一结束
     * （finally）就逐个 recycle —— AccessibilityNodeInfo 不是普通数据对象，
     * 不能跨扫描缓存，也不能等 GC 慢慢收。
     */
    private val scanNodes = ArrayList<AccessibilityNodeInfo>(128)

    /** 内容变化事件的短时合并：开屏窗之外的连续变化只扫一次。 */
    private var pendingScanPkg: String? = null
    // 已经排了一个补扫任务。开屏那几秒内容事件连着来，不能每次都重排，
    // 否则倒计时永远重置、补扫一次都跑不到。minSdk=26 用不了
    // Handler.hasCallbacks（API 29），自己记。
    private var pendingQueued = false
    // 用对象表达式 + this 重排自己：在 Runnable lambda 里直接引用同名 val
    // 会让编译器报「Variable must be initialized」。
    private val pendingScan: Runnable = object : Runnable {
        override fun run() {
            pendingQueued = false
            val pkg = pendingScanPkg ?: return
            if (!prefs.skipAdEnabled) {
                pendingScanPkg = null
                return
            }
            // 合并后的这一轮若撞上扫描节流，必须重排一次：跳过按钮常常是
            // 「延迟渲染」后才出现，那次内容变化事件被丢掉就再也不会扫了。
            val now = System.currentTimeMillis()
            val wait = scanGap(now) - (now - lastScanAt)
            if (wait > 0) {
                handler.removeCallbacks(this)
                handler.postDelayed(this, wait)
                return
            }
            pendingScanPkg = null
            // 这一轮是被强制扫描挤出来的补扫，本来就晚了一步，别再让 scanGap
            // 把它挡回去 —— 真机上跨进程取树偶发卡到 6.6 秒时，一次节流就够
            // 广告播完。
            scan(pkg, curAct, force = true)
        }
    }

    /**
     * 开屏窗口期的主动轮询。
     * 命中后不停表：广告可能分批渲染（先出图、后出跳过按钮），继续看着。
     */
    private val pollTask = object : Runnable {
        override fun run() {
            if (!autoPoll()) {
                isPolling = false
                return
            }
            // 跳过按钮常在开屏后 0~3 秒才延迟渲染，这段窗口内把轮询压到
            // POLL_FAST_MS，按钮一出现就能扫到。命中后或 3 秒之后回落到
            // 常规间隔，避免整个 12 秒开屏窗都高频取树。
            val now = System.currentTimeMillis()
            val fast = sessionClicks == 0 && now - windowAt <= POLL_FAST_WINDOW_MS
            handler.postDelayed(this, if (fast) POLL_FAST_MS else POLL_MS)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // rebind 可能复用同一个实例：onDestroy 置过的 destroyed 必须在这里复位，
        // 否则 scan() 首行的 `if (destroyed) return` 会让重连后的跳广告永久静默。
        destroyed = false
        // 系统设置里「已开启」不等于服务真的连上了（OEM 省电策略会假绑定）。
        // 只有走到这里，才说明本进程确实收到了系统的绑定，界面据此显示「正在工作」。
        stateToken = SkipAdState.onConnected()
        android.util.Log.i("SkipAd", "无障碍服务已连上")
        // Shizuku 有 binder 但还没授权时问一次。腾讯视频那类广告会拦无障碍
        // 注入，需要 shell 通道；用户不装 Shizuku 或拒绝授权都只是回到原路径。
        if (ShizukuInput.available().not()) ShizukuInput.requestPermission()
        // 系统重新绑定成功时补一次保活，避免之后又被省电策略回收。
        SkipGuardService.ensure(this)
        syncFlags()
        // 系统 rebind 时上一轮的线程池可能已经被 shutdown，这里先确保它活着。
        worker()
        // 桌面包名问系统要，别硬编码：MIUI 叫 com.miui.home，换 ROM 就换名字。
        refreshLauncherPkgs(resolveHomePkgs())
        SkipEngine.builtin = prefs.skipBuiltin
        lastCache = prefs.skipSubCache
        lastCustom = prefs.customRules
        loadRules(lastCache, lastCustom)
        // MIUI 会在安装框弹出瞬间把无障碍服务踢掉，2 秒后才重连。重连时窗口已经
        // 静止、不再发事件，若只被动等事件就永远补不上那一帧。这里连上后主动
        // 补扫一次：窗口是安装器就走拦截，普通应用就走广告扫描。延迟给窗口渲染。
        handler.removeCallbacks(reconnectScan)
        handler.postDelayed(reconnectScan, RECONNECT_SCAN_DELAY_MS)
        // 存活探针：真机上出现过「进程在、Bound services 在、prefs 开着，却连续几分钟
        // 一条事件都没有」的静默，强杀进程才恢复。事件驱动的心跳在那种情况下等于哑巴，
        // 必须有一个不依赖事件的定时器，才能分清是系统不再派发，还是我们自己的代码停摆。
        handler.removeCallbacks(beatTick)
        handler.postDelayed(beatTick, BEAT_TICK_MS)
    }

    /**
     * 不依赖事件的定时探针，不做任何扫描。
     *
     * 正常时闭嘴，只在「长时间收不到任何无障碍事件」时留一条警告 —— 那一刻
     * 事件驱动的一切日志都已经哑了，这是唯一还能证明进程活着的声音。
     */
    private val beatTick = object : Runnable {
        override fun run() {
            val gap = System.currentTimeMillis() - SkipAdState.lastEventAt
            if (gap > BEAT_SILENT_MS) {
                android.util.Log.w(
                    "SkipAd",
                    "静默告警: 已 ${gap}ms 未收到无障碍事件 扫描中=$scanning 累计事件=$beatEvents",
                )
            }
            handler.postDelayed(this, BEAT_TICK_MS)
        }
    }

    /** 服务重连后的补扫：专门兜住「安装框弹出时服务被踢、重连后无事件」的场景。 */
    private val reconnectScan = Runnable {
        val root = rootInActiveWindow ?: return@Runnable
        try {
            val pkg = root.packageName?.toString() ?: return@Runnable
            val now = System.currentTimeMillis()
            android.util.Log.i("SkipAd", "重连补扫: pkg=$pkg")
            if (INSTALLER_PKGS.contains(pkg)) {
                // 走独立入口，但绕过 INSTALL_SCAN_GAP_MS 节流（刚断连，节流无意义）。
                if (extraInstall && !observe) {
                    lastInstallAt = 0L
                    handleInstallWindow(pkg, now)
                }
            } else if (prefs.skipAdEnabled && !isSelfPackage(pkg, packageName) && !isSkipPkg(pkg)) {
                windowAt = now
                windowFresh = true
                scan(pkg, "", force = true)
            }
        } finally {
            recycleNode(root)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        if (destroyed) return
        SkipAdState.lastEventAt = System.currentTimeMillis()
        // ROM 反复解绑/重绑时不一定重新走 onServiceConnected，但事件还在来。
        // 事件到达本身就证明服务在跑：自愈认领令牌，替代旧的「60 秒内有事件就算连着」。
        // 更新 stateToken，保证 onDestroy 能凭它清掉这一份令牌，不会残留。
        if (!SkipAdState.connected) stateToken = SkipAdState.onConnected()
        // 事件过滤：只认下面四类。通知、公告、触摸探索等一律不触发任何树遍历。
        val type = e.eventType
        if (type != AccessibilityEvent.TYPE_VIEW_CLICKED &&
            type != AccessibilityEvent.TYPE_VIEW_LONG_CLICKED &&
            type != AccessibilityEvent.TYPE_VIEW_SCROLLED &&
            type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return
        if (eventCount < 20 && BuildConfig.DEBUG) {
            eventCount++
            android.util.Log.i("SkipAd", "事件 type=$type pkg=${e.packageName}")
        }
        val now = System.currentTimeMillis()
        beatEvents++
        // 安装拦截是「附加动作」里的独立开关（blockInstall），不是广告跳过的子功能。
        // 必须在 skipAdEnabled 闸门之前分流：否则只开安装拦截、没开广告跳过时，
        // 下面那个 return 会把所有安装器事件挡掉，拦截 100% 失效。
        //
        // 所有安装器事件都在这里收口，绝不落进 handleWindow / handleWindow 的
        // 摇一摇回退与 curPkg 会话逻辑 —— 安装器本来就在 SKIP_PKGS，进广告链
        // 既没有意义，还可能对确认框误触返回键。
        if ((type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)) {
            val pkg = e.packageName?.toString()
            if (pkg != null && INSTALLER_PKGS.contains(pkg)) {
                syncFlags() // 配置热更新：blockInstall / installTestMode / observe
                if (extraInstall && !observe) {
                    // handleInstallWindow 内部还有 600ms 扫描节流与开关闸门。
                    handleInstallWindow(pkg, now)
                }
                return
            }
        }
        if (!prefs.skipAdEnabled) {
            stopPolling()
            return
        }
        syncEngine()

        when (type) {
            // 触摸类事件只更新「用户正在操作」时间戳，不扫描节点树。
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            -> {
                lastInteractAt = now
                // 用户自己在动，画面随时可能翻页，退避立刻归零。
                pacer.reset()
            }

            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = e.packageName?.toString() ?: return
                if (pkg == "com.android.systemui") return
                handler.removeCallbacks(pendingScan)
                pendingScanPkg = null
                handleWindow(pkg, e.className?.toString() ?: "", now)
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val pkg = e.packageName?.toString() ?: return
                // 系统 UI 会持续发内容变化（状态栏时钟、通知），如果放它进来，
                // curPkg 会在 App 和 systemui 之间来回翻，每次切换都把点击计数
                // 清零，防连点的保护就废了。桌面同理。
                if (isSelfPackage(pkg, packageName) || pkg == "com.android.systemui") return
                if (isSkipPkg(pkg)) return
                // 兜底：无障碍服务如果是在 App 已经在前台之后才连上的
                // （重装、系统回收、手动开启都是这种情况），就再也收不到
                // TYPE_WINDOW_STATE_CHANGED，整个功能等于没开。
                // 内容变化事件带包名，用它补上「当前是哪个 App」这一步。
                if (pkg != curPkg) {
                    handler.removeCallbacks(pendingScan)
                    pendingScanPkg = null
                    // 这条兜底路径拿不到 Activity，绝不能把上一个 App 的
                    // className 带过来；传空串让 scopedHit 按「宁可漏点」处理。
                    handleWindow(pkg, "", now)
                    return
                }
                // 开屏窗之外才做时间合并：倒计时文本每秒变、列表滚动连发事件，
                // 120ms 内的连续变化只做一次全树遍历。开屏初期直接立即扫，
                // 不再白等一整个合并窗口。
                pendingScanPkg = pkg
                lastContentAt = now
                // 同一条内容变化事件会被连发好几十次：先把上一次还没跑的补扫撤掉，
                // 否则队列里攒一堆扫描，跑起来就是一串「扫完立刻再扫」。
                handler.removeCallbacks(pendingScan)
                // 开屏窗的第一次内容变化立即扫（抢首帧，真机实测这一步能压到十几毫秒），
                // 之后的连续变化按空转退避走，开屏窗内封在 SPLASH_MERGE_MAX_MS。
                val mergeMs = when {
                    // 开屏窗之外也要压住延迟：退避还照算，但最多等 POPUP_MERGE_MAX_MS。
                    !inFastWindow(now) -> pacer.mergeDelayMs.coerceAtMost(POPUP_MERGE_MAX_MS)
                    !contentSeenInWindow -> SCAN_MERGE_FAST_MS
                    else -> pacer.mergeDelayMs.coerceAtMost(SPLASH_MERGE_MAX_MS)
                }
                contentSeenInWindow = true
                handler.postDelayed(pendingScan, mergeMs)
            }

            // 其它事件在函数开头已被 return 掉；这里显式收尾，避免 lint 的 SwitchIntDef 告警。
            else -> {}
        }
    }

    /**
     * 桌面过渡期补扫：活动窗口还是桌面、事件包名已经是目标应用时补一次短延迟重扫。
     * 只补 [LAUNCHER_RETRY_MAX] 次、两次之间至少 [LAUNCHER_RETRY_GAP_MS]，
     * 免得用户就停在桌面上时无休止地空转。
     */
    private fun scheduleLauncherRetry(pkg: String, winPkg: String, now: Long) {
        // winPkg 是窗口根节点的包名。它除了桌面 / 系统窗口，还可能是本应用的另一个包
        // ——dev 包和正式包互认对方为自己。真机复现：事件包名已经是腾讯视频，
        // root 还指着上一个窗口（本应用），整轮判 SELF 后因为这里只放行 isSkipPkg
        // 而永不重试，开屏从头到尾没人扫。自己包同样是过渡窗口，得让它重扫。
        if (!isSkipPkg(winPkg) && !isSelfPackage(winPkg, packageName)) return
        if (isSelfPackage(pkg, packageName) || isSkipPkg(pkg)) return
        if (launcherRetryCount >= LAUNCHER_RETRY_MAX) return
        if (now - launcherRetryAt < LAUNCHER_RETRY_GAP_MS) return
        launcherRetryAt = now
        launcherRetryCount++
        launcherRetryPkg = pkg
        handler.removeCallbacks(launcherRetry)
        handler.postDelayed(launcherRetry, LAUNCHER_RETRY_DELAY_MS)
    }

    /** 处理一次「前台换成了 pkg/act」，窗口事件与内容变化事件共用。 */
    private fun handleWindow(pkg: String, act: String, now: Long) {
        // 换窗口 = 新页面开局，空转退避清零，开屏窗必须立刻扫。
        pacer.reset()
        // 新窗口的头一次内容变化仍然立即扫，别让上一个窗口的计数把首帧拖慢。
        contentSeenInWindow = false
        // 几何猜测按开屏窗口计数；换了窗口就重新有资格猜。
        geoTries = 0
        // 新窗口已经在手上了，过渡期那次补扫就没意义了，先撤掉。
        handler.removeCallbacks(launcherRetry)
        launcherRetryPkg = null
        launcherRetryCount = 0
        // 图片预览页上的「查看原图」只存在两三秒（真机实测），那一瞬间才有可点的文字节点。
        // 常规扫描由内容变化事件驱动，往往等按钮消失才跑到，所以切到预览页时补两拍强制扫描。
        if (act.contains("AlbumPreviewUI")) {
            handler.removeCallbacks(extraRescan)
            handler.postDelayed(extraRescan, EXTRA_RESCAN_MS)
            handler.postDelayed(extraRescan, EXTRA_RESCAN_MS * 4)
        }
        if (isWeChatGallery(act)) {
            handler.removeCallbacks(galleryRescan)
            handler.postDelayed(galleryRescan, GALLERY_RESCAN_MS)
            handler.postDelayed(galleryRescan, GALLERY_RESCAN_MS * 5)
        }
        val from = curPkg
        val fromOther = from == null || from != pkg
        if (from != null && from != pkg) {
            if (prefs.shakeBlock &&
                !observe &&
                ShakeGuard.shouldBack(from, pkg, now, lastInteractAt, fgAt)
            ) {
                if (performGlobalAction(GLOBAL_ACTION_BACK)) {
                    ShakeGuard.markBlocked(pkg, now)
                    lastBackAt = now
                    prefs.bumpShake()
                    android.util.Log.i("SkipAd", "摇一摇回退: $from -> $pkg")
                    return
                }
            }
            fgAt = now
        } else if (from == null) {
            fgAt = now
        }
        curPkg = pkg
        curAct = act
        if (isSelfPackage(pkg, packageName) || isSkipPkg(pkg)) {
            stopPolling()
            return
        }
        // 最近使用：只在真正切到别的 App 时记一次，桌面 / 权限框不算。
        if (!LAUNCHER_PKGS.contains(pkg)) prefs.recordRecentApp(pkg)
        // 开屏窗口只在「从别的应用 / 桌面进来」时开启。
        //
        // 之前这里每次 Activity 变化都重置 windowAt，等于在 App 里每切
        // 一页就重新给 12 秒可点击期 —— 用户刷列表、开弹窗、切页面时
        // 服务一直在后面点，这就是「跳过广告后一直误触」的根因。
        // App 内部切页面不可能是开屏，时间窗必须继续累加。
        //
        // 系统权限框 / 系统 UI 只是临时盖住，用户点完「允许」回来还在同一个
        // 页面上，同样不能当成新的开屏会话。
        val fromOverlay = from != null && from != pkg &&
            SKIP_PKGS.contains(from) && !LAUNCHER_PKGS.contains(from)
        val fresh = fromOther && !fromOverlay
        android.util.Log.i(
            "SkipAd",
            "窗口 $from -> $pkg 新会话=$fresh 开屏窗=" +
                (if (windowAt == 0L) "无" else "${now - windowAt}ms"),
        )
        // App 内部切页面不算新会话：冷却与去重都不能在这里被清掉，
        // 否则刷列表时每切一页都能重新获得一次点击机会。
        windowFresh = fresh
        // 换个窗口（含同一应用内切到图片预览页）就把附加动作的配额还回去：
        // 「查看原图」是逐张图各点一次的正常用法，不该被上一张图的计数挡住。
        extraWindowClicks = 0
        if (fresh) {
            // 只有真正新进一个应用才允许重新开始点。
            // App 内部切页面（闪屏 -> 主页）也算 Activity 变化，如果在这里
            // 清零，用户刚跳过广告、进主页还能再被点一次。
            windowAt = now
            sessionClicks = 0
            clickCounts.clear()
            lastClickKey = ""
            lastClickBase = ""
            popupClicks = 0
            cooldownUntil = 0L
            evidence.clear()
            // key 是 id|text|desc 组合，跨 App 只增不减；服务是长期进程，
            // 换窗口时清掉，避免观察记录去重表无界增长。
            lastRecordAt.clear()
            startPolling()
        } else if (!isPolling && windowAt != 0L && now - windowAt <= SPLASH_POLL_MS) {
            // 不是「新进一个应用」，但开屏窗还开着 —— 典型是刚从本应用或系统框
            // 回来，也可能是窗口事件晚到。这时要是不接上轮询，就只剩被动等事件：
            // 腾讯视频开屏前 3.4 秒一个内容变化事件都不发，等它发的时候按钮都快
            // 消失了，点下去只能判「无效」。这里不重置 windowAt，配额和冷却都不动，
            // 只把轮询接上，不会多出一次点击机会。
            startPolling()
        }
        scan(pkg, act, force = true)
    }

    // ---------------- 主动轮询 ----------------

    private fun startPolling() {
        if (!prefs.skipAdEnabled) return
        handler.removeCallbacks(pollTask)
        isPolling = true
        // 过渡帧那次扫描已由 handleWindow 的 force 覆盖，这里只等动画过去
        handler.postDelayed(pollTask, FIRST_POLL_DELAY_MS)
    }

    private fun stopPolling() {
        isPolling = false
        handler.removeCallbacks(pollTask)
        handler.removeCallbacks(pendingScan)
        pendingScanPkg = null
    }

    /**
     * 开屏最初的「按钮延迟渲染期」。命中过一次就退出：首点之后只剩
     * CLICK_GAP_MS=800 的失败重试，常规 700ms 轮询足够，不必继续高频取树。
     */
    private fun inFastWindow(now: Long): Boolean =
        sessionClicks == 0 && now - windowAt <= POLL_FAST_WINDOW_MS

    /** 非强制扫描的最小间隔；只在开屏初期放宽，其余时间保持 200ms 省电。 */
    private fun scanGap(now: Long): Long =
        if (inFastWindow(now)) SCAN_GAP_FAST_MS else SCAN_GAP_MS

    /** @return true 表示还要继续轮询。 */
    private fun autoPoll(): Boolean {
        val pkg = curPkg ?: return false
        if (!prefs.skipAdEnabled) return false
        if (isSkipPkg(pkg) || isSelfPackage(pkg, packageName)) return false
        if (sessionClicks >= MAX_SESSION_CLICKS) return false
        val now = System.currentTimeMillis()
        if (now - windowAt > SPLASH_POLL_MS) return false
        if (scanning) return true
        scan(pkg, curAct, force = false)
        return true
    }

    // ---------------- 扫描 ----------------

    /**
     * 安装器窗口的独立入口：只做安装弹窗拦截，不进广告判定链。
     *
     * 安装器本来就在 SKIP_PKGS 里（扫广告没意义），只有用户打开安装拦截才放行。
     * 刻意不复用 `windowAt` / `sessionClicks` —— 那是「开屏广告会话」的概念，
     * 而安装弹窗可能在任何时刻弹出，跟当前 App 的会话毫无关系。
     */
    private fun handleInstallWindow(pkg: String, now: Long) {
        if (!extraInstall || observe) return
        if (now - lastInstallAt < INSTALL_SCAN_GAP_MS) return
        // 上一轮扫描（可能是广告扫描）还没结束时，scan() 开头的 scanning 守卫
        // 会把这一帧直接丢掉。这里**不能**先记 lastInstallAt —— 否则节流反而
        // 堵住 600ms 内的重试，安装弹窗就漏了这一帧。留空让下一个安装事件重试。
        if (scanning) return
        // 刻意**不**检查 lastInteractAt：安装弹窗本来就是用户刚点完广告才弹出来的，
        // 用「用户 900ms 内操作过就退让」会把拦截 100% 挡掉。防连点靠 clickCounts 去重。
        lastInstallAt = now
        scan(pkg, "", force = true)
    }

    /**
     * 释放无障碍节点句柄。recycle() 自 API 33 起标记废弃（系统改为自动管理），
     * 但本项目 minSdk=26：老设备上不主动回收会泄漏跨进程句柄，故保留调用并就地抑制告警。
     */
    @Suppress("DEPRECATION")
    private fun recycleNode(node: AccessibilityNodeInfo?) {
        runCatching { node?.recycle() }
    }

    /**
     * 扫描分三个场景，越往后越保守：
     *  A 开屏 0~9 秒：明确信号 + 订阅 / 自定义 / 弹窗规则
     *  B 开屏 9~12 秒：只认明确信号（倒计时结束、广告延迟渲染后才出现的按钮）
     *  C 12 秒之后：只处理带明确广告信号的推广弹窗，且要策略允许、用户空闲
     *
     * 无论哪一轮命中，最后都要过 [click] 里的广告类型 + 应用策略闸门。
     */
    /**
     * 扫描入口（主线程）。这里只做闸门与节流，重活丢给 [scanWorker]。
     *
     * 为什么拆线程：真机实测一次 `rootInActiveWindow` + `collect` 要 2~645ms，全是跨进程
     * 读属性。它原来跑在无障碍主线程上，把主线程堵住之后消息队列能堆到 3 秒
     * （`PerfMonitor late=3016ms`）、本进程 `Skipped 114 frames`，点击因此被推迟——
     * 「跳过广告慢」的真正原因在取树，不在规则匹配（匹配段实测 2~4ms）。
     * 拆开之后：主线程仍独占全部点击与状态，取的只是换个线程读。
     */
    private fun scan(pkg: String, activity: String?, force: Boolean) {
        if (isSelfPackage(pkg, packageName)) return
        // 安装器在 SKIP_PKGS 里（扫广告没意义），只有开了安装拦截才放行。
        if (isSkipPkg(pkg) && !(extraInstall && INSTALLER_PKGS.contains(pkg))) return
        if (destroyed) return
        val now = System.currentTimeMillis()
        // 槽位自愈：worker 万一卡死（跨进程读没有超时），这里把槽位抢回来，
        // 否则之后每一次 scan() 都会被下面这道闸挡掉，跳过功能等于下线。
        if (scanning && now - scanningSince > STALE_SCAN_MS) {
            android.util.Log.w("SkipAd", "扫描槽位超时 ${now - scanningSince}ms，强制回收")
            scanning = false
            // 旧 worker 可能还挂在 readTree 里：先关掉再换，否则每自愈一次就漏一个线程。
            runCatching { scanWorker?.shutdownNow() }
            scanWorker = newScanWorker()
        }
        if (scanning) {
            // content-changed 触发的重复扫描不记心跳，否则列表会被「被节流合并」刷满。
            // 但强制扫描不能直接扔掉：新窗口的开屏按钮只在这一刻存在。上一轮要是
            // 卡在跨进程取树里（真机见过 3084ms 的槽位超时），这一轮丢了就只剩被动
            // 等事件 —— 真机上表现为「开屏窗已经是 3437ms 才扫到第一次」，点下去
            // 页面早变了，复核只能判「点击无效」再把自己拉黑。记下来，扫完立刻补。
            if (force) {
                // 只在还没有待扫任务时排一次。开屏那几秒内容事件是连着来的，
                // 每次都 removeCallbacks + 重排 80ms 的话，倒计时永远重置，
                // 补扫一次都跑不到 —— 真机上就是「开屏窗 3.3 秒才第一次扫」。
                pendingScanPkg = pkg
                if (!pendingQueued) {
                    pendingQueued = true
                    handler.postDelayed(pendingScan, PENDING_SCAN_DELAY_MS)
                }
                beat(now, pkg, 0, 0, BeatStage.SKIPPED, BeatResult.THROTTLED, "扫描占位，已排队补扫")
            }
            return
        }
        // 事件合并的重复扫描节流即可；换窗口的强制扫描是新一轮开屏唯一的
        // 一次立即扫描，绝不能被上一个窗口留下的 lastScanAt 挡掉。
        if (!force && now - lastScanAt < scanGap(now)) return
        scanning = true
        scanningSince = now
        // 槽位在派活的那一刻就占住：worker 在跑的时候来的事件应该被上面那道闸挡掉，
        // 而不是排队堆起来——堆起来的每一轮都是几百毫秒的跨进程读。
        lastScanAt = now
        scanHitRule = null
        scanVerifyMs = 0
        val startedAt = android.os.SystemClock.elapsedRealtime()
        scanDeadline = startedAt + SCAN_TIMEOUT_MS
        try {
            worker().execute { readTree(pkg, activity, force, now, startedAt) }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // 服务正在销毁（worker 已 shutdownNow）：把槽位放掉，别让扫描状态永久卡在 true。
            scanning = false
            android.util.Log.d("SkipAd", "扫描线程已关闭，跳过本次")
        }
    }

    /** 一次扫描要用的节点树快照，跨线程传递用；纯数据，不持有节点。 */
    private class TreeRead(
        val pkg: String,
        val activity: String?,
        val force: Boolean,
        val now: Long,
        val startedAt: Long,
        val treeMs: Int,
        val rootMs: Int,
        /** 这一轮的节点是不是「按 id 直取」拿到的。 */
        val fast: Boolean,
        /** 按 id 查询本身花掉的时间。 */
        val idMs: Int,
        /** 这一轮命中的 viewId；没走快路径时为空串。 */
        val fastId: String,
        val realPkg: String,
        val screen: Rect,
        val refs: List<Ref>,
        /**
         * 活动窗口之外的其它窗口节点（附加动作专用），**按窗口分组**。
         *
         * 单独一侉，不并进 [refs]：广告链路看不见它们，否则多出来的陌生控件会被当成广告按钮去点。
         * 分组是安全要求：青少年弹窗的「提示语」和「我知道了」必须在同一个窗口里，
         * 否则虎牙首页那句「青少年模式」入口文案 + 别处一颗「关闭」就会凑成一次误点。
         */
        val extraGroups: List<List<Ref>>,
        /** 无文字可点的小控件候选（几何猜测用）。 */
        val geo: List<Ref>,
        /** 深挖一轮后看到的广告痕迹：常规遍历深度不够时，只有这趟能给出证据。 */
        val deepAd: Boolean,
        /** 窗口是否铺满屏幕（几何猜测的前提）。 */
        val full: Boolean,
        /** 这个窗口的猜测档位：名单内 BOLD（放开猜），名单外 OFF（一个候选都不收）。 */
        val guess: GuessTargets.Mode,
        val abortResult: BeatResult?,
        val abortNote: String,
    )

    /**
     * 取树（worker 线程）：只读窗口内容，不碰任何点击状态。
     *
     * 系统窗口 / 本应用 / 策略关闭的窗口连 [collect] 都不做，结论照样交回主线程记心跳——
     * 「银行类连窗口内容都不看」这条性质没有丢。
     */
    private fun readTree(pkg: String, activity: String?, force: Boolean, now: Long, startedAt: Long) {
        // 附加动作页面（发图选择页 / 图片预览页）的按钮压在最底部，120ms 常常走不到，
        // 认出 extrasOn 之后会把这里放宽到 EXTRA_SCAN_TIMEOUT_MS。
        var deadline = startedAt + SCAN_TIMEOUT_MS
        scanNodes.clear()
        var treeMs = 0
        var rootMs = 0
        var fast = false
        var fastId = ""
        var idMs = 0
        var realPkg = pkg
        var screen = Rect(0, 0, 0, 0)
        val refs = ArrayList<Ref>(64)
        // 附加动作专用：活动窗口之外的其它窗口节点，按窗口分组。
        val extraGroups = ArrayList<List<Ref>>(4)
        val geoCands = ArrayList<Ref>(MAX_GEO_CANDS)
        var deepAd = false
        var full = false
        var abortResult: BeatResult? = null
        var abortNote = ""
        // 猜测档位要活到 TreeRead 构造时，所以声明在 try 外层，赋值在里面。
        var guessMode = GuessTargets.Mode.OFF
        try {
            val root = rootInActiveWindow
            if (root == null) {
                abortResult = BeatResult.NO_TREE
                abortNote = "拿不到窗口内容"
            } else {
                // root 也是本次扫描的短期引用，主线程收尾时和其他节点一起释放。
                scanNodes.add(root)
                // 事件里的包名可能是上一个窗口的（切回本应用时尤其明显），以窗口根节点的包名为准
                realPkg = root.packageName?.toString() ?: pkg
                // 附加动作（原图 / 青少年弹窗）不归广告策略管：它们点的不是广告，
                // 有自己的开关、二次验证与冷却。两点配套：
                // ① 开关开着时把遍历深度放宽 —— 图片预览页的按钮常压在 12 层以外；
                // ② 开关开着时不因为「该应用不自动点击」就放弃取树，否则连候选都没有。
                val extrasOn = extraTeen || extraWechat || extraSendOriginal
                val collectDepth = if (extrasOn) EXTRA_COLLECT_DEPTH else MAX_DEPTH
                if (extrasOn) deadline = startedAt + EXTRA_SCAN_TIMEOUT_MS
                val dm = resources.displayMetrics
                screen = Rect(0, 0, dm.widthPixels, dm.heightPixels)
                // 取树的第一跳（拿窗口根节点）单独计时：那是系统 API，不归我们控制，
                // 能优化的只有后面的遍历，所以两者必须分开记。
                rootMs = (android.os.SystemClock.elapsedRealtime() - startedAt).toInt()
                // 猜测档位按「窗口根节点的真实包名」判定：名单内放开猜，名单外一个候选都不收。
                // 总开关关掉时对谁都不猜；本窗口已经猜满了，这一轮连候选都不收（省掉几何采集成本）。
                guessMode = if (geoTap) {
                    GuessTargets.modeFor(realPkg, guessApps)
                } else {
                    GuessTargets.Mode.OFF
                }
                val guessLeft = geoTries < GuessTargets.maxTries(guessMode)
                val plan = if (guessMode == GuessTargets.Mode.OFF || !guessLeft) {
                    null
                } else {
                    GeoPlan(guessMode)
                }
                when {
                    isSelfPackage(realPkg, packageName) || shouldAbortAsSelf(
                        isSkipPkg(realPkg), INSTALLER_PKGS.contains(realPkg), extraInstall, observe
                    ) -> {
                        abortResult = BeatResult.SELF
                        abortNote = "窗口属于系统或本应用"
                    }
                    INSTALLER_PKGS.contains(realPkg) -> {
                        // 安装器窗口只跑安装弹窗拦截（还要接着匹配，所以取树）
                        if (extraInstall && !observe) {
                            collect(root, refs, geoCands, plan, 0, screen, deadline, 0, collectDepth)
                        }
                        else {
                            abortResult = BeatResult.SELF
                            abortNote = "安装器界面"
                        }
                    }
                    // 银行 / 支付类：连窗口内容都不看，也不要留任何误点的可能。
                    // 观察模式例外：只识别、只记录，依然不会执行任何点击。
                    !observe && !extrasOn &&
                        SkipPolicyStore.forPkg(this, realPkg).mode == PolicyMode.DISABLED -> {
                        abortResult = BeatResult.POLICY
                        abortNote = "应用策略为不自动点击"
                    }
                    else -> {
                        // 记忆直点：不等取树，先按上次点中的位置点一下。
                        // 真机上取树 + 识别要 220~260ms，这段时间广告在照常播放；
                        // 同一条广告模板位置稳定时先点下去能把这 200 毫秒省掉。
                        // 点空了也不要紧：后面照常 collect + decide 走完整判定，
                        // 重复点击由 cooldown 挡住，点错位置由 600/800ms 效果复核兜底。
                        // 这里还没取到 root，屏幕尺寸只能问 displayMetrics。
                        if (prefs.memoryAccel && fastPath && scanNodes.isEmpty() &&
                            now - lastMemoryTapAt > 3000
                        ) {
                            val hint = HitMemory.textHintFor(realPkg)
                            if (hint != null) {
                                val dm = resources.displayMetrics
                                val tx = (hint.cxPct * dm.widthPixels).toInt()
                                val ty = (hint.cyPct * dm.heightPixels).toInt()
                                if (tx > 0 && ty > 0) {
                                    lastMemoryTapAt = now
                                    if (ShizukuInput.tap(tx.toFloat(), ty.toFloat())) {
                                        android.util.Log.i(
                                            "SkipAd",
                                            "记忆直点: $realPkg 「${hint.text}」($tx,$ty)",
                                        )
                                    }
                                }
                            }
                        }
                        // 快路径：上一轮在这一页点中过某个控件，就直接按它的 viewId 问系统要节点，
                        // 省掉「把整棵树每个节点的属性都读一遍」那一段（真机实测 ~110ms）。
                        // 拿到的仍是真节点，照样要过 click() 里的全部闸门与二次验证——
                        // 这条路径省的是「找」，不是「验」。
                        val hinted = if (fastPath) HitMemory.entryFor(realPkg) else null
                        // 记住的控件如果刚被判定过「点了没反应」，这一轮别再用它：
                        // 老实扫全树，让补位逻辑去同容器里找那个真能用的。
                        val remembered = hinted?.takeUnless {
                            DeadTargets.isDead(realPkg, it.viewId, System.currentTimeMillis())
                        }
                        if (remembered != null) {
                            val idStart = android.os.SystemClock.elapsedRealtime()
                            val found = runCatching {
                                root.findAccessibilityNodeInfosByViewId(remembered.viewId)
                            }.getOrNull()
                            idMs = (android.os.SystemClock.elapsedRealtime() - idStart).toInt()
                            // 同一个 viewId 在不同页面可能是完全不同的控件（B站的
                            // :id/action1 既是开屏跳过、又是视频页点赞）。文字对不上
                            // 就不是同一个控件，宁可当没命中，也不把 62 分记忆证据
                            // 发给一个点赞按钮。
                            val hit = found?.firstOrNull {
                                it.isVisibleToUser && it.text?.toString()?.trim() == remembered.text
                            }
                            // 同一个 id 可能命中多个节点（隐藏的兄弟控件）。
                            // 除了要给 click() 用的那一个，其余立刻还回去，否则句柄会攒着。
                            found?.forEach { if (it !== hit) recycleNode(it) }
                            val ref = if (hit == null) {
                                null
                            } else {
                                scanNodes.add(hit)
                                refOf(hit, scanNodes.size - 1, screen)
                            }
                            if (ref != null) {
                                refs.add(ref)
                                fast = true
                                fastId = remembered.viewId
                            } else {
                                // 这一轮没拿到，不等于 id 失效：开屏按钮常常是「还没渲染出来」
                                // 或者「刚被我们点掉」。真机实测：点中之后再查这个 id
                                // 就一个节点都查不到了，如果在这里忘掉，下次冷启动永远用不上记忆。
                                // 所以记忆只当提示用：查不到就老实走完整扫描，条目不删，
                                // 等下一次点中别的控件时自然覆盖。
                                collect(root, refs, geoCands, plan, 0, screen, deadline, 0, collectDepth)
                            }
                        } else {
                            // 没有 viewId 记忆时的第二条快路径：按上次点中的文字问系统要节点。
                            // 腾讯视频的跳过按钮 id 为空，第一版记忆对它完全失效，每次都只能
                            // 遍历整棵树（真机 220~260ms）+ 重走一遍识别。文字是这类广告里
                            // 唯一稳定的特征，命中后位置还要对得上，否则当没命中。
                            val textHint = if (fastPath) HitMemory.textHintFor(realPkg) else null
                            val textHit = textHint?.let { findTextHit(root, it, screen) }
                            if (textHit != null) {
                                scanNodes.add(textHit)
                                val ref = refOf(textHit, scanNodes.size - 1, screen)
                                if (ref != null) {
                                    refs.add(ref)
                                    fast = true
                                    fastId = ""
                                } else {
                                    collect(root, refs, geoCands, plan, 0, screen, deadline, 0, collectDepth)
                                }
                            } else {
                                collect(root, refs, geoCands, plan, 0, screen, deadline, 0, collectDepth)
                            }
                        }
                    }
                }
                // 整屏校验：悬浮通知 / 气泡 / 小窗也会带来窗口事件，也会被当成「开屏窗」12 秒。
                // 不校验面积，它们里面的悬浮按钮就会被当成跳过按钮 —— 真机上已经误判过两次。
                // 一并跳过深挖：不是整屏广告，没必要为它多读一趟节点。
                val fullRatio = if (plan != null && plan.bold) {
                    HitGeometry.BOLD_FULL_RATIO
                } else {
                    HitGeometry.FULL_SCREEN_RATIO
                }
                runCatching {
                    val rootBox = Rect()
                    root.getBoundsInScreen(rootBox)
                    full = HitGeometry.coversScreen(
                        rootBox.width(), rootBox.height(), screen.width(), screen.height(), fullRatio,
                    )
                }
                if (!full) geoCands.clear()
                // 广告文案常常藏在 WebView 虚拟节点的 19~20 层，常规遍历到 MAX_DEPTH 就停了，
                // 于是「这屏像不像广告」永远看不到证据。只有真有几何候选、还没猜过的时候，
                // 才补一趟只看文案的深挖 —— 平常路径一点成本都不加。
                // 放开猜的应用不需要「这屏像不像广告」这一层证据（猜的判据换成了整屏 + 角落），
                // 所以那种应用连深挖都不跑，省一趟读节点。
                if (GuessTargets.needsAdEvidence(guessMode) &&
                    GeoGuess.needsDeepHint(geoTap, !guessLeft, geoCands.size, looksLikeAd(refs))
                ) {
                    deepAd = deepAdHint(root, deadline)
                }
                // 活动窗口之外的窗口：虎牙的青少年模式弹窗是独立窗口，
                // 不补扫就永远读不到里面的「我知道了」。
                if (extrasOn && abortResult == null) collectOtherWindows(screen, deadline, extraGroups)
                treeMs = (android.os.SystemClock.elapsedRealtime() - startedAt).toInt()
            }
        } catch (t: Throwable) {
            // 跨进程读节点随时会抛（窗口被销毁、句柄失效）。worker 线程不能因此死掉，
            // 否则之后所有扫描都会静默失效——这类坑 Json5 那次已经踩过一次。
            abortResult = BeatResult.NO_TREE
            abortNote = "读节点树失败: ${t.javaClass.simpleName}"
            treeMs = (android.os.SystemClock.elapsedRealtime() - startedAt).toInt()
        }
        val read = TreeRead(
            pkg = pkg,
            activity = activity,
            force = force,
            now = now,
            startedAt = startedAt,
            treeMs = treeMs,
            rootMs = rootMs,
            fast = fast,
            idMs = idMs,
            fastId = fastId,
            realPkg = realPkg,
            screen = screen,
            refs = refs,
            extraGroups = extraGroups,
            geo = geoCands,
            deepAd = deepAd,
            full = full,
            guess = guessMode,
            abortResult = abortResult,
            abortNote = abortNote,
        )
        val posted = handler.post { finishScan(read) }
        if (!posted) {
            // 主线程都排不上（服务正在销毁）：把句柄放掉，别泄漏。
            for (n in scanNodes) recycleNode(n)
            scanNodes.clear()
            scanning = false
        }
    }

    /** 扫描的第二段（主线程）：树已经取好，这里做策略、匹配、点击，并统一收尾。 */
    private fun finishScan(t: TreeRead) {
        // onDestroy 之后主线程队列里可能还排着这条回调（匿名 lambda 不在 removeCallbacks
        // 名单里）。服务已不在、节点句柄随时失效，直接回收节点退出，别再点任何东西。
        if (destroyed) {
            scanNodes.forEach { n -> runCatching { recycleNode(n) } }
            scanNodes.clear()
            scanning = false
            return
        }
        // 用「此刻」而不是派发时刻：取树在 worker 上跑，回来时 windowAt 可能已经被新的
        // 窗口事件重置过，拿派发时刻算年龄会得到负数（真机日志出现过 开屏窗=-1ms）。
        // 必须与 windowAt 同源（System.currentTimeMillis），不能用 elapsedRealtime。
        val now = System.currentTimeMillis()
        val realPkg = t.realPkg
        val refs = t.refs
        val screen = t.screen
        val force = t.force
        val startedAt = t.startedAt
        val treeMs = t.treeMs
        val rootMs = t.rootMs
        val fast = t.fast
        val idMs = t.idMs
        var beatPkg = realPkg
        // 心跳结论先按「扫完未命中」兜底，各分支只负责改写它。
        var beatStage = BeatStage.NORMAL
        var beatResult = BeatResult.DONE
        var beatNote = ""
        var nodeCount = 0
        var candidateCount = 0
        val windowAge = now - windowAt
        val inPoll = windowAge <= SPLASH_POLL_MS
        if (t.abortResult != BeatResult.NO_TREE) {
            beatStage = if (inPoll) BeatStage.SPLASH else BeatStage.POPUP
        }
        try {
            if (t.abortResult != null) {
                beatResult = t.abortResult
                beatNote = t.abortNote
                when (t.abortResult) {
                    BeatResult.SELF -> {
                        android.util.Log.i("SkipAd", "扫描跳过: 活动窗口=$realPkg 事件包名=${t.pkg} force=$force")
                        scheduleLauncherRetry(t.pkg, realPkg, now)
                    }
                    BeatResult.NO_TREE -> if (force) android.util.Log.d("SkipAd", "扫描 ${t.pkg} 跳过: 拿不到窗口内容")
                    BeatResult.POLICY -> if (force) android.util.Log.d("SkipAd", "扫描 $realPkg 跳过: 该应用策略为不自动点击")
                    else -> {}
                }
                return
            }
            // 场景字段必须在任何点击之前就位。scanInstall / scanExtra 会直接调 click()，
            // 而 click() 的二次验证走 canReanchor，读的就是 scanScreenW/H；
            // 早先这几行排在扫描分支之后，导致附加动作/安装拦截命中时用的是上一轮残留值，
            // screenW=0 时 canReanchor 直接 false，本该放行的重定位被误拒。
            scanInSplash = inPoll
            scanScreenW = screen.width()
            scanScreenH = screen.height()
            // 安装器窗口：只跑安装弹窗拦截，不参与广告策略判定。
            if (INSTALLER_PKGS.contains(realPkg)) {
                android.util.Log.i("SkipAd", "安装器扫描 $realPkg 节点=${refs.size}")
                scanInstall(refs, screen, now, realPkg)
                beatResult = BeatResult.SELF
                beatNote = "安装器界面"
                return
            }
            // 真的扫到了一个应用窗口：过渡期的补扫预算清零。
            launcherRetryCount = 0
            if (realPkg != policyPkg || now - policyAt > 5000) {
                currentPolicy = SkipPolicyStore.forPkg(this, realPkg)
                policyPkg = realPkg
                policyAt = now
            }
            val policy = currentPolicy
            // 附加动作放在所有广告闸门之前：它们点的不是广告，不该被「不自动点击」
            // 「未开启弹窗轮」「只跳过开屏」这些策略连坐。真机上的表现就是
            // 「开关开了、节点也读到了，却永远不点」，因为这之前已经 return 了。
            nodeCount = refs.size
            // 先看活动窗口自己的树；没命中再逐窗口看别的窗口。广告链路始终只看 refs。
            if (scanExtra(refs, screen, now, realPkg) ||
                scanExtraOther(t.extraGroups, screen, now, realPkg)
            ) {
                beatResult = BeatResult.HIT
                beatNote = "附加动作"
                return
            }
            // 发图选择页不是广告页：订阅里有的选择器会把「原图」「发送」这类界面控件
            // 当成广告按钮去点（真机实测点中过「原图」标签）。这页只让附加动作说话，
            // 广告链路在这里收手。
            // 发图选择页不能只靠 Activity 名判断：重连补扫 / 内容变化事件里
            // curAct 常常是空的，结果广告链路照样在这页上点（真机实测点过「原图」标签
            // 和一颗写着「1」的角标）。再加一条结构判据：树上带「原图 + 复选框」的那颗
            // 状态框就是这页的签名。
            val pickerPage = curAct?.contains("AlbumPreviewUI") == true ||
                refs.any { it.desc.contains("原图") && it.desc.contains("复选框") }
            if (pickerPage) {
                beatResult = BeatResult.OUTSIDE
                beatNote = "发图选择页，只跑附加动作"
                return
            }
            if (policy.mode == PolicyMode.DISABLED && !observe) {
                beatResult = BeatResult.POLICY
                beatNote = "应用策略为不自动点击"
                return
            }
            scanPopupRound = !inPoll
            if (!inPoll) {
                // 开屏窗之外只靠事件驱动，不延长主动轮询；弹窗轮单独节流
                if (!policy.mode.popup && !observe) {
                    beatResult = BeatResult.OUTSIDE
                    beatNote = "该应用未开启弹窗轮"
                    return
                }
                if (now - lastPopupScanAt < POPUP_SCAN_GAP_MS) {
                    beatResult = BeatResult.THROTTLED
                    beatNote = "弹窗轮 ${POPUP_SCAN_GAP_MS}ms 内已扫过"
                    return
                }
                lastPopupScanAt = now
                if (now - lastInteractAt < POPUP_BUSY_MS && !observe) {
                    beatResult = BeatResult.BUSY
                    beatNote = "用户正在操作，稍后再扫"
                    // 不能把这一轮丢掉：弹窗十有八九就是用户刚点出来的，丢掉之后
                    // 再没有任何事件会触发它，真机上表现为「弹窗一直挂着没人管」。
                    // 所以只把它挪到用户停手之后再扫。
                    pendingScanPkg = realPkg
                    handler.removeCallbacks(pendingScan)
                    handler.postDelayed(pendingScan, POPUP_BUSY_MS - (now - lastInteractAt) + 40)
                    return
                }
            }
            // 开屏场景按整个 12 秒窗口算（倒计时结束后才出现的按钮也属于开屏），
            // 但订阅 / 文本推断只在前 9 秒做，两者不能混为一谈。
            val inTextWindow = inPoll && windowAge <= SPLASH_TEXT_MS
            android.util.Log.i(
                "SkipAd",
                "扫描 $realPkg 节点=${refs.size} 开屏窗=${windowAge}ms 策略=${policy.mode} " +
                    "取树=${treeMs}ms（根=${rootMs} 遍历=${treeMs - rootMs} 快路径=$fast 按id=${idMs}ms）" +
                        "距事件=${if (lastContentAt > 0) now - lastContentAt else -1}ms " +
                        "force=$force",
            )
            nodeCount = refs.size
            // 附加动作（青少年弹窗 / 微信原图）默认全关，开关没开时一行退出、零开销。
            // 附加动作已在广告闸门之前执行过一次，这里不再重复匹配。
            // 候选 = 有文案或 id、够窄、且不是业务按钮。这个数字是心跳里最有用的，
            // 它能直接回答「到底是没扫到，还是扫到了但没有一个算候选」。
            candidateCount = refs.count { r ->
                (r.text.isNotEmpty() || r.desc.isNotEmpty() || r.id.isNotEmpty()) &&
                    r.bounds.width() < screen.width() * NARROW_RATIO &&
                    SkipEngine.isSafeTarget(r.text, r.desc)
            }
            if (refs.isEmpty()) {
                beatResult = BeatResult.EMPTY
                beatNote = "这一轮没拿到任何节点"
                return
            }

            if (!inPoll) {
                scanPopup(refs, screen, now)
                beatResult = BeatResult.NO_CANDIDATE
                beatNote = "弹窗轮没有唯一关闭候选"
                return
            }

            // 第一轮：广告 SDK 控件（最可靠，不看文字、不看 9 秒窗）
            if (SkipEngine.builtin) {
                for (r in refs) {
                    if (r.id.isEmpty()) continue
                    if (SkipSources.sdkHit(r.id) && click(r, now, HitReason.SDK_ID)) return
                    if (SkipSources.sdkCloseHit(r.id) && click(r, now, HitReason.EXPLICIT_TEXT)) return
                }
            }
            for (r in refs) {
                if (SkipEngine.boundsHit(r.bounds) && click(r, now, HitReason.COORDINATE)) return
            }

            // 明确信号轮：倒计时归零、按钮延迟渲染、按钮放在任意一角都能覆盖。
            // 不受 9 秒文本窗限制，但仍在 12 秒开屏窗内。
            if (scanExplicit(refs, screen, now)) return

            // 文本推断只在前 9 秒内做
            if (!inTextWindow) {
                beatResult = BeatResult.TEXT_OVER
                beatNote = "超过 9 秒文本窗，只跑了明确信号轮"
                return
            }

            // 用户自己写死的弹窗规则（触发 -> 动作）
            for (p in SkipEngine.popups()) {
                var triggered = false
                for (r in refs) {
                    if (p.trigger.hit(r.text, r.desc, r.id, r.cls)) { triggered = true; break }
                }
                if (!triggered) continue
                if (p.back) {
                    if (doBack(now)) return
                    continue
                }
                val act = p.action ?: continue
                for (r in refs) {
                    if (act.hit(r.text, r.desc, r.id, r.cls) &&
                        click(r, now, HitReason.TEXT_GUESS)
                    ) return
                }
            }

            // 文本推断轮：只认「窄控件」—— 整行宽的列表项、卡片上写着「跳过」
            // 时那是用户要点的功能，不是广告入口。
            // 顺序不是遍历顺序：一屏真假两个「跳过」时，先试更像真按钮的那个
            // （自身可点、面积小、贴近屏幕角）。
            val ordered = HitRanker.order(refs, ::rankKey)
            for (r in ordered) {
                // 记忆命中优先：这一条是上次真正点掉过广告的控件，只是它常常没有文字
                // （有的应用把真按钮做成一个无字图标），靠文案匹配永远轮不到它。
                if (t.fastId.isNotEmpty() && r.id == t.fastId) {
                    if (click(r, now, HitReason.MEMORY)) return
                    continue
                }
                if (r.text.isEmpty() && r.desc.isEmpty() && r.id.isEmpty()) continue
                if (r.bounds.width() >= screen.width() * NARROW_RATIO) continue
                if (!SkipEngine.isSafeTarget(r.text, r.desc)) continue

                if (SkipEngine.customHit(r.text, r.desc, r.id, r.cls) &&
                    click(r, now, HitReason.TEXT_GUESS)
                ) return
                when (SkipEngine.scopedHit(realPkg, t.activity, r.text, r.desc, r.id, windowAge, r.cls)) {
                    SkipEngine.Action.CLICK -> if (click(r, now, HitReason.SUBSCRIPTION)) return
                    SkipEngine.Action.BACK -> {
                        // 订阅的 action:back 是全局返回键，代价比点击更高，
                        // 业务菜单控件命中它等于替用户退出当前页面。
                        if (SkipSources.businessActionId(r.id)) continue
                        // 保守档（textGuess=false，界面写明"不认订阅推断"）不许
                        // 订阅规则按返回键。用户自己写死的弹窗 back 不受此限。
                        if (!currentPolicy.mode.textGuess) continue
                        if (doBack(now)) return
                    }
                    null -> {}
                }
            }
            // 几何猜测轮：靠文案的轮次全没点到，屏幕上又确实有广告痕迹，
            // 才去猜那个「无文字、可点、贴在角落、个头很小」的控件。
            // 每会话只猜一次；猜出来的目标照样过 click() 的全部闸门与二次验证。
            // 广告痕迹可能来自常规遍历（浅层文案），也可能来自 worker 上的深挖一轮。
            // 名单内的应用不看广告话术（那是给保守档当前置证据的）；
            // 名单外的应用根本走不到这里（readTree 已经把候选收成了空表）。
            val adHint = !GuessTargets.needsAdEvidence(t.guess) || looksLikeAd(refs) || t.deepAd
            val guessMax = GuessTargets.maxTries(t.guess)
            if (t.geo.isNotEmpty()) {
                android.util.Log.i(
                    "SkipAd",
                    "几何候选=${t.geo.size} 猜测=${t.guess} 广告痕迹=$adHint " +
                        "深挖=${t.deepAd} 整屏=${t.full} 已猜=$geoTries/$guessMax",
                )
            }
            if (GeoGuess.shouldGuess(geoTap, geoTries >= guessMax, scanHitRule != null, t.geo.size, adHint)) {
                for (r in t.geo) {
                    if (geoTries >= guessMax) break
                    geoTries++
                    if (click(r, now, HitReason.GEOMETRY)) return
                }
            }
            beatResult = BeatResult.NO_CANDIDATE
            beatNote = "开屏窗内没有符合条件的跳过目标"
        } catch (t: Throwable) {
            // 收尾里任何一处抛出（节点被并发回收、跨进程句柄失效）都会冲出
            // Handler 回调，直接把无障碍服务进程带崩。这里吞掉并记账：
            // 丢一轮扫描，服务继续活着 —— 后面的事件很快会再触发一轮。
            android.util.Log.e("SkipAd", "扫描收尾异常: ${t.javaClass.simpleName} ${t.message}")
        } finally {
            // 任何一条 return 路径都会走到这里，所以心跳只在这一个地方写，
            // 不会因为新增分支而漏记。命中优先于「没有候选」的兜底结论。
            if (scanHitRule != null) {
                beatResult = BeatResult.HIT
                beatNote = scanHitRule.orEmpty()
            }
            val costMs = (android.os.SystemClock.elapsedRealtime() - startedAt).toInt()
            // 空转退避只认一个事实：这一轮有没有真的点下去。
            pacer.onScan(scanHitRule != null, scanInSplash)
            beat(
                now, beatPkg, nodeCount, candidateCount, beatStage, beatResult, beatNote,
                costMs, treeMs, rootMs, scanVerifyMs, fast, idMs,
            )
            // 扫描完成：把本次持有的所有节点引用一次性释放。
            // AccessibilityNodeInfo 是跨进程句柄，不能当普通对象缓存到下一轮。
            for (n in scanNodes) recycleNode(n)
            scanNodes.clear()
            scanning = false
            scanningSince = 0L
        }
    }

    /**
     * 屏幕上像广告吗：文案里有「广告 / 推广 / 赞助」，或者有「点击跳转 / 落地页 /
     * 第三方应用」这类热区话术。几何猜测只在这两种迹象下才动手 ——
     * 没有广告痕迹就不猜，免得把普通界面角落的小图标当成跳过按钮。
     */
    private fun looksLikeAd(refs: List<Ref>): Boolean {
        for (r in refs) {
            if (AdHints.looksLikeAd(r.text, r.desc)) return true
        }
        return false
    }

    /**
     * 深挖一轮广告文案（worker 线程，只在几何猜测可能用到时跑）。
     *
     * 只读 text/desc，且只认「点击跳转 / 落地页 / 第三方应用」这类热区话术 ——
     * 信息流里那种「广告」小标签到处都是，用它当证据会把普通页也判成广告页。
     * 不建 [Ref]、不进候选表，节点与耗时上限都比常规遍历更紧；
     * 拿到的子节点当场释放，不登记进 [scanNodes]，免得和常规遍历重复回收。
     */
    private fun deepAdHint(root: AccessibilityNodeInfo, deadline: Long): Boolean {
        val deepDeadline = minOf(
            deadline,
            android.os.SystemClock.elapsedRealtime() + DEEP_AD_TIMEOUT_MS,
        )
        var visited = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int): Boolean {
            if (node == null || depth > DEEP_AD_DEPTH) return false
            if (visited >= DEEP_AD_NODES) return false
            if (android.os.SystemClock.elapsedRealtime() > deepDeadline) return false
            visited++
            val text = node.text?.toString().orEmpty()
            val desc = node.contentDescription?.toString().orEmpty()
            if (AdHints.looksLikeHotspot(text, desc)) return true
            val count = node.childCount
            for (i in 0 until count) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                val hit = runCatching { walk(child, depth + 1) }.getOrDefault(false)
                recycleNode(child)
                if (hit) return true
            }
            return false
        }
        return runCatching { walk(root, 0) }.getOrDefault(false)
    }

    /** 写一条扫描心跳。只在内存，最多 40 条，同一应用同一结论 10 秒内合并。 */
    private fun beat(
        at: Long,
        pkg: String,
        nodes: Int,
        candidates: Int,
        stage: BeatStage,
        result: BeatResult,
        note: String,
        costMs: Int = 0,
        treeMs: Int = 0,
        rootMs: Int = 0,
        verifyMs: Int = 0,
        fast: Boolean = false,
        idMs: Int = 0,
    ) {
        // 切回自己时的那一轮没有任何信息量，界面里不出现，logcat 仍有窗口日志。
        if (result == BeatResult.SELF) return
        ScanLog.add(
            ScanBeat(
                at = at,
                pkg = pkg,
                appLabel = labelOf(pkg),
                nodes = nodes,
                candidates = candidates,
                stage = stage,
                result = result,
                note = note,
                costMs = costMs,
                treeMs = treeMs,
                rootMs = rootMs,
                verifyMs = verifyMs,
                fast = fast,
                idMs = idMs,
            ),
        )
    }

    /** 应用名只查一次，之后走缓存；查不到就直接显示包名。 */
    private fun labelOf(pkg: String): String = labelCache.getOrPut(pkg) {
        runCatching { SkipPolicyStore.displayName(this, pkg) }.getOrDefault(pkg)
    }

    /**
     * 明确信号：SDK 关闭控件、明确跳过 / 关闭文案、四角关闭按钮。
     * 四角判定替代了原来写死的「右上角」，不同 App 把按钮放在哪都能认，
     * 但仍要求控件够小且是窄控件。
     */
    private fun scanExplicit(refs: List<Ref>, screen: Rect, now: Long): Boolean {
        val ordered = HitRanker.order(refs, ::rankKey)
        for (r in ordered) {
            if (r.bounds.width() >= screen.width() * NARROW_RATIO) continue
            // 系统 / 浏览器自带 UI 的关闭按钮（Edge 翻译气泡等）不是广告：
            // 哪怕它落在开屏时间窗、几何像角落关闭键、desc 写着「关闭按钮」，
            // 也直接跳过，不给它算 roundHit / explicit（2026-12-14 误触根因）。
            if (SkipSources.isSystemUiClose(r.id)) continue
            // 裸「关闭 / 关闭按钮」措辞：普通关闭键，不是跳过广告（真机记录 2）。
            if (SkipSources.isBareCloseLabel(r.text, r.desc, r.id)) continue
            if (!SkipEngine.isSafeTarget(r.text, r.desc)) continue
            val s = r.text.ifEmpty { r.desc }
            val corner = SkipSources.closeCornerHit(
                s, r.bounds.left, r.bounds.top, r.bounds.right, r.bounds.bottom,
                screen.width(), screen.height(),
            )
            val explicit = SkipEngine.builtinHit(r.text, r.desc, "") ||
                SkipSources.explicitAdClose(r.text, r.desc, r.id) || corner
            // 只有数字的圆形倒计时：几何 + 资源名双重确认，才算明确跳过按钮。
            val roundHit = ExtraRules.roundEnabled && ExtraRules.isRoundCountdown(
                ExtraRules.Node(
                    r.text, r.desc, r.id,
                    r.bounds.left, r.bounds.top, r.bounds.right, r.bounds.bottom,
                    r.clickable,
                ),
                screen.width(), screen.height(),
            )
            if ((explicit || roundHit) && click(r, now, HitReason.EXPLICIT_TEXT, roundHit)) return true
        }
        return false
    }

    /**
     * 附加动作：青少年模式弹窗 / 微信查看原图。默认全关。
     *
     * 这类目标不是广告，`classify()` 会把「我知道了」判成 UNKNOWN 硬否决，
     * 所以不进广告判定链；但冷却、会话上限、用户空闲、二次验证、点击去重
     * 全部复用既有实现，不新增裸点击路径。只有「今日已跳过广告」计数与
     * 跳过提示语不复用 —— 那两项只统计真正的广告。
     */
    private fun scanExtra(refs: List<Ref>, screen: Rect, now: Long, realPkg: String): Boolean {
        if (!extraTeen && !extraWechat && !extraSendOriginal) return false
        if (observe) return false // 观察模式只识别不点击，附加动作同样不执行
        if (now - lastExtraAt < EXTRA_SCAN_GAP_MS) return false
        lastExtraAt = now
        // 只受自己的配额约束：每窗口最多 3 次、两次之间至少 800ms。
        if (extraWindowClicks >= EXTRA_MAX_PER_WINDOW) return false
        if (now - lastExtraClickAt < EXTRA_CLICK_GAP_MS) return false
        // 刻意不检查 PolicyMode.DISABLED：那是「这个应用的广告别自动点」，
        // 而附加动作（查看原图 / 青少年弹窗）不是广告，由各自的开关决定，
        // 复用同一套二次验证与冷却。否则给应用设了「不自动点击」的用户，
        // 打开原图开关也永远点不动。
        // 用户刚触摸过（点开图片那一下）就让一让，但**不丢这一轮**：
        // 附加动作往往正是这次触摸引出来的，丢了之后没有任何事件会再触发它。
        if (now - lastInteractAt < EXTRA_BUSY_MS) {
            pendingScanPkg = realPkg
            handler.removeCallbacks(pendingScan)
            handler.postDelayed(pendingScan, EXTRA_BUSY_MS - (now - lastInteractAt) + 40)
            return false
        }
        val nodes = refs.map {
            ExtraRules.Node(
                it.text, it.desc, it.id,
                it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom,
                it.clickable,
            )
        }
        // 三项都只在微信里存在，且各有一道页面约束：原图在图片预览页、
        // 「发送原图」在发图选择页（同屏有发送按钮）。别的应用、别的页面一律不碰。
        val inWeChat = realPkg == ExtraRules.WECHAT_PKG
        val act = curAct ?: ""
        val sendOriginalQuiet = now - lastSendOriginalAt < SEND_ORIGINAL_GAP_MS
        val onGallery = inWeChat && isWeChatGallery(act)
        val onPicker = inWeChat && (
            act.contains("AlbumPreviewUI") ||
                nodes.any { it.desc.contains("原图") && it.desc.contains("复选框") }
            )
        val hit = ExtraRules.match(
            realPkg, nodes, screen.width(), screen.height(),
            ExtraRules.Flags(
                teenPopup = extraTeen,
                wechatOriginal = extraWechat && onGallery,
                wechatSendOriginal = extraSendOriginal && onPicker && !sendOriginalQuiet,
            ),
        )
        if (hit != null) {
            val ref = refs.getOrNull(hit.index) ?: return false
            val done = extraClick(ref, now, hit)
            if (done && hit.kind == ExtraRules.Kind.WECHAT_SEND_ORIGINAL) {
                lastSendOriginalAt = now
            }
            return done
        }
        // 树读不到时（微信 8.0.80 起把整个应用的无障碍树关死，实测 0 节点），
        // 文字判据无从下手，改走截屏认圆圈。只在「确实空树 + 发图页 + 开关开」时
        // 触发，树能读到就还是上面的老逻辑，旧版微信行为不变。
        if (hit == null && extraSendOriginal && realPkg == ExtraRules.WECHAT_PKG &&
            curAct?.contains("AlbumPreviewUI") == true && refs.isEmpty() && !sendOriginalQuiet
        ) {
            probeSendOriginalByShot(now)
        }
        // 文字轮没命中：有的版本把「查看原图」画在自绘视图里，树里一个字都读不到
        // （真机实测整页 25 个节点，只有底部四个按钮的 desc）。这种情况退到坐标兜底，
        // 但只在「预览页结构完全对上」时才出手，见 ExtraRules.wechatGalleryTap。
        if (extraWechat && realPkg == ExtraRules.WECHAT_PKG && isWeChatGallery(act)) {
            val p = ExtraRules.wechatGalleryTap(nodes, screen.width(), screen.height())
                ?: ExtraRules.wechatGalleryTapUnclickablePill(nodes, screen.width(), screen.height())
            if (p != null) return extraTapOriginal(p, now)
        }
        // 排障用：能一眼看出是「没扫到候选」还是「文案/尺寸没对上」。
        // 青少年弹窗每天只在首次启动出现一次，错过要等一天，所以这条走 INFO：
        // release 进程里 Log.d 会被 liblog 的级别缓存丢掉（见快照 §13）。
        val teenSeen = extraTeen && refs.any {
            it.text.contains("青少年") || it.text.contains("未成年") ||
                it.desc.contains("青少年") || it.desc.contains("未成年")
        }
        if (teenSeen) {
            val cand = refs.count { r ->
                val s = if (r.text.isNotEmpty()) r.text.trim() else r.desc.trim()
                s.isNotEmpty() && s.length <= 8 &&
                    s in setOf("我知道了", "我知道啦", "知道了", "好的", "好", "关闭", "跳过")
            }
            android.util.Log.i(
                "SkipAd",
                "青少年弹窗未命中: 节点=${refs.size} 候选=$cand 活动=${curAct ?: "?"}",
            )
        } else {
            android.util.Log.d(
                "SkipAd",
                "附加动作未命中: 节点=${refs.size} 策略=${currentPolicy.mode} 活动=${curAct ?: "?"}",
            )
        }
        return false
    }

    /**
     * 安装弹窗拦截的判定入口。
     *
     * 执行器复用 [extraClick]，所以二次验证、去重、可点击性检查全都不新增。
     * 只有两点不同：
     * ① 冷却用 300ms —— 安装弹窗通常在点完广告后立刻弹出来，800ms 的广告冷却
     *    会把这次拦截整个挡掉；
     * ② 不检查 `sessionClicks` —— 那是开屏广告会话的上限，与安装弹窗无关。
     */
    private fun scanInstall(refs: List<Ref>, screen: Rect, now: Long, pkg: String): Boolean {
        if (refs.isEmpty()) return false
        val nodes = refs.map {
            ExtraRules.Node(
                it.text, it.desc, it.id,
                it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom,
                it.clickable,
            )
        }
        val hit = ExtraRules.matchInstall(nodes, screen.width())
        if (hit == null) {
            // 真机排障用：拦截没生效时，这条能直接看出是文案没对上还是尺寸被过滤。
            val w = screen.width()
            val brief = nodes.asSequence()
                .map { it.text.ifEmpty { it.desc }.trim() to it }
                .filter { it.first.isNotEmpty() && it.first.length <= 6 }
                .take(10)
                .joinToString(" / ") { "${it.first}(${it.second.width}x${it.second.height},c=${it.second.clickable})" }
            android.util.Log.i("SkipAd", "安装器未命中 W=$w 短文本=$brief")
            return false
        }
        val ref = refs.getOrNull(hit.index)
        if (ref == null) {
            android.util.Log.i("SkipAd", "安装器索引越界 index=${hit.index} refs=${refs.size}")
            return false
        }
        return extraClick(
            ref, now, hit, INSTALL_CLICK_GAP_MS,
            expectPkg = pkg, installMode = true,
        )
    }

    /**
     * 附加动作的坐标兜底：预览页读不到按钮文字时，点左下角那块固定区域。
     *
     * 只走手势、不碰节点（树里根本没有那个按钮）。去重键用坐标合成，冷却、
     * 每窗口配额与文字轮共用同一套字段，所以同一张图不会被连点两次。
     */
    private fun extraTapOriginal(p: ExtraRules.Point, now: Long): Boolean {
        val key = "extra:orig|tap|" + p.x + "," + p.y
        val sinceSame = now - (extraSameAt[key] ?: 0L)
        if (sinceSame < EXTRA_SAME_GAP_MS) {
            android.util.Log.i("SkipAd", "查看原图兜底未执行: 同位置 ${sinceSame}ms 前刚点过")
            return false
        }
        if (now - lastExtraClickAt < EXTRA_CLICK_GAP_MS) {
            android.util.Log.i("SkipAd", "查看原图兜底未执行: 冷却中")
            return false
        }
        if (extraWindowClicks >= EXTRA_MAX_PER_WINDOW) {
            android.util.Log.i("SkipAd", "查看原图兜底未执行: 本窗口配额已用完")
            return false
        }
        val path = Path()
        path.moveTo(p.x.toFloat(), p.y.toFloat())
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 40))
            .build()
        if (!dispatchGesture(gesture, null, null)) {
            android.util.Log.i("SkipAd", "查看原图兜底未执行: 手势没派发出去 ${p.x},${p.y}")
            return false
        }
        extraSameAt[key] = now
        extraWindowClicks++
        lastExtraClickAt = now
        android.util.Log.i("SkipAd", "查看原图兜底: 按结构点了 ${p.x},${p.y}")
        showExtraToast("已查看原图", now)
        return true
    }

    // ---- 截屏兜底：微信 8.0.80+ 无障碍树为空时，从像素认「原图」圆圈 ----

    /** 微信图片预览页 Activity 名（旧版 ImageGalleryUI，新版可能改叫 GalleryReportUI 等）。 */
    private fun isWeChatGallery(act: String?): Boolean {
        if (act.isNullOrEmpty()) return false
        return act.contains("ImageGalleryUI") || act.contains("GalleryReportUI") ||
            act.contains("GalleryUI")
    }

    @Volatile
    private var shotExec: java.util.concurrent.ExecutorService? = null

    /** 截屏是异步的，靠这个位挡住重入：一次没回来之前不再发起第二次。 */
    @Volatile
    private var shotProbeBusy = false

    private var lastShotProbeAt = 0L

    private fun shotExecutor(): java.util.concurrent.ExecutorService {
        val cur = shotExec
        if (cur != null && !cur.isShutdown) return cur
        val fresh = java.util.concurrent.Executors.newSingleThreadExecutor()
        shotExec = fresh
        return fresh
    }

    /**
     * 截一张图，看「原图」圆圈勾没勾。
     *
     * 只在 `scanExtra` 判定「微信 + 发图页 + 开关开 + 树为空」时调用。截到的是
     * 全屏，分析在后台线程做；拿到结果再切回 handler 发点击，避免在无障碍
     * 回调线程里直接 dispatchGesture。
     */
    private fun probeSendOriginalByShot(now: Long) {
        if (shotProbeBusy) return
        if (destroyed) return
        if (!GalleryShot.supported()) return
        if (now - lastShotProbeAt < SHOT_PROBE_GAP_MS) return
        lastShotProbeAt = now
        shotProbeBusy = true
        GalleryShot.probe(this, shotExecutor()) { p ->
            shotProbeBusy = false
            if (!destroyed && p != null) {
                if (p.checked) {
                    android.util.Log.i("SkipAd", "截屏兜底: 原图已勾选 ${p.x},${p.y}")
                } else {
                    handler.post {
                        if (!destroyed) extraTapSendOriginal(p.x, p.y, System.currentTimeMillis())
                    }
                }
            }
        }
    }

    /** 按截屏定位到的坐标点一下「原图」圆圈。冷却/去重/配额复用附加动作那一套。 */
    private fun extraTapSendOriginal(x: Int, y: Int, now: Long): Boolean {
        val key = "extra:sendorig|tap|$x,$y"
        val sinceSame = now - (extraSameAt[key] ?: 0L)
        if (sinceSame < EXTRA_SAME_GAP_MS) {
            android.util.Log.i("SkipAd", "截屏兜底未执行: 同位置 ${sinceSame}ms 前刚点过")
            return false
        }
        if (now - lastExtraClickAt < EXTRA_CLICK_GAP_MS) {
            android.util.Log.i("SkipAd", "截屏兜底未执行: 冷却中")
            return false
        }
        if (extraWindowClicks >= EXTRA_MAX_PER_WINDOW) {
            android.util.Log.i("SkipAd", "截屏兜底未执行: 本窗口配额已用完")
            return false
        }
        val path = Path()
        path.moveTo(x.toFloat(), y.toFloat())
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 40))
            .build()
        if (!dispatchGesture(gesture, null, null)) {
            android.util.Log.i("SkipAd", "截屏兜底未执行: 手势没派发出去 $x,$y")
            return false
        }
        extraSameAt[key] = now
        extraWindowClicks++
        lastExtraClickAt = now
        lastSendOriginalAt = now
        android.util.Log.i("SkipAd", "截屏兜底: 勾选原图 $x,$y")
        showExtraToast("已勾选原图", now)
        return true
    }

    /** 附加动作的轻提示。与广告跳过提示分开节流：两者文案与触发场景都不一样。 */
    private fun showExtraToast(text: String, now: Long) {
        if (observe) return
        if (now - lastExtraToastAt < EXTRA_TOAST_GAP_MS) return
        lastExtraToastAt = now
        handler.post {
            runCatching { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
        }
    }

    /** 附加动作的唯一执行出口：二次验证 -> 控件点击 -> 可选手势兜底 -> 统一记账。 */
    private fun extraClick(
        ref: Ref,
        now: Long,
        hit: ExtraRules.Hit,
        gapMs: Long = CLICK_GAP_MS,
        expectPkg: String = policyPkg,
        installMode: Boolean = false,
    ): Boolean {
        val base = "extra:${hit.kind.name}|" + ref.id + "|" + ref.text.replace(NUM, "")
        val key = base + "|" + ref.bounds.left + "," + ref.bounds.top
        // 同一颗按钮（同 id、同文案、同位置）只在 1.5 秒内算「刚点过」。
        // 原来是「累计 2 次就永久拒」，而这类逐张点一次的场景里，每张的按钮都落在
        // 同一位置、同一文案上，于是同一次会话里第三张之后再也不点 —— 这正是「大多时候不点」的主因。
        val sinceSame = now - (extraSameAt[key] ?: 0L)
        if (sinceSame < EXTRA_SAME_GAP_MS) {
            android.util.Log.i("SkipAd", "附加动作未执行(${hit.kind.label}): 同控件 ${sinceSame}ms 前刚点过")
            return false
        }
        if (now - lastExtraClickAt < gapMs) {
            android.util.Log.i("SkipAd", "附加动作未执行(${hit.kind.label}): 冷却中，还差 ${gapMs - (now - lastExtraClickAt)}ms")
            return false
        }
        val node = scanNodes.getOrNull(ref.nodeIndex)
        if (node == null) {
            android.util.Log.i("SkipAd", "附加动作未执行(${hit.kind.label}): 节点索引失效 idx=${ref.nodeIndex} size=${scanNodes.size}")
            return false
        }
        val fresh = Rect()
        val v = verifyBeforeClick(ref, node, fresh, expectPkg, installMode, extraMode = !installMode)
        if (v.deny != null) {
            android.util.Log.i("SkipAd", "附加动作未执行(${hit.kind.label}): ${v.deny}")
            return false
        }
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth <= 3) {
            if (cur.isClickable && cur.isEnabled &&
                cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) {
                markExtra(key, base, ref, now, hit)
                return true
            }
            val parent = cur.parent
            if (parent != null) scanNodes.add(parent)
            cur = parent
            depth++
        }
        if (gestureFallback && now - lastGestureAt > 700 &&
            fresh.width() > 20 && fresh.height() > 20
        ) {
            val path = Path().apply { moveTo(fresh.exactCenterX(), fresh.exactCenterY()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 40))
                .build()
            lastGestureAt = now
            if (dispatchGesture(gesture, null, null)) {
                markExtra(key, base, ref, now, hit)
                return true
            }
        }
        return false
    }

    /**
     * 借 mark() 统一写冷却 / 去重 / 会话点击上限，规则名标明是附加动作。
     * `ad = false`：附加动作不是广告，不进「今日已跳过广告」，也不弹跳过提示。
     */
    private fun markExtra(key: String, base: String, ref: Ref, now: Long, hit: ExtraRules.Hit) {
        mark(
            key, base, ref.bounds.left, ref.bounds.top, now,
            Decision(
                score = Weights.HIGH_MIN,
                level = Confidence.HIGH,
                kind = AdKind.POPUP,
                action = DecisionAction.CLICK,
                rule = "extra:${hit.kind.name.lowercase()}",
                reasons = listOf(hit.kind.label),
                policyAllowed = true,
            ),
            ad = false,
            extra = true,
        )
        extraSameAt[key] = now
        // 跨目标冷却也要记：key 含 id 与坐标，弹窗重绘就会变，
        // 只靠 key 去重会让同一个弹窗在动画期间被连点。
        lastExtraClickAt = now
        extraWindowClicks++
        // 测试模式：mark() 刚给这个控件记了一次，立刻抹掉，让它永远停在 1 次，
        // 从而绕过 MAX_SAME_CLICKS 的 2 次上限；关掉开关后计数也是干净的。
        // 只针对安装拦截，青少年的「我知道了」和微信原图仍受原上限约束。
        if (installTestMode && hit.kind == ExtraRules.Kind.INSTALL_CANCEL) {
            clickCounts.remove(key)
        }
        android.util.Log.i("SkipAd", "附加动作已执行: ${hit.kind.label} ${hit.label}")
    }

    /**
     * 应用内弹窗：只有「明确广告关闭信号」才进，纯 `×` / 「不感兴趣」一律不点。
     *
     * 区分插屏弹窗与信息流广告的关键启发式：插屏 / 全屏推广通常只有**一个**关闭控件，
     * 信息流列表里会同时出现多个广告卡片的「关闭广告」。候选超过一个就整个放弃，
     * 宁可漏掉一次弹窗，也不要在用户刷列表时替他连点。
     *
     * 每个会话最多关一次；上游 scan 已保证策略允许且用户 900ms 内没交互。
     */
    private fun scanPopup(refs: List<Ref>, screen: Rect, now: Long): Boolean {
        if (popupClicks >= 1) return false
        val candidates = ArrayList<Ref>(2)
        val seen = HashSet<String>()
        for (r in refs) {
            if (r.bounds.width() >= screen.width() * NARROW_RATIO) continue
            if (!SkipEngine.isSafeTarget(r.text, r.desc)) continue
            val s = r.text.ifEmpty { r.desc }
            val sdk = SkipSources.sdkCloseHit(r.id)
            val corner = SkipSources.closeCornerHit(
                s, r.bounds.left, r.bounds.top, r.bounds.right, r.bounds.bottom,
                screen.width(), screen.height(),
            )
            // 光有「关闭广告」四个字不够，还得有 SDK id 或屏幕级四角这类硬信号
            if (!sdk && !corner) continue
            if (!sdk && !SkipEngine.explicitPopupClose(r.text, r.desc, r.id)) continue
            val key = r.id + "|" + s.replace(NUM, "")
            if (!seen.add(key)) continue
            candidates.add(r)
            if (candidates.size > 1) return false
        }
        if (candidates.size != 1) return false
        val r = candidates[0]
        if (click(r, now, HitReason.EXPLICIT_TEXT)) {
            popupClicks++
            android.util.Log.i("SkipAd", "已关闭推广弹窗: ${r.id.ifEmpty { r.text }}")
            return true
        }
        return false
    }

    /**
     * 受限遍历：深度、候选数、访问总数、耗时四个上限同时生效。
     * 每个遍历到的节点都登记进 [scanNodes]（扫描结束统一 recycle），
     * Ref 只保存它的下标和纯数据，不持有节点本身。
     */
    /**
     * 按文字问系统要节点，位置还得和记忆里对得上。
     *
     * `findAccessibilityNodeInfosByText` 走的是系统内部的文本索引，比逐节点遍历
     * 整棵树快得多。命中后仍然只当作「候选」交给后面的统一判定，
     * 位置偏了就当这一轮没命中，退回完整扫描。
     */
    private fun findTextHit(
        root: AccessibilityNodeInfo,
        hint: HitMemory.TextHint,
        screen: Rect,
    ): AccessibilityNodeInfo? {
        val sw = screen.width()
        val sh = screen.height()
        if (sw <= 0 || sh <= 0) return null
        val found = runCatching {
            root.findAccessibilityNodeInfosByText(hint.text)
        }.getOrNull() ?: return null
        var hit: AccessibilityNodeInfo? = null
        for (n in found) {
            if (hit != null) continue
            if (!n.isVisibleToUser) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() <= 0 || r.height() <= 0) continue
            val dx = kotlin.math.abs(r.left.toFloat() / sw - hint.cxPct)
            val dy = kotlin.math.abs(r.top.toFloat() / sh - hint.cyPct)
            if (dx <= 0.10f && dy <= 0.10f) hit = n
        }
        found.forEach { if (it !== hit) recycleNode(it) }
        return hit
    }

    /**
     * 把一个节点读成 [Ref]：只读判定真的会用到的那几项。
     * 三样文本全空、不可见、尺寸为零、或不在屏幕内的节点返回 null。
     */
    private fun refOf(node: AccessibilityNodeInfo, index: Int, screen: Rect): Ref? {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val id = node.viewIdResourceName ?: ""
        if (text.isEmpty() && desc.isEmpty() && id.isEmpty()) return null
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!node.isVisibleToUser || rect.width() <= 0 || rect.height() <= 0) return null
        if (!Rect.intersects(rect, screen)) return null
        val cls = if (SkipEngine.needsClass) node.className?.toString()?.trim().orEmpty() else ""
        return Ref(index, text, desc, id, rect, cls, node.isClickable)
    }

    /**
     * 这一轮允许怎么猜。[bold] 为真时按放开档收候选（四角 + 免话术 + 六成铺屏）；
     * 为 null 表示压根不猜——名单外的应用、或者本窗口已经猜满了。
     */
    private class GeoPlan(val mode: GuessTargets.Mode) {
        val bold: Boolean get() = mode == GuessTargets.Mode.BOLD
    }

    /**
     * 附加动作的跨窗口补扫。
     *
     * 虎牙的「青少年模式」弹窗是独立窗口（真机实测 Window #12，770x819 居中，ty=APPLICATION），
     * 不是底下那个铺满屏幕的首页的一部分。rootInActiveWindow 拿到的是首页，弹窗里的
     * 「我知道了」一个节点都读不到。
     *
     * 三条克制：① 只在附加动作开关开着时跑；② 只收有文字的节点、不采几何候选、
     * 不参与广告判定；③ 活动窗口已由主链路整棵收过，这里跳过不重复收，否则
     * 「候选唯一」这条安全约束会永远失效。
     */
    private fun collectOtherWindows(screen: Rect, deadline: Long, out: MutableList<List<Ref>>) {
        val list = runCatching { windows }.getOrNull() ?: return
        var extra = 0
        var noRoot = 0
        var total = 0
        for (w in list) {
            if (out.size >= EXTRA_OTHER_MAX) break
            if (android.os.SystemClock.elapsedRealtime() > deadline) break
            // 这里刻意不按 isActive 跳过。腾讯视频的青少年弹窗是独立窗口，
            // 它自己就是当前活动窗口（isActive=true），而 rootInActiveWindow
            // 给的是它下面那层 Activity 的树 —— 跳过就等于永远看不到弹窗。
            // 误点风险由各组独立匹配兜住：matchTeen 要求同组内有提示语、
            // 且白名单按钮唯一，跨组不会拼凑。
            val r = runCatching { w.root }.getOrNull()
            if (r == null) {
                // 缺 flagRetrieveInteractiveWindows 时这里会一直命中：非活动窗口拿不到根。
                noRoot++
                continue
            }
            scanNodes.add(r)
            extra++
            val pkg = runCatching { r.packageName?.toString() }.getOrNull().orEmpty()
            // 与主链路同一条性质：系统窗口与本应用不碰。
            if (pkg.isEmpty() || pkg == packageName || isSkipPkg(pkg)) continue
            val g = ArrayList<Ref>(EXTRA_OTHER_NODES)
            runCatching {
                collect(r, g, ArrayList<Ref>(0), null, 0, screen, deadline, scanNodes.size - 1, EXTRA_COLLECT_DEPTH)
            }.onFailure { android.util.Log.i("SkipAd", "补扫窗口失败: ${it.javaClass.simpleName}") }
            if (g.isNotEmpty()) {
                out.add(g)
                total += g.size
            }
        }
        // 只在真拿到东西、或真拿不到根时打：平时这条一声不响。
        // 青少年弹窗每天只出现一次，错过等一天，所以用 INFO（release 里 Log.d 会被吞掉）。
        if (total > 0 || noRoot > 0) {
            android.util.Log.i(
                "SkipAd",
                "跨窗口补扫: 窗口=${list.size} 取到根=$extra 无根=$noRoot 分组=${out.size} 节点=$total",
            )
        }
    }

    /**
     * 逐个窗口看附加动作。
     *
     * 只放行青少年弹窗：微信原图那两项有页面约束（Activity 名 / 同屏发送按钮），
     * 在别的窗口里既判不准也没必要，索性不认。
     */
    private fun scanExtraOther(
        groups: List<List<Ref>>,
        screen: Rect,
        now: Long,
        realPkg: String,
    ): Boolean {
        if (!extraTeen || groups.isEmpty()) return false
        // 与 scanExtra 共用同一套闸：观察模式只识别不点击，每窗口也受同一个配额。
        // 少了这两条，观察模式下青少年弹窗照样会被点掉，且配额对它完全无效。
        if (observe) return false
        if (extraWindowClicks >= EXTRA_MAX_PER_WINDOW) return false
        for (g in groups) {
            val nodes = g.map {
                ExtraRules.Node(
                    it.text, it.desc, it.id,
                    it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom,
                    it.clickable,
                )
            }
            val hit = ExtraRules.match(
                realPkg, nodes, screen.width(), screen.height(),
                ExtraRules.Flags(teenPopup = true),
            ) ?: continue
            if (hit.kind != ExtraRules.Kind.TEEN_POPUP) continue
            val ref = g.getOrNull(hit.index) ?: continue
            if (extraClick(ref, now, hit)) return true
        }
        return false
    }

    private fun collect(
        node: AccessibilityNodeInfo?,
        out: MutableList<Ref>,
        /** 无文字可点的小控件：单独收在这里，不混进候选表。 */
        geo: MutableList<Ref>,
        /** 这一轮允许怎么猜；null = 不猜。 */
        plan: GeoPlan?,
        depth: Int,
        screen: Rect,
        deadline: Long,
        index: Int,
        /** 遍历深度上限：常规 12 层；附加动作开着时放宽到 [EXTRA_COLLECT_DEPTH]。 */
        depthLimit: Int = MAX_DEPTH,
    ) {
        if (node == null || depth > depthLimit || out.size >= MAX_NODES) return
        if (scanNodes.size >= MAX_VISITED) return
        if (android.os.SystemClock.elapsedRealtime() > deadline) return
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val id = node.viewIdResourceName ?: ""
        // 剩下的属性每读一次都是一次跨进程往返。一屏里占大多数的纯容器节点
        // （三个文本都空）根本不会生成 Ref，读了也没人用——所以全部挪进判空里。
        if (text.isNotEmpty() || desc.isNotEmpty() || id.isNotEmpty()) {
            // className 只有订阅里写了 [name="..."] 时才会有人用，按需读。
            val cls = if (SkipEngine.needsClass) node.className?.toString()?.trim().orEmpty() else ""
            val clickable = node.isClickable
            val rect = Rect()
            node.getBoundsInScreen(rect)
            // 不可见的节点永远不点：广告 SDK 常放一个 0×0 或屏幕外的假跳过按钮
            if (node.isVisibleToUser && rect.width() > 0 && rect.height() > 0 &&
                Rect.intersects(rect, screen)
            ) {
                out.add(Ref(index, text, desc, id, rect, cls, clickable))
            }
        } else if (plan != null && geo.size < MAX_GEO_CANDS) {
            // 自绘按钮：跳过按钮直接画在 Canvas 上，节点里既没文字也没 id，
            // 只剩「位置 + 个头 + 可点」。这里只负责把它当候选收着，
            // 点不点由 finishScan 的几何轮（连同全部闸门）决定。
            if (node.isClickable) {
                val grect = Rect()
                node.getBoundsInScreen(grect)
                if (node.isVisibleToUser && grect.width() > 0 && grect.height() > 0 &&
                    Rect.intersects(grect, screen) &&
                    HitGeometry.isSmallControl(
                        grect.width(), grect.height(), screen.width(), screen.height(),
                    ) &&
                    HitGeometry.isGuessBand(
                        grect.centerX(), grect.centerY(), screen.width(), screen.height(), plan.bold,
                    )
                ) {
                    geo.add(Ref(index, "", "", "", grect, "", true))
                }
            }
        }
        val n = node.childCount
        for (i in 0 until n) {
            if (android.os.SystemClock.elapsedRealtime() > deadline) return
            if (scanNodes.size >= MAX_VISITED || out.size >= MAX_NODES) return
            // 跨进程 getChild 没有超时参数，单次卡死能把整轮拖垮 —— 真机见过一次
            // 遍历 6611ms（deadline 只在每层进入时检查，拦不住单次 IPC）。这里量
            // 一下单次耗时，超阈值就记下来并放弃这一层的剩余兄弟：已经采到的节点
            // 照常返回，总比整轮作废、再拿过期坐标去过期复核强。
            val childStart = android.os.SystemClock.elapsedRealtime()
            val child = node.getChild(i)
            val childMs = android.os.SystemClock.elapsedRealtime() - childStart
            if (childMs > CHILD_READ_TIMEOUT_MS) {
                android.util.Log.w(
                    "SkipAd",
                    "取子树卡顿: 第 ${i + 1}/${n} 个孩子耗时 ${childMs}ms，放弃该层剩余节点",
                )
                return
            }
            if (child == null) continue
            scanNodes.add(child)
            collect(
                child, out, geo, plan, depth + 1, screen, deadline, scanNodes.size - 1, depthLimit,
            )
        }
    }

    // ---------------- 动作 ----------------

    /**
     * 唯一的点击出口。所有扫描轮最后都到这里，统一过五道关：
     * 多条件评分 -> 广告类型 -> 应用策略 -> 冷却 -> 观察模式。
     * 观察模式下这里会完整识别并记录，但永远不执行任何点击 / 返回键。
     */
    /**
     * 点击前的「目标探测」结果：谁会被真正点到、它有多大。
     * node 为 null 表示整条祖先链都不可点。
     */
    private class ClickProbe(
        val node: AccessibilityNodeInfo?,
        val selfClickable: Boolean,
        val w: Int,
        val h: Int,
        val areaPct: Int,
    )

    /**
     * 找出点击真正会落到的节点，并量它的面积占比。
     *
     * 跳过按钮常见两种形态：自己可点的 TextView/ImageView，或者包在
     * FrameLayout 里不可点、由父容器响应点击。两种都允许，但如果可点的
     * 那一层是整屏广告图，那它不是跳过按钮，是广告热区。
     *
     * 只读不点；拿到的父节点登记进 [scanNodes]，由扫描结束统一回收。
     */
    private fun probeClickTarget(start: AccessibilityNodeInfo): ClickProbe {
        val self = start.isClickable && start.isEnabled
        if (self) {
            val r = Rect()
            start.getBoundsInScreen(r)
            return ClickProbe(
                start, true, r.width(), r.height(),
                (HitGeometry.areaRatio(r.width(), r.height(), scanScreenW, scanScreenH) * 100).toInt(),
            )
        }
        var cur: AccessibilityNodeInfo? = start
        var depth = 0
        while (cur != null && depth <= 3) {
            if (cur.isClickable && cur.isEnabled) {
                val r = Rect()
                cur.getBoundsInScreen(r)
                return ClickProbe(
                    cur, false, r.width(), r.height(),
                    (HitGeometry.areaRatio(r.width(), r.height(), scanScreenW, scanScreenH) * 100).toInt(),
                )
            }
            val parent = cur.parent
            if (parent != null) scanNodes.add(parent)
            cur = parent
            depth++
        }
        return ClickProbe(null, false, 0, 0, 0)
    }

    /** 排序用的轻量键：只读扫描阶段已有的纯数据，不额外跨进程。 */
    private fun rankKey(r: Ref): HitRanker.RankKey = HitRanker.RankKey(
        clickable = r.clickable,
        width = r.bounds.width(),
        height = r.bounds.height(),
        left = r.bounds.left,
        top = r.bounds.top,
        right = r.bounds.right,
        bottom = r.bounds.bottom,
        screenW = scanScreenW,
        screenH = scanScreenH,
    )

    private fun click(ref: Ref, now: Long, reason: HitReason, round: Boolean = false): Boolean {
        // 树还在长的时候先别点。
        //
        // 腾讯视频开屏的真机曲线：908ms 节点=3、1706ms 节点=6（「跳过」文字已经
        // 能读到了）、2394ms 节点=23、3236ms 节点=71、3540ms 节点=86 才稳定。
        // 在 1.7 秒那一下点下去必然无效 —— 可点容器还没 attach，白耗一次额度，
        // 之前还会把自己拉黑。开屏窗里节点数还没到阈值就再等一轮，
        // inFastWindow 只管前 3 秒，之后无论树多大都放行，小页面不会被饿死。
        if (sessionClicks == 0 && inFastWindow(now) && scanNodes.size < MIN_CLICK_NODES) {
            return false
        }
        // 倒计时文本每秒都在变（"跳过 5s" -> "跳过 4s"），直接拿原文当 key
        // 等于没有判重。去掉数字和空白后才是同一个控件；再带上位置，
        // 让同文案但不同位置的控件彼此可区分（下面用 16px 容差认同一个按钮）。
        val base = ref.id.ifEmpty { "geom" } + "|" + ref.text.replace(NUM, "") + "|" +
            ref.desc.replace(NUM, "")
        // 无 id 的自绘控件没有稳定身份，用几何位置当键：拉黑、判重都靠它。
        val deadKey = ref.id.ifEmpty {
            "geom@" + ref.bounds.left + "," + ref.bounds.top + "," +
                ref.bounds.right + "," + ref.bounds.bottom
        }
        val key = base + "|" + ref.bounds.left + "," + ref.bounds.top
        // 倒计时从「跳过 10s」变「跳过 9s」时按钮常会左右挪几像素，而点击前的
        // 二次验证允许 16px 漂移；判重也必须按同一容差认作同一个控件，否则
        // key 一变，「点完没跳走再试一次」就永远轮不到。
        val sameAsLast = ClickTarget.same(
            base, ref.bounds.left, ref.bounds.top,
            lastClickBase, lastClickLeft, lastClickTop,
        )
        // 上次点了这个控件、页面却纹丝不动 —— 不在它身上浪费额度，
        // 改试同一个父容器里那个「没有文字、窄、可点」的图标（真跳过常常就是这种图标）。
        if (!observe && DeadTargets.isDead(policyPkg, deadKey, now)) {
            val icon = iconSiblingRef(ref)
            if (icon != null) {
                android.util.Log.i(
                    "SkipAd",
                    "补位: ${ref.id.ifEmpty { "无 id 文本候选" }} 已判无效，改试同容器图标 " +
                        icon.id.ifEmpty { "${icon.bounds.left},${icon.bounds.top}" },
                )
                if (click(icon, now, HitReason.SIBLING_ICON, round)) return true
            }
            return false
        }
        if (!observe) {
            if (sessionClicks >= MAX_SESSION_CLICKS) return false
            if ((clickCounts[key] ?: 0) >= MAX_SAME_CLICKS) return false
            // 本窗口已经点过一次，就只允许对「同一个控件」重试。
            if (sessionClicks >= 1 && key != lastClickKey && !sameAsLast) return false
            if (now - lastClickAt < CLICK_GAP_MS) return false
        }

        // 判定之前先摸清「真正会被点到的是谁」：控件自己可点就用它，
        // 否则向上找 ≤3 层第一个可点祖先，并量出它的面积占比。
        // 只读不点 —— 判定通过之后才在这个节点上 performAction。
        val node = scanNodes.getOrNull(ref.nodeIndex) ?: return false
        val probe = probeClickTarget(node)

        val b = ref.bounds
        val label = ref.text.ifEmpty { ref.desc }
        val age = now - windowAt
        val kind = SkipEngine.classify(
            ref.text, ref.desc, ref.id, b,
            scanScreenW, scanScreenH, scanInSplash, reason, round,
        )
        // 明确跳过文案：只作评分证据，不再直接豁免「整屏可点祖先」。
        // 腾讯视频开屏把「跳过」放在整屏广告容器里，几何上跟假按钮一模一样；
        // 裸「跳过 / 关闭」在普通 UI 里也遍地都是，豁免只给强广告证据
        // （SDK 关闭控件 id 或「跳过广告」这类明确文案），见下方 trapExemption。
        val explicit = (SkipEngine.builtin && SkipEngine.builtinHit(ref.text, ref.desc, "")) ||
            SkipSources.explicitAdClose(ref.text, ref.desc, ref.id) ||
            // 圆形倒计时本身就是明确的跳过按钮，按「明确文案」记分，
            // 否则纯数字控件拿不到分数会被 DecisionCore 判成低置信度。
            round

        val facts = NodeFacts(
            pkg = policyPkg,
            text = ref.text,
            desc = ref.desc,
            id = ref.id,
            cls = ref.cls,
            left = b.left, top = b.top, right = b.right, bottom = b.bottom,
            screenW = scanScreenW, screenH = scanScreenH,
            clickable = ref.clickable,
            visible = true,
            inSplash = scanInSplash,
            freshWindow = windowFresh,
            windowAgeMs = age,
            popupRound = scanPopupRound,
            reason = reason,
            kind = kind,
            safeTarget = SkipEngine.isSafeTarget(ref.text, ref.desc),
            sdkId = SkipEngine.builtin && SkipSources.sdkHit(ref.id),
            sdkClose = SkipSources.sdkCloseHit(ref.id),
            explicitText = explicit,
            systemUiClose = SkipSources.isSystemUiClose(ref.id),
            bareCloseLabel = SkipSources.isBareCloseLabel(ref.text, ref.desc, ref.id),
            // 业务操作栏 id（action1… / like / coin / fav）一律不进广告判定：
            // B 站的 `:id/action1` 在开屏页当跳过、在视频页是点赞，同一个 id
            // 两个身份，只按 id 认它必然点错。
            businessId = SkipSources.businessActionId(ref.id),
            corner = SkipSources.closeCornerHit(
                label, b.left, b.top, b.right, b.bottom, scanScreenW, scanScreenH,
            ),
            scopedRule = SkipEngine.scopedHit(
                policyPkg, curAct, ref.text, ref.desc, ref.id, age, ref.cls,
            ) != null,
            globalRule = SkipEngine.globalHit(ref.text, ref.desc, ref.id, age, ref.cls),
            customRule = SkipEngine.customHit(ref.text, ref.desc, ref.id, ref.cls),
            trapAncestor = HitGeometry.isTrapAncestor(
                probe.selfClickable, probe.w, probe.h, scanScreenW, scanScreenH,
                // 豁免只给强广告证据；裸「跳过 / 关闭」不再豁免整屏热区，
                // 否则点下去就是整屏广告落地页（2026-12-14 记录 3 误触）。
                explicitSkipText = SkipSources.trapExemption(ref.text, ref.desc, ref.id),
            ),
            ancestorAreaPct = probe.areaPct,
            siblingIcon = reason == HitReason.SIBLING_ICON,
            // 记忆命中的是「上次点中并复核生效的同一个控件」，要把这条证据带进判定，
            // 否则它只是一个没有文字、没有规则的节点，分数永远过不了线（真机踩过）。
            remembered = reason == HitReason.MEMORY,
            // 纯几何猜测：没有文案佐证，只有「贴角落 + 个头小 + 可点」。
            geometry = reason == HitReason.GEOMETRY,
            coordinateRule = SkipEngine.boundsHit(b),
            cooldownActive = now < cooldownUntil,
            observe = observe,
            mode = currentPolicy.mode,
            userIdle = now - lastInteractAt >= 900,
        )

        var d = DecisionCore.decide(facts)
        // 中置信度：只记录，等同一目标短时间内再次出现且证据变强才升级一次。
        if (!observe && d.level == Confidence.MID) {
            val prev = evidence[key]
            val repeat = prev != null &&
                now - prev.first <= Weights.EVIDENCE_WINDOW_MS && d.score >= prev.second
            if (repeat) {
                evidence.remove(key)
                d = DecisionCore.decide(facts.copy(evidenceRepeat = true))
            } else {
                evidence[key] = now to d.score
            }
        }

        // 观察记录只存内存。观察模式下同一个目标 4 秒内只刷一次，避免刷屏。
        val lastRecord = lastRecordAt[key] ?: 0L
        val shouldRecord = d.action == DecisionAction.CLICK ||
            (d.action == DecisionAction.OBSERVE && now - lastRecord > 4000)
        if (shouldRecord) {
            lastRecordAt[key] = now
            ObservationLog.add(
                Observation(
                    at = now,
                    pkg = policyPkg,
                    appLabel = labelOf(policyPkg),
                    text = ref.text,
                    desc = ref.desc,
                    id = ref.id,
                    clickable = ref.clickable,
                    rule = d.rule,
                    score = d.score,
                    level = d.level,
                    kind = d.kind,
                    action = d.action,
                    reasons = d.reasons,
                ),
            )
            RunStats.onSkip(policyPkg, d.rule, d.level, d.kind, d.action, d.score)
        }

        if (d.action != DecisionAction.CLICK) {
            if (now - lastRejectLogAt > 2000) {
                lastRejectLogAt = now
                android.util.Log.i(
                    "SkipAd",
                    "未点击: ${d.level.label} 分数=${d.score} 类型=${d.kind} " +
                        "证据=$reason 策略=${currentPolicy.mode} 规则=${d.rule} " +
                        "动作=${d.action} ${d.reasons.lastOrNull().orEmpty()}",
                )
                RejectLog.add(
                    Reject(
                        at = now,
                        pkg = policyPkg,
                        appLabel = labelOf(policyPkg),
                        target = ref.text.ifEmpty { ref.desc }.ifEmpty { ref.id },
                        level = d.level,
                        kind = d.kind,
                        action = d.action,
                        rule = d.rule,
                        reason = d.reasons.lastOrNull().orEmpty(),
                    ),
                )
            }
            return false
        }

        // 二次验证：扫描 → 判定 → 真正下手之间可能隔了几十毫秒，
        // 倒计时刷新、页面跳转、弹窗自动消失都可能发生。
        // 只信扫描时那份快照，等于闭着眼睛按坐标。
        val fresh = Rect()
        // 二次验证要再向系统要一次窗口根节点，是实打实的主线程跨进程往返。
        // 单独计时，才知道「能不能省掉这一跳」值不值得讨论。
        val verifyAt = android.os.SystemClock.elapsedRealtime()
        val v = verifyBeforeClick(ref, node, fresh)
        val verifyMs = (android.os.SystemClock.elapsedRealtime() - verifyAt).toInt()
        scanVerifyMs += verifyMs
        val denied = v.deny
        if (denied == null && v.reanchored) {
            // 位置飘了但身份证据齐全：按新坐标点，并在日志里留下漂移量，方便下次判断闸门松紧。
            android.util.Log.i("SkipAd", "位置漂移 ${v.driftPx}px，按新坐标复核后继续: $key")
        }
        if (denied != null) {
            android.util.Log.i("SkipAd", "二次验证未通过（验证=${verifyMs}ms）: $denied")
            RejectLog.add(
                Reject(
                    at = now,
                    pkg = policyPkg,
                    appLabel = SkipPolicyStore.displayName(this, policyPkg),
                    target = label.ifEmpty { ref.id },
                    level = d.level,
                    kind = d.kind,
                    action = DecisionAction.SKIP,
                    rule = d.rule,
                    reason = "二次验证未通过：$denied",
                ),
            )
            return false
        }

        // 点 probe 在判定前就找好的那个节点（自己或 ≤3 层内的可点祖先），
        // 不再重新向上走一遍：同一棵树走两次，第二次还可能走到别的地方去。
        val target = probe.node
        // 祖先覆盖整屏时 performAction 等于白点：腾讯视频开屏的「跳过」是一行
        // 纯文字（clickable=false），上面挂着两层 [0,0][1080,2306] 的 FrameLayout。
        // 打在容器上 performAction 返回 true，广告却纹丝不动 —— 真机在树完整
        // （85 节点）的两次点击都判「无效」，就是这条路。改走坐标点击，让应用
        // 自己的触摸分发去判断落点；小控件仍然优先 performAction，最稳。
        val ancestorCoversScreen = probe.areaPct >= 50
        // 祖先覆盖整屏时，先在「跳过」节点自己身上试一次：有些广告把 click 监听
        // 挂在文字节点上，clickable=false 只是没声明，performAction 会沿父链分发。
        // 这条路比坐标点击更「正规」，不依赖触摸注入，MIUI 上也更稳。
        if (ancestorCoversScreen && node != null &&
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        ) {
            mark(
                key, base, ref.bounds.left, ref.bounds.top, now, d,
                verifyMs = verifyMs, viewId = deadKey,
            )
            return true
        }
        if (!ancestorCoversScreen && target != null && target.isClickable && target.isEnabled &&
            target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        ) {
            mark(
                key, base, ref.bounds.left, ref.bounds.top, now, d,
                verifyMs = verifyMs, viewId = deadKey,
            )
            return true
        }

        // 控件本身与可点击祖先都点不动时，退化成按坐标点一下。
        // 坐标用二次验证时重新读到的位置，不用扫描时的旧值。
        //
        // 两条注入通道：无障碍的 dispatchGesture，和 Shizuku（shell uid 的
        // InputManager）。腾讯视频这类开屏广告会拦前者 —— 真机对照实验里
        // dispatchGesture 返回 true 页面却不动，同时 `adb shell input tap`
        // 同一坐标能直接跳过。所以有 Shizuku 就先走它。
        if (now - lastGestureAt > 700 && fresh.width() > 20 && fresh.height() > 20) {
            val cx = fresh.exactCenterX()
            val cy = fresh.exactCenterY()
            lastGestureAt = now
            if (ShizukuInput.tap(cx, cy)) {
                android.util.Log.i("SkipAd", "坐标点击走 Shizuku 通道: $key ($cx,$cy)")
                mark(
                    key, base, ref.bounds.left, ref.bounds.top, now, d,
                    verifyMs = verifyMs, viewId = deadKey,
                )
                return true
            }
            if (gestureFallback) {
                val path = Path().apply { moveTo(cx, cy) }
                val gesture = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, 40))
                    .build()
                if (dispatchGesture(gesture, null, null)) {
                    mark(
                        key, base, ref.bounds.left, ref.bounds.top, now, d,
                        verifyMs = verifyMs, viewId = deadKey,
                    )
                    return true
                }
            }
        }
        return false
    }

    /**
     * 点击前的第二道验证：重新向系统要一次节点状态。
     *
     * 只认四件事都对得上——控件还在、还可见、位置没漂、文字没变、窗口还属于原应用。
     * 任何一条不过就放弃这次点击，并把原因记进诊断，而不是「先点了再说」。
     *
     * @return null 表示通过；否则返回中文原因。
     */
    /**
     * @param expectPkg 本次点击期望的前台包名。默认是广告策略包；
     *   安装拦截要传安装器包名，否则「前台已切到 xxx」会永远判失败。
     * @param installMode 安装拦截专用：跳过「像不像跳过按钮」与 DISABLED 策略检查。
     *   安装框里的「暂不安装 / 放弃安装」含 CTA 词「安装」，会被 [SkipEngine.isSafeTarget]
     *   整条挡掉；而 DISABLED 说的是当前 App 的广告策略，与系统安装框无关。
     */
    private fun verifyBeforeClick(
        ref: Ref,
        node: AccessibilityNodeInfo,
        fresh: Rect,
        expectPkg: String = policyPkg,
        installMode: Boolean = false,
        /** 附加动作：跳过「该应用不自动点击」这条策略检查，其余验证一步不少。 */
        extraMode: Boolean = false,
    ): Verify {
        if (!node.refresh()) return Verify("控件已消失", 0, false)
        if (!node.isVisibleToUser || !node.isEnabled) return Verify("控件已不可见", 0, false)
        node.getBoundsInScreen(fresh)
        val d = ref.bounds
        val driftPx = maxOf(
            kotlin.math.abs(fresh.left - d.left),
            kotlin.math.abs(fresh.top - d.top),
            kotlin.math.abs(fresh.right - d.right),
            kotlin.math.abs(fresh.bottom - d.bottom),
        )
        var reanchored = false
        if (driftPx > BOUNDS_DRIFT_PX) {
            // 飘了不等于换了东西：WebView 广告、入场动画、倒计时重排都会动（真机实测 18ms 就飘）。
            // 仍要放弃除非尺寸没变、也没跑到屏幕别处 —— 判据在 HitGeometry 里，可单测。
            val ok = HitGeometry.canReanchor(
                d.width(), d.height(), d.centerX(), d.centerY(),
                fresh.width(), fresh.height(), fresh.centerX(), fresh.centerY(),
                scanScreenW, scanScreenH,
            )
            if (!ok) return Verify("控件位置变了（漂移 ${driftPx}px）", driftPx, false)
            reanchored = true
        }
        val t = node.text?.toString()?.trim().orEmpty()
        if (t.replace(NUM, "") != ref.text.replace(NUM, "")) return Verify("控件文字变了", driftPx, false)
        // 附加动作的候选是规则直接认出来的（例如「查看原图」），不走广告那套 CTA 词表——
        // 词表里有「查看」，会把「查看原图 (4M)」误判成业务按钮。
        if (!installMode && !extraMode && !SkipEngine.isSafeTarget(t, node.contentDescription?.toString().orEmpty())) {
            return Verify("控件不再像跳过按钮", driftPx, false)
        }
        // 窗口归属再确认：用户可能已经从开屏页点进主页，这时按旧坐标点就是误触。
        // 先用窗口事件维护的 curPkg 比一次（零成本）；只有它没答案时才去取根节点
        // —— 取根是跨进程调用，真机实测 2~645ms，直接压在点击延迟上。
        val topKnown = curPkg
        if (!topKnown.isNullOrEmpty() && topKnown != expectPkg) {
            return Verify("前台已切到 $topKnown", driftPx, false)
        }
        val root = rootInActiveWindow ?: return Verify("当前窗口读不到", driftPx, false)
        try {
            val top = root.packageName?.toString().orEmpty()
            if (top.isNotEmpty() && top != expectPkg) return Verify("前台已切到 $top", driftPx, false)
        } finally {
            recycleNode(root)
        }
        if (!installMode && !extraMode && currentPolicy.mode == PolicyMode.DISABLED) {
            return Verify("该应用策略为不自动点击", driftPx, false)
        }
        return Verify(null, driftPx, reanchored)
    }

    /**
     * 二次验证结果。[deny] 为 null 表示放行；[driftPx] 是实测漂移像素（诊断用）；
     * [reanchored] 表示位置飘了但身份证据齐全，调用方应按 [Rect] 里的新坐标下手。
     */
    private class Verify(val deny: String?, val driftPx: Int, val reanchored: Boolean)

    private fun doBack(now: Long): Boolean {
        // 观察模式下连返回键都不按，只识别不执行。
        if (observe) {
            scanHitRule = "back:观察模式未执行"
            return false
        }
        if (now < cooldownUntil) return false
        if (now - lastBackAt < 800) return false
        if (sessionClicks >= MAX_SESSION_CLICKS) return false
        if (currentPolicy.mode == PolicyMode.DISABLED) return false
        if (!performGlobalAction(GLOBAL_ACTION_BACK)) return false
        lastBackAt = now
        lastClickAt = now
        // 不要写 lastClickKey：它是「本窗口上一次点的控件」，写成 "back" 之后
        // 闸门会认为「点过别的控件了」，同窗口后面的跳过按钮全部被挡掉。
        lastClickBase = ""
        sessionClicks++
        cooldownUntil = now + Weights.COOLDOWN_MS
        prefs.bumpSkip()
        RunStats.onSkip(
            policyPkg, "subscription:back", Confidence.HIGH,
            AdKind.SPLASH, DecisionAction.CLICK, Weights.HIGH_MIN,
        )
        return true
    }

    private fun mark(
        key: String, base: String, left: Int, top: Int, now: Long, d: Decision,
        ad: Boolean = true,
        verifyMs: Int = 0,
        viewId: String = "",
        extra: Boolean = false,
    ) {
        scanHitRule = d.rule
        if (!extra) {
            lastClickKey = key
            lastClickBase = base
            lastClickLeft = left
            lastClickTop = top
            lastClickAt = now
            sessionClicks++
            clickCounts[key] = (clickCounts[key] ?: 0) + 1
            // 规则冷却：点击成功后 2 秒内同窗口不再点；窗口变化会清零。
            cooldownUntil = now + Weights.COOLDOWN_MS
        }
        // 点过一次之后，本窗口余下的轮询不再是「新窗口会话」，
        // 否则 freshWindow 会一直为 true，把冷却判定在决策层抵消掉。
        windowFresh = false
        evidence.clear()
        // 「点到了」不等于「跳过了」：performAction 返回 true 只代表控件接受了动作，
        // 页面有没有变化完全是另一回事（有的应用把「跳过广告1」做成点了没反应的假标签）。
        // 所以这里只把复核排进队列 —— 统计、提示、记 id 全部挪到 confirmSkip()。
        if (ad) {
            armEffectCheck(d, viewId, verifyMs, now)
        }
        android.util.Log.i(
            "SkipAd",
            "点击已发出（待校验）${if (ad) "跳过" else "附加动作"}: $key 分数=${d.score} ${d.level.label} " +
                "规则=${d.rule} 耗时=${now - windowAt}ms 验证=${verifyMs}ms " +
                "距事件=${if (lastContentAt > 0) now - lastContentAt else -1}ms 冷却=2s",
        )
    }

    /** 把这次点击登记为「待复核」，[EFFECT_CHECK_MS] 后回来看看页面变没变。 */
    private fun armEffectCheck(d: Decision, viewId: String, verifyMs: Int, now: Long) {
        pendingDecision = d
        pendingPkg = policyPkg
        pendingAct = curAct
        pendingViewId = viewId
        pendingKey = lastClickKey
        pendingAt = now
        pendingWindowAt = windowAt
        pendingVerifyMs = verifyMs
        pendingGraceUsed = false
        handler.removeCallbacks(effectCheck)
        handler.postDelayed(effectCheck, EFFECT_CHECK_MS)
    }

    /**
     * 复核点击效果：控件还在、窗口没动 → 这次点击白点了。
     *
     * 判据全部来自「系统给的现在的状态」，不看我们自己的日志：
     *  1. 同一个 viewId 的控件是否还可见；
     *  2. 前台 Activity / 包名是否变了；
     *  3. 期间是否有新的窗口事件。
     */
    private fun verifyEffect() {
        val d = pendingDecision ?: return
        val viewId = pendingViewId
        val now = System.currentTimeMillis()

        var stillVisible: Boolean? = null
        // 只有真正的资源 id 才能查树：几何键是 "geom@l,t,r,b"，喂给 findByViewId 必然抛
        // 异常，异常被 getOrNull() 吞掉后变成「查不到 = 控件消失 = 跳过成功」，
        // 于是点了没反应也照样记一次跳过 —— 这正是之前统计虚高的来源之一。
        if (viewId.contains(":id/")) {
            val root = runCatching { rootInActiveWindow }.getOrNull()
            if (root != null) {
                val found = runCatching {
                    root.findAccessibilityNodeInfosByViewId(viewId)
                }.getOrNull()
                // 查树失败（异常）时保持 null：不确定就是不确定，不能当成「已经消失」。
                if (found != null) {
                    stillVisible = found.any { runCatching { it.isVisibleToUser }.getOrDefault(false) }
                    found.forEach { recycleNode(it) }
                }
            }
        }

        val changed = EffectVerdict.judge(
            stillVisible = stillVisible,
            actChanged = curAct != pendingAct,
            pkgChanged = curPkg != pendingPkg,
            windowAdvanced = windowAt > pendingWindowAt,
        )
        if (changed) {
            pendingDecision = null
            confirmSkip(d, viewId, now, pendingVerifyMs)
            return
        }
        if (!pendingGraceUsed) {
            pendingGraceUsed = true
            handler.postDelayed(effectCheck, EFFECT_GRACE_MS)
            return
        }

        // 两次复核都没变化：这次点击无效。
        // 不弹提示、不记统计、不占「每次会话两次点击」的额度。
        //
        // 这里曾经 DeadTargets.remember（TTL 六小时），真机上是个大坑：腾讯视频
        // 开屏的「跳过」文字 1.7 秒就渲染出来了，可点容器要等到 3.5 秒才 attach，
        // 树节点数从 6 一路涨到 86。在 1.7 秒那一下点下去必然无效，一拉黑，
        // 等树长全了同一个按钮也不再被考虑 —— 用户看到的就是「明明有跳过点不动」。
        // 真机曲线：1706ms 节点=6 点击 → 无效拉黑 → 3540ms 节点=86 再也不点。
        // 重试次数由 MAX_SAME_CLICKS=2 兜底，不会无限点同一个死按钮。
        pendingDecision = null
        sessionClicks = (sessionClicks - 1).coerceAtLeast(0)
        cooldownUntil = 0L
        android.util.Log.i(
            "SkipAd",
            "点击无效: $pendingKey 复核 ${EFFECT_CHECK_MS}+${EFFECT_GRACE_MS}ms 页面无变化，不拉黑待树长全再试",
        )
        RejectLog.add(
            Reject(
                at = now,
                pkg = pendingPkg ?: "",
                appLabel = labelOf(pendingPkg ?: ""),
                target = pendingKey.ifEmpty { viewId },
                level = d.level,
                kind = d.kind,
                action = DecisionAction.SKIP,
                rule = d.rule,
                reason = "点击无效：页面无变化（疑为假按钮）",
            ),
        )
        // 立刻补扫一次，让补位逻辑接上（这次会走 iconSiblingRef）。
        val pkg = pendingPkg ?: policyPkg
        handler.post {
            if (pkg.isNotEmpty()) scan(pkg, curAct, force = true)
        }
    }

    /** 复核确认页面真的变了，这才是「跳过成功」：统计、提示、记 id 都从这里发。 */
    private fun confirmSkip(d: Decision, viewId: String, now: Long, verifyMs: Int) {
        prefs.bumpSkip()
        showSkipToast(now)
        val pkg = pendingPkg ?: policyPkg
        // pendingKey 形如 geom|跳过||909,127：第 2 段是文字，第 4 段是左上角坐标。
        // 文字必须一起记：同一个 viewId 在别的页面可能是完全不同的控件（B 站的
        // :id/action1 既是开屏跳过、又是视频页点赞按钮），只记 id 等于给点赞发通行证。
        val parts = pendingKey.split("|")
        HitMemory.remember(pkg, viewId, parts.getOrNull(1))
        // 腾讯视频这类广告的跳过按钮没有 resource-id，"跳过"三个字是唯一稳定的特征。
        // 记下来，下次同包名直接按文字问系统要节点，省掉整棵树遍历。
        run {
            if (parts.size >= 4) {
                val xy = parts[3].split(",")
                val x = xy.getOrNull(0)?.toIntOrNull()
                val y = xy.getOrNull(1)?.toIntOrNull()
                if (x != null && y != null) {
                    HitMemory.rememberText(pkg, parts[1], x, y, scanScreenW, scanScreenH)
                }
            }
        }
        android.util.Log.i(
            "SkipAd",
            "跳过生效: $pendingKey 分数=${d.score} 规则=${d.rule} " +
                "复核=${now - pendingAt}ms 验证=${verifyMs}ms",
        )
    }

    /**
     * 在失效候选的同一个父容器里，找一个「没有文字、窄、可点」的图标当补位候选。
     *
     * 只用来救一种情况：文字候选点了没反应，而真正的跳过是紧挨着它的无字图标。
     * 找到的节点同样进 [scanNodes] 交给统一回收，判定也照走
     * classify + DecisionCore + verifyBeforeClick 三道闸，不额外放行。
     */
    private fun iconSiblingRef(ref: Ref): Ref? {
        val node = scanNodes.getOrNull(ref.nodeIndex) ?: return null
        val parent = runCatching { node.parent }.getOrNull() ?: return null
        val screen = Rect(0, 0, scanScreenW, scanScreenH)
        val maxW = (scanScreenW * SIBLING_MAX_WIDTH_RATIO).toInt()
        var picked: AccessibilityNodeInfo? = null
        try {
            for (i in 0 until parent.childCount) {
                val child = runCatching { parent.getChild(i) }.getOrNull() ?: continue
                val usable = runCatching {
                    child != node && child.isClickable && child.isVisibleToUser &&
                        child.text.isNullOrEmpty() && child.contentDescription.isNullOrEmpty() &&
                        !child.viewIdResourceName.isNullOrEmpty()
                }.getOrDefault(false)
                if (!usable) {
                    recycleNode(child)
                    continue
                }
                val r = Rect()
                runCatching { child.getBoundsInScreen(r) }
                val fits = r.width() in 1..maxW && r.height() > 0 &&
                    scanScreenW > 0 && Rect.intersects(r, screen)
                if (fits && picked == null) {
                    picked = child
                } else {
                    recycleNode(child)
                }
            }
            val hit = picked ?: return null
            // parent 本来就在 scanNodes 里（collect 每层都会登记），这里再回收会让
            // Ref.nodeIndex 指向已释放的句柄，后续 refresh()/performAction 直接抛异常。
            // 统一交给 finishScan 收尾；重复登记也一并避开，否则同一个句柄会被回收两次。
            if (scanNodes.none { it === hit }) scanNodes.add(hit)
            val idx = scanNodes.indexOfFirst { it === hit }
            return refOf(hit, if (idx >= 0) idx else scanNodes.size - 1, screen)
        } finally {
            // 故意什么都不做：见上面的说明，回收权归 finishScan。
        }
    }

    /** 跳过成功的轻提示：文案可自定义，800ms 内不重复弹，避免同窗口连点刷屏。 */
    private fun showSkipToast(now: Long) {
        if (!skipToast || observe || now - lastToastAt < TOAST_GAP_MS) return
        lastToastAt = now
        val text = toastText.ifBlank { DEFAULT_TOAST }
        handler.post {
            runCatching { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
        }
    }

    // ---------------- 规则热更新 ----------------

    /** 开关类配置每次事件同步一次，服务进程内不反复读 SharedPreferences。 */
    private fun syncFlags() {
        observe = prefs.observeMode
        fastPath = prefs.skipFastPath
        geoTap = prefs.skipGeoTap
        guessApps = prefs.guessApps
        ExtraRules.roundEnabled = prefs.roundCountdown
        extraTeen = prefs.teenPopup
        extraWechat = prefs.wechatOriginal
        extraSendOriginal = prefs.wechatSendOriginal
        extraInstall = prefs.blockInstall
        installTestMode = prefs.installTestMode
        gestureFallback = prefs.gestureFallback
        skipToast = prefs.skipToast
        toastText = prefs.skipToastText
    }

    private fun syncEngine() {
        // 列表滚动时每秒几十条无障碍事件，每条都比对一次订阅正文 + 自定义规则
        // （两个可能上 MB 的字符串）纯属浪费；配置变更是人手点的，1 秒粒度足够。
        val syncNow = System.currentTimeMillis()
        if (syncNow - lastSyncAt in 1..SYNC_GAP_MS) return
        lastSyncAt = syncNow
        SkipEngine.builtin = prefs.skipBuiltin
        syncFlags()
        val cache = prefs.skipSubCache
        val custom = prefs.customRules
        if (cache != lastCache || custom != lastCustom) {
            lastCache = cache
            lastCustom = custom
            loadRules(cache, custom)
        }
    }

    /** 后台解析规则，解析完成后 [SkipEngine] 会一次性换掉快照。 */
    private fun loadRules(cache: String, custom: String) {
        ruleRunner().execute {
            runCatching {
                SkipEngine.ensureLoaded(cache, custom)
                android.util.Log.i(
                    "SkipAd",
                    "规则已载入: 订阅组=${SkipEngine.groupCount()} 订阅规则=${SkipEngine.ruleCount()} " +
                        "自定义关键词=${SkipEngine.keywordCount()} 弹窗=${SkipEngine.popupCount()}",
                )
            }.onFailure { android.util.Log.w("SkipAd", "规则解析失败: ${it.message}") }
        }
    }

    /**
     * 问系统「谁是桌面」。比硬编码包名列表可靠，也顺手覆盖了各家 OEM 的桌面。
     * 解析失败时返回空表，退回静态名单，不影响任何功能。
     */
    private fun resolveHomePkgs(): List<String> = runCatching {
        val pm = packageManager
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_HOME)
        val all = pm.queryIntentActivities(intent, 0).mapNotNull { it.activityInfo?.packageName }
        val def = pm.resolveActivity(intent, 0)?.activityInfo?.packageName
        if (def != null) all + def else all
    }.getOrDefault(emptyList())

    override fun onInterrupt() {}

    override fun onDestroy() {
        destroyed = true
        // 截屏线程池与重入位一起复位：rebind 复用实例时要能重新开工。
        shotProbeBusy = false
        shotExec?.shutdownNow()
        shotExec = null
        stopPolling()
        ruleLoader.shutdownNow()
        // reconnectScan 也要撤：否则销毁后它还会触发一次 scan()，把线程池重新建起来，
        // 而那时候服务已经不再被系统持有，这条线程就成了没人回收的孤儿。
        handler.removeCallbacks(reconnectScan)
        handler.removeCallbacks(pendingScan)
        handler.removeCallbacks(pollTask)
        handler.removeCallbacks(beatTick)
        SkipAdState.onDisconnected(stateToken)
        // 授权还在、服务却断了 —— 多半是省电策略把服务冻住了。
        // 只提醒一次，不尝试后台重启（系统不允许），更不弹系统授权窗口。
        handler.removeCallbacks(launcherRetry)
        handler.removeCallbacks(effectCheck)
        handler.removeCallbacks(galleryRescan)
        handler.removeCallbacks(extraRescan)
        pendingDecision = null
        scanWorker.shutdownNow()
        ServiceRecovery.warnAccessibility(this)
        android.util.Log.i("SkipAd", "无障碍服务已断开")
        super.onDestroy()
    }

    private companion object {
        /** 文本层泛化匹配的时间窗：窗口切换后这段时间内才算「开屏」。 */
        const val SPLASH_TEXT_MS = 9000L

        /** 轮询持续时长。比文本层长一点，覆盖「广告图先出、跳过按钮后出」。 */
        const val SPLASH_POLL_MS = 12000L

        /** 常规主动轮询间隔。700ms 兼顾命中速度与耗电。 */
        const val POLL_MS = 700L

        /**
         * 开屏最初 3 秒的高频轮询。广告图先出、跳过按钮延迟渲染是常态，
         * 这段窗口内 120ms 一轮；3 秒后或成功命中后立刻回落到 [POLL_MS]，
         * 不增加常驻耗电。
         *
         * 带 FAST 后缀的四个值必须联动：scanGap 若大于轮询间隔，轮询扫描会被
         * 自己的节流吃掉；合并窗口与首轮延时则是叠加在命中之前的固定等待，
         * 只调其中一个几乎看不出提速。
         */
        const val POLL_FAST_MS = 120L
        const val POLL_FAST_WINDOW_MS = 3000L

        /**
         * 首次轮询延时。换窗口时已经做过一次 force 扫描，过渡帧拿不到按钮
         * 是预期内；这里只需等过渡动画过去，不必等满 420ms。万一早一轮扫到
         * 旧快照，点击前的二次验证还会复核，所以缩短它只多一两次空扫描，
         * 不会带来误点。
         */
        const val FIRST_POLL_DELAY_MS = 160L

        /**
         * 强制扫描撞上「已有一轮在跑」时，排队补扫的延时。
         *
         * 上一轮卡在跨进程取树里时（真机见过 3084ms 的槽位超时），新窗口的
         * force 扫描会被丢掉，只能等槽位自愈再被动扫到 —— 那时广告已经播了
         * 3.4 秒，点下去页面早就变了。这里只等一点点，让当前这轮收尾后立刻补上。
         */
        const val PENDING_SCAN_DELAY_MS = 80L

        /** 同一个窗口内总点击上限：一次首点 + 一次失败重试。 */
        const val MAX_SESSION_CLICKS = 2

        /** 同一个控件最多点几次（点完没跳走就说明没生效，再试一次即可）。 */
        const val MAX_SAME_CLICKS = 2

        /** 两次点击之间的最小间隔。 */
        const val CLICK_GAP_MS = 800L

        /** 点击之后隔多久回来复核「页面真的变了吗」。 */
        const val EFFECT_CHECK_MS = 600L

        /** 有的开屏是淡出动画，第一次复核控件还挂着就再等这么久。 */
        const val EFFECT_GRACE_MS = 800L

        /** 同容器补位候选（无文字图标）的最大宽度占屏比。 */
        const val SIBLING_MAX_WIDTH_RATIO = 0.45f

        /** 内容变化事件合并窗口：120ms 内的连续变化只遍历一次节点树。 */
        const val SCAN_MERGE_MS = 120L

        /** 开屏初期按钮刚渲染，首个事件立即扫描，不额外等待合并窗口。 */
        const val SCAN_MERGE_FAST_MS = 0L

        /** 开屏窗内容变化的合并上限：既保住首帧，也别每秒扫八次扫满整段开屏。 */
        const val SPLASH_MERGE_MAX_MS = 240L

    /**
     * 扫描槽位的兜底回收时间：取树卡在跨进程读上时（rootInActiveWindow 没有超时参数），
     * 槽位会一直处于占用状态，之后每次 scan() 都在闸门处返回 —— 整条跳过链路静默失效。
     * 两倍扫描预算还没回来就认为这一轮已经死了。
     */
    const val STALE_SCAN_MS = 800L

    /**
     * 单次 `getChild` 的容忍上限。
     *
     * 跨进程读节点没有超时参数，正常一次往返 1~3ms；真机见过整轮遍历 6611ms
     * 的情况（某个孩子卡死在 binder 上）。超过这个数就认为这一支已经不可信，
     * 放弃该层剩余兄弟，而不是把整轮拖到超时、再拿过期坐标去过期复核。
     */
    const val CHILD_READ_TIMEOUT_MS = 500L

    /**
     * 开屏窗内允许点击的最小节点数。
     *
     * 广告容器是渐进渲染的：文字节点先出、可点容器后 attach。真机（腾讯视频）
     * 在节点数只有 3~6 时就匹配到了「跳过」，那时候点下去可点祖先还没挂上，
     * performAction 返回 true 却什么也没发生。等到 40 以上，容器基本就绪。
     * 只在前 3 秒（[inFastWindow]）生效，过了就放行，避免小页面永远点不到。
     */
    const val MIN_CLICK_NODES = 40

    /** 配置同步的节流间隔：列表滚动时每秒几十条事件，没必要每条都比对两个大字符串。 */
    const val SYNC_GAP_MS = 1000L

        /** 几何猜测轮最多收几个候选（只收屏幕边缘带的小控件，宁少勿滥）。 */
        const val MAX_GEO_CANDS = 6

        /** 深挖广告文案的深度上限：WebView 虚拟节点实测到 19~20 层，常规遍历只到 12 层。 */
        const val DEEP_AD_DEPTH = 24

        /** 深挖时的节点与耗时上限，都比常规遍历更紧，别为一次猜测拖慢主流程。 */
        const val DEEP_AD_NODES = 400
        const val DEEP_AD_TIMEOUT_MS = 120L

        /**
         * 开屏窗之外（二次弹窗、页面内广告的关闭按钮）的合并上限。
         *
         * 这条路径以前只有被动轮询加 1 秒硬节流，一次真实反应要 0.7~1.7 秒，
         * 是整条链路里唯一还剩秒级延迟的地方。改成事件驱动 + 最多 300ms 合并。
         */
        const val POPUP_MERGE_MAX_MS = 300L

        /** 弹窗轮的扫描节流：原来是 1 秒硬节流，等于把反应时间直接兜死。 */
        const val POPUP_SCAN_GAP_MS = 350L

        /** 用户正在操作时的等待窗：只把这一轮往后挪，不丢弃。 */
        const val POPUP_BUSY_MS = 400L

        /**
         * 空转退避的上限：连续扫不到候选时，合并窗口最多拉长到这里。
         * 再长就会让「广告刚出现」的那一下明显变迟钝，不划算。
         */
        const val SCAN_MERGE_MAX_MS = 480L

        /** 桌面还盖着目标应用时，隔多久补扫一次。 */
        const val LAUNCHER_RETRY_DELAY_MS = 180L
        /** 两次补扫的最小间隔，防止在桌面上刷屏。 */
        const val LAUNCHER_RETRY_GAP_MS = 120L
        /** 一次过渡最多补几次。
         *
         * 3 次 × 180ms 只覆盖半秒多。真机实测：小米上 rootInActiveWindow 从桌面
         * 切到刚启动的应用要 9.5 秒才完成（`扫描 com.tencent.qqlive 开屏窗=9518ms`
         * 是那轮的第一条主扫日志），补扫额度在半秒内就烧光了，剩下整段开屏没人扫。
         * 60 次 × 180ms ≈ 10.8 秒，足够盖住一个完整开屏窗口。 */
        const val LAUNCHER_RETRY_MAX = 60

        /** 非强制扫描的最小间隔：开屏初期 60ms，其余保持 200ms。 */
        const val SCAN_GAP_MS = 200L
        const val SCAN_GAP_FAST_MS = 60L

        /** 单次遍历超时：超时即停，不让畸形界面拖住主线程。 */
        const val SCAN_TIMEOUT_MS = 120L

        /**
         * 附加动作开启时的遍历深度：图片预览页的「查看原图」常压在 12 层以外，
         * 用常规深度根本读不到，表现就是「开关开着却永远不点」。
         */
        const val EXTRA_COLLECT_DEPTH = 20

    /** 附加动作页面的取树时限：按钮压在最底部，120ms 会把它截断。 */
    const val EXTRA_SCAN_TIMEOUT_MS = 260L

    /**
     * 附加动作的跨窗口补扫上限：最多看几个非活动窗口。
     *
     * 弹窗通常只有一两屏百个节点，补扫又是跨进程读取，不能让它拖慢主链路。
     */
    const val EXTRA_OTHER_MAX = 6

    /** 单个非活动窗口最多收多少个节点。 */
    const val EXTRA_OTHER_NODES = 40

    /** 发图选择页几乎没有内容事件，附加动作得自己补扫两拍。 */
    const val EXTRA_RESCAN_MS = 300L

    /** 替用户勾过「原图」之后的安静期：这段时间里他手动取消，我们不勾回去。 */
    const val SEND_ORIGINAL_GAP_MS = 10_000L

        /** 遍历深度 / 候选数 / 访问总数上限。 */
        const val MAX_DEPTH = 12
        const val MAX_NODES = 300
        const val MAX_VISITED = 400

        /** 文本类匹配只认比这更窄的控件（跳过按钮都是小标签）。 */
        const val NARROW_RATIO = 0.45f

        /** 二次验证与点击判重共用的像素漂移上限：超过就认为页面已经变了，不点。 */
        const val BOUNDS_DRIFT_PX = ClickTarget.DRIFT_PX

        /**
         * 取树线程池。单线程是有意的：同一时刻只让一棵树在被读。
         * 做成函数是因为线程池可能被 onDestroy 关掉，之后要能重建。
         */
        fun newScanWorker(): java.util.concurrent.ExecutorService =
            java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "SkipScan") }

        /** 规则解析线程池；destroy 后可能被重新 bind，所以做成可重建的工厂。 */
        fun newRuleLoader(): java.util.concurrent.ExecutorService =
            java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "SkipRules") }

        /** 去掉数字后比较，倒计时文本才认得出是同一个按钮。 */
        val NUM = Regex("[0-9\\s]")

        /** 跳过提示的默认文案；用户没填或清空时用它（界面回显同一来源）。 */
        const val DEFAULT_TOAST = AppPrefs.DEFAULT_SKIP_TOAST

        /** 附加动作全树判定的最小间隔，避免每轮轮询都做一次匹配。 */
        const val EXTRA_SCAN_GAP_MS = 500L

        /** 附加动作两次点击的最小间隔（跨目标）。 */
        const val EXTRA_CLICK_GAP_MS = 800L

        /** 同一个附加目标（同 id、同文案、同位置）两次点击的最小间隔。 */
        const val EXTRA_SAME_GAP_MS = 1500L

        /** 用户刚触摸过就让一让：450ms 之后补扫，而不是把这一轮丢掉。 */
        const val EXTRA_BUSY_MS = 450L
        // 预览页打开后立刻补扫一次，再补一次兜住「按钮晚一点才画出来」。
        const val GALLERY_RESCAN_MS = 120L

        /** 附加动作提示（如「已查看原图」）的最小间隔，避免连点刷屏。 */
        const val EXTRA_TOAST_GAP_MS = 1500L

        /**
         * 截屏兜底的最小间隔。截一张 + 全屏扫描约几十毫秒，比读树贵得多，
         * 所以只比「附加动作扫描间隔」略长一点，避免同一个发图页反复截。
         */
        const val SHOT_PROBE_GAP_MS = 1200L

        /** 每个窗口最多替用户点几次附加动作，防跑飞。 */
        const val EXTRA_MAX_PER_WINDOW = 3

        /** 安装器窗口的扫描间隔。比附加动作略宽：安装弹窗只有一次有效时机。 */
        const val INSTALL_SCAN_GAP_MS = 600L

        /** 服务重连后补扫的延迟：给安装器窗口渲染留时间。 */
        const val RECONNECT_SCAN_DELAY_MS = 400L

        /** 存活探针间隔：只写一行日志，用来分辨「系统不派发事件」和「我们停摆」。 */
        const val BEAT_TICK_MS = 60_000L

        /** 超过这个时长没有任何无障碍事件，就认为事件链断了，探针开始告警。 */
        const val BEAT_SILENT_MS = 120_000L

        /**
         * 安装拦截的点击冷却。刻意短于广告的 800ms：安装弹窗大多在点完广告
         * 后立刻弹出来，用广告冷却会把这次拦截整个挡掉。
         */
        const val INSTALL_CLICK_GAP_MS = 300L

        /**
         * 系统安装器。这些包在 SKIP_PKGS 里（扫广告没意义），只有安装拦截
         * 开关打开时才单独放行，并且只跑 [ExtraRules.matchInstall] 一条判定。
         *
         * 覆盖主流 ROM 的安装器包名；不在表内的厂商安装器不会误伤，
         * 只是拦不到而已 —— 宁可漏拦，不要乱点。
         */
        val INSTALLER_PKGS = setOf(
            "com.android.packageinstaller",
            "com.miui.packageinstaller",
            "com.google.android.packageinstaller",
            "com.samsung.android.packageinstaller",
            "com.oppo.packageinstaller",
            "com.vivo.packageinstaller",
            "com.huawei.packageinstaller",
        )

        /** 跳过提示最短间隔，同窗口连续命中不刷屏。 */
        const val TOAST_GAP_MS = 800L

        /**
         * 桌面：从桌面启动 App 是最典型的开屏场景，必须算「新会话」。
         * 名单来自 [SystemPkgs]：静态兜底 + 运行时从 PackageManager 解析。
         */
        val LAUNCHER_PKGS = SystemPkgs.LAUNCHER

        /** 桌面 / 系统界面不可能有开屏广告，扫它们纯属浪费电。 */
        val SKIP_PKGS = LAUNCHER_PKGS + setOf(
            "com.android.systemui", "com.miui.securitycenter", "com.lbe.security.miui",
            "com.android.settings",
            "android", "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.packageinstaller", "com.miui.packageinstaller",
            // 输入法会以各种形式侵入当前页面，误判成「切了应用」只会白白扫描
            "com.sohu.inputmethod.sogou", "com.iflytek.inputmethod",
            "com.baidu.input", "com.tencent.qqpinyin", "com.google.android.inputmethod.latin",
            "com.miui.inputmethod", "com.iflytek.inputmethod.miui",
        )

        /**
         * 扫描前的统一过滤：静态系统包 + 系统搜索入口 + ROM 自己报的桌面。
         * 之前只看 [SKIP_PKGS]，于是 com.android.quicksearchbox 这类系统搜索
         * 被当成普通应用反复扫 —— v1.4.0 真机一轮 99 次扫描里它占 49 次。
         */
        fun isSkipPkg(p: String?): Boolean {
            if (p.isNullOrEmpty()) return true
            return SKIP_PKGS.contains(p) || SystemPkgs.isSkip(p)
        }

        /** 服务连上时登记系统回答的桌面包名。 */
        fun refreshLauncherPkgs(pkgs: Collection<String>) {
            SystemPkgs.registerHome(pkgs)
        }
    }
}

/**
 * 无障碍服务的进程内状态，供界面读取。
 *
 * 只读内存量，不落盘、不记录任何界面内容。进程被回收时全部归零，
 * 所以「最近事件时间」只代表本次进程生命周期内的事实，不会说谎。
 */
object SkipAdState {
    /** 当前存活的服务实例令牌；0 表示没有实例。 */
    @Volatile
    private var liveToken = 0

    /** 只在主线程递增，服务连接/销毁都在主线程回调。 */
    private var seq = 0

    @Volatile
    var lastEventAt: Long = 0L

    /** 返回本次连接的令牌，销毁时凭令牌认领，旧实例的 onDestroy 不会误清新实例。 */
    fun onConnected(): Int {
        val t = ++seq
        liveToken = t
        return t
    }

    fun onDisconnected(token: Int) {
        if (liveToken == token) liveToken = 0
        // 不清 lastEventAt：它是「最近一次收到界面事件」的诊断事实，供界面展示。
        // 但它绝不能再参与 connected 判定——否则服务销毁后 60 秒内 UI 仍显示
        // 「正在工作」（Health / DetailScreen / ExtraPages 三处消费方都被骗）。
    }

    /** 服务是否真的在跑：只认实例令牌，不再用「最近事件时间」猜。 */
    val connected: Boolean
        get() = liveToken != 0
}
