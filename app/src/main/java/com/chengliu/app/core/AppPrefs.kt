package com.chengliu.app.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/** 全部配置集中在一个 SharedPreferences 文件里，不建数据库、不落查询日志。 */
class AppPrefs(ctx: Context) {
    private val appCtx: Context = ctx.applicationContext
    private val sp: SharedPreferences =
        appCtx.getSharedPreferences("chengliu_prefs", Context.MODE_PRIVATE)
    private val selfPkg: String = appCtx.packageName

    var builtinEnabled: Boolean
        get() = sp.getBoolean(KEY_BUILTIN, true)
        set(v) = sp.edit().putBoolean(KEY_BUILTIN, v).apply()

    /** 内置规则强度：weak / medium / recommended / strong，四档都随 APK 一起装着。 */
    var ruleTier: String
        get() = sp.getString(KEY_RULE_TIER, "recommended") ?: "recommended"
        set(v) = sp.edit().putString(KEY_RULE_TIER, v).apply()

    var customBlocked: Set<String>
        get() = sp.getStringSet(KEY_BLOCKED, emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet(KEY_BLOCKED, v.toHashSet()).apply()

    var customAllowed: Set<String>
        get() = sp.getStringSet(KEY_ALLOWED, emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet(KEY_ALLOWED, v.toHashSet()).apply()

    var subscriptions: Set<String>
        get() = sp.getStringSet(KEY_SUBS, emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet(KEY_SUBS, v.toHashSet()).apply()

    /** 订阅正文缓存，仅存规则文本，不含任何查询记录。 */
    var subscriptionCache: String
        get() = sp.getString(KEY_SUB_CACHE, "") ?: ""
        set(v) = sp.edit().putString(KEY_SUB_CACHE, v).apply()

    /**
     * 每个订阅地址对应的正文。按来源分别保存，移除某个订阅时只丢那一条，
     * 不会把其余订阅已下载的规则一起冲掉（之前只存了合并后的文本，移除即失效）。
     */
    var subscriptionCacheMap: Map<String, String>
        get() {
            val raw = sp.getString(KEY_SUB_MAP, "") ?: ""
            if (raw.isEmpty()) return emptyMap()
            return runCatching {
                val o = JSONObject(raw)
                val m = LinkedHashMap<String, String>()
                o.keys().forEach { m[it] = o.getString(it) }
                m
            }.getOrDefault(emptyMap())
        }
        set(v) {
            val o = JSONObject()
            v.forEach { (k, value) -> o.put(k, value) }
            sp.edit().putString(KEY_SUB_MAP, o.toString()).apply()
        }

    /** 最近一次成功刷新订阅的时间；拦截记录里用来说明「这批规则是什么时候拿到的」。 */
    var subUpdatedAt: Long
        get() = sp.getLong(KEY_SUB_AT, 0L)
        set(v) = sp.edit().putLong(KEY_SUB_AT, v).apply()

    /** 自动检查更新（默认开），间隔 24 小时，不阻塞启动。 */
    var autoCheckUpdate: Boolean
        get() = sp.getBoolean(KEY_AUTO_CHECK, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO_CHECK, v).apply()

    /** 上次成功发起检查的时间；自动检查节流用，失败也记，避免无网反复请求。 */
    var lastUpdateCheckAt: Long
        get() = sp.getLong(KEY_LAST_CHECK, 0L)
        set(v) = sp.edit().putLong(KEY_LAST_CHECK, v).apply()

    /** 用户点「暂不更新」的版本号；自动检查不再提示该版本，手动检查仍会提示。 */
    var updateDismissedCode: Long
        get() = sp.getLong(KEY_UPDATE_DISMISSED, 0L)
        set(v) = sp.edit().putLong(KEY_UPDATE_DISMISSED, v).apply()

    /** 已发起安装但尚未在下次启动确认的目标版本；0 表示没有待确认更新。 */
    var pendingUpdateCode: Long
        get() = sp.getLong(KEY_PENDING_UPDATE, 0L)
        set(v) = sp.edit().putLong(KEY_PENDING_UPDATE, v).apply()

    /** 最近一次拿到的发布信息（供关于页展示更新日志/分享），不含完整域名。 */
    var releaseInfoCache: com.chengliu.app.update.ReleaseInfo?
        get() = sp.getString(KEY_RELEASE_CACHE, "")?.takeIf { it.isNotEmpty() }
            ?.let { com.chengliu.app.update.UpdateInfoParser.parse(it) }
        set(v) = sp.edit().putString(KEY_RELEASE_CACHE, v?.toJson().orEmpty()).apply()

    /** system = 系统探测；ip = 用户指定 IP；doh = 加密上游 */
    var upstreamMode: String
        // 默认走加密 DoH：即使日后关掉防泄露模式，也不会静默退回明文。
        get() = sp.getString(KEY_MODE, "doh") ?: "doh"
        set(v) = sp.edit().putString(KEY_MODE, v).apply()

    /** 开启后忽略上面的模式，一律走 DoH；连不上就失败，不回退明文。 */
    var leakGuard: Boolean
        get() = sp.getBoolean(KEY_LEAK, true)
        set(v) = sp.edit().putBoolean(KEY_LEAK, v).apply()

    /** 转发前剥掉 EDNS Client Subnet，避免把网段一起送给上游。 */
    var stripEcs: Boolean
        get() = sp.getBoolean(KEY_ECS, true)
        set(v) = sp.edit().putBoolean(KEY_ECS, v).apply()

    /** 把常见公共 DNS 地址纳入隧道，接管应用自带的明文查询。 */
    var blockBypass: Boolean
        get() = sp.getBoolean(KEY_BYPASS, true)
        set(v) = sp.edit().putBoolean(KEY_BYPASS, v).apply()

    /** 用户手写的接管目标原文：IPv4、网段、域名、规则地址，一行一条。 */
    var leakTargetsText: String
        get() = sp.getString(KEY_LEAK_TEXT, "") ?: ""
        set(v) = sp.edit().putString(KEY_LEAK_TEXT, v).apply()

    /** 上次解析出的可用路由。存下来是为了启动时不用重新联网。 */
    var leakTargetIps: Set<String>
        get() = sp.getStringSet(KEY_LEAK_IPS, emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet(KEY_LEAK_IPS, v.toHashSet()).apply()

    /** 上次更新的结果描述，显示在界面上。 */
    var leakTargetNote: String
        get() = sp.getString(KEY_LEAK_NOTE, "") ?: ""
        set(v) = sp.edit().putString(KEY_LEAK_NOTE, v).apply()

    var upstreamIp: String
        get() = sp.getString(KEY_IP, "") ?: ""
        set(v) = sp.edit().putString(KEY_IP, v.trim()).apply()

    var dohUrl: String
        get() = sp.getString(KEY_DOH, DEFAULT_DOH) ?: DEFAULT_DOH
        set(v) = sp.edit().putString(KEY_DOH, v.trim()).apply()

    /** 在内存里保留拦截归属（服务名 + 示例域名），用来解释「谁被拦了」。关掉即不记录。 */
    var blockLog: Boolean
        get() = sp.getBoolean(KEY_BLOCK_LOG, true)
        set(v) = sp.edit().putBoolean(KEY_BLOCK_LOG, v).apply()

    /** system = 跟随系统；light = 浅色；dark = 深色 */
    var themeMode: String
        get() = sp.getString(KEY_THEME, "system") ?: "system"
        set(v) = sp.edit().putString(KEY_THEME, v).apply()

    /** 是否启用自动跳过开屏广告（无障碍服务授权 + 此项同时为 true 才工作）。 */
    var skipAdEnabled: Boolean
        get() = sp.getBoolean("skip_ad_enabled", false)
        set(v) {
            sp.edit().putBoolean("skip_ad_enabled", v).apply()
            // 开关同时驱动前台保活：VPN 总开关关着时进程也要留在前台，
            // 否则省电策略一回收进程，系统侧的无障碍绑定就会掉线。
            if (v) SkipGuardService.ensure(appCtx) else SkipGuardService.stop(appCtx)
        }

    /** 内置通用跳过词是否参与匹配（跨应用兜底）。 */
    var skipBuiltin: Boolean
        get() = sp.getBoolean("skip_builtin", true)
        set(v) = sp.edit().putBoolean("skip_builtin", v).apply()

    /**
     * 跳过规则订阅地址（GKD 格式链接）。
     * 没存过就用内置的默认源 —— 装上就有规则，不用自己去 GitHub 找。
     */
    var skipSubs: Set<String>
        get() = if (sp.contains(KEY_SKIP_SUBS)) {
            sp.getStringSet(KEY_SKIP_SUBS, emptySet())?.toSet() ?: emptySet()
        } else {
            SkipSources.DEFAULT_SUBS.toSet()
        }
        set(v) = sp.edit().putStringSet(KEY_SKIP_SUBS, v.toHashSet()).apply()

    /** 订阅正文缓存（已下载的 JSON5 文本），由 SkipEngine 解析。 */
    var skipSubCache: String
        get() = sp.getString("skip_sub_cache", "") ?: ""
        set(v) = sp.edit().putString("skip_sub_cache", v).apply()

    /** 每个 GKD 订阅地址对应的 JSON5 正文，按来源分别保存，移除单条时只丢那条。 */
    var skipSubCacheMap: Map<String, String>
        get() {
            val raw = sp.getString("skip_sub_map", "") ?: ""
            if (raw.isEmpty()) return emptyMap()
            return runCatching {
                val o = JSONObject(raw)
                val m = LinkedHashMap<String, String>()
                o.keys().forEach { m[it] = o.getString(it) }
                m
            }.getOrDefault(emptyMap())
        }
        set(v) {
            val o = JSONObject()
            v.forEach { (k, value) -> o.put(k, value) }
            sp.edit().putString("skip_sub_map", o.toString()).apply()
        }

    /** 上次成功拉取订阅的时间戳，0 表示从未拉过。 */
    var skipSubAt: Long
        get() = sp.getLong(KEY_SKIP_SUB_AT, 0L)
        set(v) = sp.edit().putLong(KEY_SKIP_SUB_AT, v).apply()

    /** 允许每隔一天静默更新一次订阅。 */
    var skipAutoUpdate: Boolean
        get() = sp.getBoolean(KEY_SKIP_AUTO, true)
        set(v) = sp.edit().putBoolean(KEY_SKIP_AUTO, v).apply()

    /** 该不该自动更新：开关打开且距上次更新超过一天。 */
    fun skipAutoDue(now: Long = System.currentTimeMillis()): Boolean =
        skipAutoUpdate && now - skipSubAt > DAY_MS

    /**
     * 自定义规则文本（keywords / keywords_append / popup_rules）。
     * 旧版本存在 `ljt_rules` 下，这里做一次透明迁移，避免用户白填。
     */
    var customRules: String
        get() = sp.getString(KEY_CUSTOM_RULES, null)
            ?: sp.getString("ljt_rules", "")
            ?: ""
        set(v) = sp.edit().putString(KEY_CUSTOM_RULES, v).apply()

    /**
     * 应用级跳过策略：包名 -> PolicyMode 名称。
     * 只存用户显式改过的条目，预置表和类别推断由 SkipPolicyStore 负责。
     */
    var appPolicies: Map<String, String>
        get() {
            val raw = sp.getString(KEY_APP_POLICIES, "") ?: ""
            if (raw.isBlank()) return emptyMap()
            return runCatching {
                val o = JSONObject(raw)
                val m = LinkedHashMap<String, String>()
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = o.optString(k, "")
                    if (k.isNotBlank() && v.isNotBlank()) m[k] = v
                }
                m
            }.getOrDefault(emptyMap())
        }
        set(v) {
            val o = JSONObject()
            v.forEach { (k, mode) -> if (k.isNotBlank()) o.put(k, mode) }
            sp.edit().putString(KEY_APP_POLICIES, o.toString()).apply()
        }

    /** 摇一摇广告拦截：跳到浏览器 / 应用商店 / 电商落地页时自动返回。 */
    var shakeBlock: Boolean
        get() = sp.getBoolean("shake_block", true)
        set(v) = sp.edit().putBoolean("shake_block", v).apply()

    /**
     * 用户单独关掉「自动跳过」的包名。
     *
     * 和 PolicyMode.DISABLED 的区别：这里只是临时关掉，原来选的档位照旧保留，
     * 重新打开不用再挑一遍策略。
     */
    var appSkipOff: Set<String>
        get() = sp.getStringSet(KEY_APP_SKIP_OFF, emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet(KEY_APP_SKIP_OFF, v.toHashSet()).apply()

    /** 保护名单：无论策略是什么，一律不自动点击，也不做摇一摇回退。 */
    var protectedApps: Set<String>
        get() = sp.getStringSet(KEY_PROTECTED_APPS, emptySet())?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet(KEY_PROTECTED_APPS, v.toHashSet()).apply()

    /** 最近用过的应用（包名，最近在前，最多 8 个）。只在本机，用来做快捷入口。 */
    var recentApps: List<String>
        get() = (sp.getString(KEY_RECENT_APPS, "") ?: "")
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(RECENT_MAX)
        set(v) = sp.edit()
            .putString(KEY_RECENT_APPS, v.distinct().take(RECENT_MAX).joinToString("\n"))
            .apply()

    /** 记录一次前台切换。低频（只在窗口变化时），直接 apply 不阻塞。 */
    fun recordRecentApp(pkg: String) {
        if (pkg.isEmpty() || pkg == selfPkg) return
        val old = recentApps
        if (old.firstOrNull() == pkg) return
        recentApps = listOf(pkg) + old.filter { it != pkg }
    }

    // ---------------- 安全观察 / 自检 / 订阅安全 ----------------

    /**
     * 安全观察模式：只识别规则、只记录，绝不执行点击。
     * 默认关闭是为了不让升级用户的功能静默失效；界面顶部提供一键切换，
     * 建议先开观察模式确认命中详情，再切回自动执行。
     */
    var observeMode: Boolean
        get() = sp.getBoolean(KEY_OBSERVE, false)
        set(v) = sp.edit().putBoolean(KEY_OBSERVE, v).apply()

    /** 开机后恢复 VPN 过滤；仍受恢复预算约束，且未授权时绝不弹系统窗口。 */
    var bootRestore: Boolean
        get() = sp.getBoolean(KEY_BOOT_RESTORE, false)
        set(v) = sp.edit().putBoolean(KEY_BOOT_RESTORE, v).apply()

    /** 服务异常时允许发一条通知提醒；同一问题不会反复弹。 */
    var healthNotify: Boolean
        get() = sp.getBoolean(KEY_HEALTH_NOTIFY, true)
        set(v) = sp.edit().putBoolean(KEY_HEALTH_NOTIFY, v).apply()

    /** 订阅来源白名单：不在表里的地址必须经用户确认才能下载。 */
    var subWhitelist: Set<String>
        get() {
            // 首次访问时把当时的默认来源落成快照。若每次都拿「实时订阅集合」回退，
            // 用户新填的地址会立刻算进白名单，「未信任来源需确认」这道闸等于不存在。
            val persisted = sp.getStringSet(KEY_SUB_WHITELIST, null)
            if (persisted != null) return persisted.toSet()
            val seed = defaultSources().toHashSet()
            sp.edit().putStringSet(KEY_SUB_WHITELIST, seed).apply()
            return seed
        }
        set(v) = sp.edit().putStringSet(KEY_SUB_WHITELIST, v.toHashSet()).apply()

    /** 每个订阅来源最近一次「已确认可用」的正文，用于一键回滚。 */
    var subGoodMap: Map<String, String>
        get() = readMap(KEY_SUB_GOOD)
        set(v) = writeMap(KEY_SUB_GOOD, v)

    /** 来源 -> 指纹元数据（sha256 / 条数 / 时间），界面用来做来源标识。 */
    var subMeta: Map<String, String>
        get() = readMap(KEY_SUB_META)
        set(v) = writeMap(KEY_SUB_META, v)

    /** 最近一次订阅更新的失败原因，空串表示成功。 */
    var subError: String
        get() = sp.getString(KEY_SUB_ERROR, "") ?: ""
        set(v) = sp.edit().putString(KEY_SUB_ERROR, v).apply()

    /** 最近一次规则加载错误，空串表示成功。 */
    var ruleLoadError: String
        get() = sp.getString(KEY_RULE_ERROR, "") ?: ""
        set(v) = sp.edit().putString(KEY_RULE_ERROR, v).apply()

    /** 订阅更新是否自动应用；默认关：先看差异预览，用户确认后才替换。 */
    var subAutoApply: Boolean
        get() = sp.getBoolean(KEY_SUB_AUTO_APPLY, false)
        set(v) = sp.edit().putBoolean(KEY_SUB_AUTO_APPLY, v).apply()

    /** 最近一次联网时间（隐私审计页展示，不记录访问内容）。 */
    var lastNetworkAt: Long
        get() = sp.getLong(KEY_LAST_NETWORK, 0L)
        set(v) = sp.edit().putLong(KEY_LAST_NETWORK, v).apply()

    private fun defaultSources(): Set<String> =
        (subscriptions + skipSubs).toHashSet()

    private fun readMap(key: String): Map<String, String> {
        val raw = sp.getString(key, "") ?: ""
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val o = JSONObject(raw)
            val m = LinkedHashMap<String, String>()
            o.keys().forEach { k -> m[k] = o.optString(k, "") }
            m
        }.getOrDefault(emptyMap())
    }

    private fun writeMap(key: String, v: Map<String, String>) {
        val o = JSONObject()
        v.forEach { (k, value) -> if (k.isNotBlank()) o.put(k, value) }
        sp.edit().putString(key, o.toString()).apply()
    }

    // ---------------- 跳过广告 · 高级（全部默认不改变既有行为） ----------------

    /** 按上一轮命中的控件 id 直取节点（快路径）；关掉就回到完整遍历。 */
    /** 猜「无文字可点的小控件」是不是跳过按钮（自绘按钮的广告只能这么跳）。 */
    /**
     * 猜测总开关。真正决定「猜不猜」的是 [guessApps] 白名单：名单里的应用才猜，
     * 名单外的应用连候选都不收。这个开关只用来一键停掉全部猜测，
     * 所以默认开着也不影响「名单为空时不猜」的安全性。
     */
    var skipGeoTap: Boolean
        get() = sp.getBoolean(KEY_SKIP_GEO, true)
        set(v) = sp.edit().putBoolean(KEY_SKIP_GEO, v).apply()

    /** 允许「猜无文字跳过按钮」的应用白名单；名单外的应用一律不猜。 */
    var guessApps: Set<String>
        get() = (sp.getStringSet(KEY_GUESS_APPS, emptySet()) ?: emptySet()).toSet()
        set(v) = sp.edit().putStringSet(KEY_GUESS_APPS, v.toSet()).apply()

    fun addGuessApp(pkg: String) {
        val p = pkg.trim()
        if (p.isEmpty() || !p.contains('.')) return
        guessApps = guessApps + p
    }

    fun removeGuessApp(pkg: String) {
        guessApps = guessApps - pkg
    }

    var skipFastPath: Boolean
        get() = sp.getBoolean(KEY_SKIP_FAST, true)
        set(v) = sp.edit().putBoolean(KEY_SKIP_FAST, v).apply()

    /** 跳过成功时弹一条轻提示；文案由 [skipToastText] 决定。 */
    var skipToast: Boolean
        get() = sp.getBoolean(KEY_SKIP_TOAST, true)
        set(v) = sp.edit().putBoolean(KEY_SKIP_TOAST, v).apply()

    /** 跳过成功提示语。留空则回退到默认文案，长按状态卡可改。 */
    var skipToastText: String
        get() = sp.getString(KEY_SKIP_TOAST_TEXT, "") ?: ""
        set(v) = sp.edit().putString(KEY_SKIP_TOAST_TEXT, v.trim().take(40)).apply()

    /** 前台保活通知的标题，长按状态卡可改。 */
    var guardTitle: String
        get() = sp.getString(KEY_GUARD_TITLE, "") ?: ""
        set(v) = sp.edit().putString(KEY_GUARD_TITLE, v.trim().take(30)).apply()

    /** 前台保活通知的正文，长按状态卡可改。 */
    var guardText: String
        get() = sp.getString(KEY_GUARD_TEXT, "") ?: ""
        set(v) = sp.edit().putString(KEY_GUARD_TEXT, v.trim().take(60)).apply()

    /** 节点点不动时，允许按坐标补一次手势点击。关掉只走控件自身点击。 */
    var gestureFallback: Boolean
        get() = sp.getBoolean(KEY_GESTURE_FALLBACK, true)
        set(v) = sp.edit().putBoolean(KEY_GESTURE_FALLBACK, v).apply()

    /**
     * 记忆直点：同一应用上次在这里点中过跳过，下一次窗口事件一到就直接按
     * 记下的位置点，不等取树也不走识别。
     *
     * 省掉的是真机上 220~260ms 的整树遍历，代价是广告换模板时可能点空一次
     * （点空会被 600/800ms 的效果复核发现，随后退回完整扫描）。默认开，
     * 嫌它太激进可以在设置里单独关掉。
     */
    var memoryAccel: Boolean
        get() = sp.getBoolean(KEY_MEMORY_ACCEL, true)
        set(v) = sp.edit().putBoolean(KEY_MEMORY_ACCEL, v).apply()

    /** 识别开屏角落的圆形倒计时跳过按钮（只有数字、没有「跳过」二字的那种）。 */
    var roundCountdown: Boolean
        get() = sp.getBoolean(KEY_ROUND_COUNTDOWN, true)
        set(v) = sp.edit().putBoolean(KEY_ROUND_COUNTDOWN, v).apply()

    /** 自动关掉「青少年模式」提示弹窗。默认关：这会点非广告界面。 */
    var teenPopup: Boolean
        get() = sp.getBoolean(KEY_TEEN_POPUP, false)
        set(v) = sp.edit().putBoolean(KEY_TEEN_POPUP, v).apply()

    /** 微信图片预览页自动点「查看原图」。默认关：这会消耗流量。 */
    var wechatOriginal: Boolean
        get() = sp.getBoolean(KEY_WECHAT_ORIGINAL, false)
        set(v) = sp.edit().putBoolean(KEY_WECHAT_ORIGINAL, v).apply()

    /**
     * 发图选择页自动勾「原图」（原件发送，不压缩）。
     *
     * 默认开：这是用户主动要的「别再被压缩」，而且只动发图选择页上那颗
     * 带状态的复选框（已勾选就不动）。代价是发出的图更大、更费流量。
     */
    var wechatSendOriginal: Boolean
        get() = sp.getBoolean(KEY_WECHAT_SEND_ORIGINAL, true)
        set(v) = sp.edit().putBoolean(KEY_WECHAT_SEND_ORIGINAL, v).apply()

    /** 在最近任务列表里隐藏本应用卡片；不影响前台服务与无障碍授权。 */
    var hideFromRecents: Boolean
        get() = sp.getBoolean(KEY_HIDE_RECENTS, false)
        set(v) = sp.edit().putBoolean(KEY_HIDE_RECENTS, v).apply()

    /**
     * 拦截系统安装弹窗：自动点「取消」。
     * 默认关 —— 它会点非广告界面，而且用户自己正常装 App 时也会被拦下。
     */
    var blockInstall: Boolean
        get() = sp.getBoolean(KEY_BLOCK_INSTALL, false)
        set(v) = sp.edit().putBoolean(KEY_BLOCK_INSTALL, v).apply()

    /**
     * 安装拦截测试模式：不受「同一取消按钮最多点 2 次」的上限限制。
     * 默认关 —— 只给反复验证安装拦截用；实测完必须关掉，否则同一弹窗会被无限点。
     * 只在 [blockInstall] 打开时才有意义，不影响广告跳过与另外两条附加动作。
     */
    var installTestMode: Boolean
        get() = sp.getBoolean(KEY_INSTALL_TEST_MODE, false)
        set(v) = sp.edit().putBoolean(KEY_INSTALL_TEST_MODE, v).apply()

    // ---------------- 今日统计（跨天自动归零） ----------------

    var skipToday: Int
        get() = readStat(KEY_STAT_SKIP)
        private set(value) {
            writeStat(KEY_STAT_SKIP, value)
        }

    var shakeToday: Int
        get() = readStat(KEY_STAT_SHAKE)
        private set(value) {
            writeStat(KEY_STAT_SHAKE, value)
        }

    fun bumpSkip() {
        skipToday = skipToday + 1
    }

    fun bumpShake() {
        shakeToday = shakeToday + 1
    }

    /** 手动把今天的计数清零。 */
    fun resetSkipStats() {
        sp.edit()
            .putString(KEY_STAT_DATE, todayKey())
            .putInt(KEY_STAT_SKIP, 0)
            .putInt(KEY_STAT_SHAKE, 0)
            .apply()
    }

    private fun readStat(key: String): Int =
        if (sp.getString(KEY_STAT_DATE, "") == todayKey()) sp.getInt(key, 0) else 0

    private fun writeStat(key: String, v: Int) {
        val k = todayKey()
        val e = sp.edit()
        if (sp.getString(KEY_STAT_DATE, "") != k) {
            e.putString(KEY_STAT_DATE, k)
            e.putInt(KEY_STAT_SKIP, 0)
            e.putInt(KEY_STAT_SHAKE, 0)
        }
        e.putInt(key, v)
        e.apply()
    }

    private fun todayKey(): String =
        java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())

    companion object {
        const val DEFAULT_DOH = "https://dns.alidns.com/dns-query"
        /** 跳过成功提示的默认文案；用户留空时服务与界面都回退到这一条。 */
        const val DEFAULT_SKIP_TOAST = "已跳过广告"
        private const val KEY_BUILTIN = "builtin"
        private const val KEY_RULE_TIER = "rule_tier"
        private const val KEY_BLOCKED = "blocked"
        private const val KEY_ALLOWED = "allowed"
        private const val KEY_SUBS = "subs"
        private const val KEY_SUB_CACHE = "sub_cache"
        private const val KEY_SUB_MAP = "sub_map"
        private const val KEY_SUB_AT = "sub_at"
        private const val KEY_SKIP_SUBS = "skip_subs"
        private const val KEY_SKIP_SUB_AT = "skip_sub_at"
        private const val KEY_SKIP_AUTO = "skip_auto_update"
        private const val KEY_CUSTOM_RULES = "custom_rules"
        private const val KEY_APP_POLICIES = "app_skip_policies"
        private const val KEY_APP_SKIP_OFF = "app_skip_off"
        private const val KEY_PROTECTED_APPS = "app_protected"
        private const val KEY_RECENT_APPS = "app_recent"
        private const val RECENT_MAX = 8
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val KEY_AUTO_CHECK = "auto_check_update"
        private const val KEY_LAST_CHECK = "last_update_check"
        private const val KEY_UPDATE_DISMISSED = "update_dismissed_code"
        private const val KEY_PENDING_UPDATE = "pending_update_code"
        private const val KEY_RELEASE_CACHE = "release_info_cache"
        private const val KEY_MODE = "mode"
        private const val KEY_IP = "ip"
        private const val KEY_DOH = "doh"
        private const val KEY_THEME = "theme"
        private const val KEY_LEAK = "leak_guard"
        private const val KEY_ECS = "strip_ecs"
        private const val KEY_BYPASS = "block_bypass"
        private const val KEY_LEAK_TEXT = "leak_targets_text"
        private const val KEY_LEAK_IPS = "leak_targets_ips"
        private const val KEY_LEAK_NOTE = "leak_targets_note"
        private const val KEY_BLOCK_LOG = "block_log"
        private const val KEY_STAT_DATE = "stat_date"
        private const val KEY_STAT_SKIP = "stat_skip"
        private const val KEY_STAT_SHAKE = "stat_shake"
        private const val KEY_OBSERVE = "observe_mode"
        private const val KEY_BOOT_RESTORE = "boot_restore"
        private const val KEY_HEALTH_NOTIFY = "health_notify"
        private const val KEY_SUB_WHITELIST = "sub_whitelist"
        private const val KEY_SUB_GOOD = "sub_good_map"
        private const val KEY_SUB_META = "sub_meta"
        private const val KEY_SUB_ERROR = "sub_error"
        private const val KEY_RULE_ERROR = "rule_load_error"
        private const val KEY_SUB_AUTO_APPLY = "sub_auto_apply"
        private const val KEY_LAST_NETWORK = "last_network_at"
        private const val KEY_SKIP_FAST = "skip_fast_path"
        private const val KEY_SKIP_GEO = "skip_geo_tap"
        private const val KEY_GUESS_APPS = "guess_apps"
        private const val KEY_SKIP_TOAST = "skip_toast"
        private const val KEY_SKIP_TOAST_TEXT = "skip_toast_text"
        private const val KEY_GUARD_TITLE = "guard_title"
        private const val KEY_GUARD_TEXT = "guard_text"
        private const val KEY_GESTURE_FALLBACK = "gesture_fallback"
        private const val KEY_MEMORY_ACCEL = "memory_accel"
        private const val KEY_ROUND_COUNTDOWN = "round_countdown"
        private const val KEY_TEEN_POPUP = "teen_popup"
        private const val KEY_WECHAT_ORIGINAL = "wechat_original"
        private const val KEY_WECHAT_SEND_ORIGINAL = "wechat_send_original"
        private const val KEY_BLOCK_INSTALL = "block_install"
        private const val KEY_INSTALL_TEST_MODE = "install_test_mode"
        private const val KEY_HIDE_RECENTS = "hide_from_recents"
    }
}
