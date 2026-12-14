package com.chengliu.app.ui

import android.content.Context
import android.content.ContextWrapper
import com.chengliu.app.BuildConfig
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.chengliu.app.core.AppPrefs
import com.chengliu.app.core.BackupRestore
import com.chengliu.app.core.PolicyMode
import com.chengliu.app.core.RecentsVisibility
import com.chengliu.app.core.SkipAdState
import com.chengliu.app.core.SkipGuardService
import com.chengliu.app.core.SkipPolicyStore
import com.chengliu.app.core.BlockDigest
import com.chengliu.app.core.Recognition
import com.chengliu.app.core.BlockLog
import com.chengliu.app.core.SourceInfo
import com.chengliu.app.core.CapturePlan
import com.chengliu.app.core.DohEndpoints
import com.chengliu.app.core.DohWatch
import com.chengliu.app.core.LeakTargets
import com.chengliu.app.core.LocalVpnService
import com.chengliu.app.core.Counters
import com.chengliu.app.core.Privacy
import com.chengliu.app.core.PrivateDns
import com.chengliu.app.core.RuleParser
import com.chengliu.app.core.GuessTargets
import com.chengliu.app.core.SkipEngine
import com.chengliu.app.core.SkipSources
import com.chengliu.app.core.SubGuard
import com.chengliu.app.core.VpnState
import com.chengliu.app.core.normalizeDomain
import com.chengliu.app.data.BuiltinRules
import com.chengliu.app.data.RuleStore
import com.chengliu.app.data.RuleTier
import com.chengliu.app.data.ServiceCatalog
import com.chengliu.app.data.ServiceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * 每个功能入口对应一个独立详情页。所有状态仍写在同一个 SharedPreferences，
 * 不建数据库、不落任何查询记录。
 */
@Composable
fun DetailScreen(
    section: String,
    onBack: () -> Unit,
    onCheckUpdate: () -> Unit,
    onShareLink: () -> Unit = {},
    onCopyLink: () -> Unit = {},
    autoCheck: Boolean = true,
    onAutoCheckChange: (Boolean) -> Unit = {},
    onOpenSource: () -> Unit = {},
) {
    val ui = LocalUi.current
    val ctx = LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    val scope = rememberCoroutineScope()
    val item = navItem(section)

    var builtin by remember { mutableStateOf(prefs.builtinEnabled) }
    var tier by remember { mutableStateOf(RuleTier.of(prefs.ruleTier)) }
    var blocked by remember { mutableStateOf(prefs.customBlocked.sorted()) }
    var allowed by remember { mutableStateOf(prefs.customAllowed.sorted()) }
    var subs by remember { mutableStateOf(prefs.subscriptions.sorted()) }
    var mode by remember { mutableStateOf(prefs.upstreamMode) }
    var ip by remember { mutableStateOf(prefs.upstreamIp) }
    var doh by remember { mutableStateOf(prefs.dohUrl) }
    var subCount by remember { mutableIntStateOf(RuleParser.parse(prefs.subscriptionCache).size) }

    var leakGuard by remember { mutableStateOf(prefs.leakGuard) }
    var stripEcs by remember { mutableStateOf(prefs.stripEcs) }
    var blockBypass by remember { mutableStateOf(prefs.blockBypass) }
    var checks by remember { mutableStateOf<List<LeakCheck.Result>?>(null) }
    var checking by remember { mutableStateOf(false) }
    var leakText by remember { mutableStateOf(prefs.leakTargetsText) }
    var leakNote by remember { mutableStateOf(prefs.leakTargetNote) }
    var leakCount by remember { mutableIntStateOf(prefs.leakTargetIps.size) }
    var leakDraft by remember { mutableStateOf(prefs.leakTargetsText) }
    var showLeak by remember { mutableStateOf(false) }
    var leakSaving by remember { mutableStateOf(false) }
    var hitsVersion by remember { mutableIntStateOf(0) }
    val dohHits = remember(hitsVersion) { DohWatch.snapshot() }
    // 私人 DNS 状态只读，不需要监听；进页面时取一次就够（改系统设置要用户自己动手）
    val privateDnsState = remember(section) { PrivateDns.read(ctx) }
    // 与服务端用同一套算法算「现在到底接管了多少条」，免得界面与隧道对不上
    val capturePlan = remember(leakCount, privateDnsState) {
        CapturePlan.resolve(prefs.leakTargetIps, privateDnsState)
    }
    val captureCount = capturePlan.first.size
    val privateDnsDropped = capturePlan.second
    var blockLogOn by remember { mutableStateOf(prefs.blockLog) }
    val running by VpnState.running.collectAsState()
    val bypasses by Counters.bypass.collectAsState()
    val counts by Counters.today.collectAsState()

    var dialogKind by remember { mutableIntStateOf(-1) }
    var input by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var refreshing by remember { mutableStateOf(false) }

    fun notifyService() {
        // 服务可能没在跑：本地也刷一次来源，保证页面立刻显示刚改的这批规则
        SourceInfo.refresh(ctx, prefs)
        LocalVpnService.send(ctx, LocalVpnService.ACTION_RELOAD)
    }

    fun refresh() {
        if (refreshing) return
        if (subs.isEmpty()) {
            message = "还没有订阅地址，先添加一个"
            return
        }
        refreshing = true
        scope.launch {
            try {
            // 从已有的按源缓存出发：本次刷新成功的覆盖旧值，失败的（断网 / 源挂了）
            // 仍保留上次的规则，避免一次网络抖动把其它订阅一起冲掉。
            val map = prefs.subscriptionCacheMap.toMutableMap()
            var ok = 0
            var skipped = 0
            withContext(Dispatchers.IO) {
                for (u in subs) {
                    // 公开订阅不无条件信任：未列入白名单的来源直接跳过，
                    // 有阻断级异常（脚本片段、放行规则暴增、条数骤降）也不落盘。
                    if (!SubGuard.isTrusted(prefs, u)) {
                        skipped++
                        continue
                    }
                    var conn: HttpURLConnection? = null
                    try {
                        conn = URL(u).openConnection() as HttpURLConnection
                        conn.connectTimeout = 10000
                        conn.readTimeout = 15000
                        conn.requestMethod = "GET"
                        conn.instanceFollowRedirects = true
                        val code = conn.responseCode
                        if (code in 200..299) {
                            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                            if (body.isNotBlank()) {
                                val check = SubGuard.inspect(prefs, u, body, map[u].orEmpty())
                                if (check.blocked) {
                                    prefs.subError = "$u：" + check.issues
                                        .filter { it.blocking }.joinToString("；") { it.text }
                                    skipped++
                                } else {
                                    map[u] = body
                                    SubGuard.commit(ctx, u, body, check)
                                    ok++
                                }
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        conn?.disconnect()
                    }
                }
            }
            prefs.lastNetworkAt = System.currentTimeMillis()
            if (skipped == 0) prefs.subError = ""
            prefs.subscriptionCacheMap = map
            val merged = map.values.joinToString("\n")
            prefs.subscriptionCache = merged
            if (ok > 0) prefs.subUpdatedAt = System.currentTimeMillis()
            subCount = RuleParser.parse(merged).size
            message = "更新完成：$ok/${subs.size} 个来源，共 $subCount 条规则" +
                if (skipped > 0) "；$skipped 个来源未信任或有异常，已跳过（见「订阅安全」）" else ""
            notifyService()
            } finally {
                // 解析抛异常时也要放掉「更新中…」，否则按钮永远卡在那个状态。
                refreshing = false
            }
        }
    }

    // 老版本只存了合并后的文本。进入订阅页时发现「有缓存却没按源记录」就补刷一次，
    // 这样「移除单条」才能正确只丢那一条，而不是把所有规则一起清掉。
    LaunchedEffect(section) {
        if (section == "subs" && subs.isNotEmpty() &&
            prefs.subscriptionCacheMap.isEmpty() && prefs.subscriptionCache.isNotBlank()
        ) {
            refresh()
        }
    }

    // 操作结果提示别一直挂在页面顶部；切页时外层 key(section) 会重建组合清掉。
    LaunchedEffect(message) {
        if (message.isNotBlank()) {
            delay(8000L)
            message = ""
        }
    }

    if (dialogKind >= 0) {
        val title = when (dialogKind) {
            0 -> "添加拦截域名"
            1 -> "添加放行域名"
            else -> "添加订阅地址"
        }
        AlertDialog(
            onDismissRequest = { dialogKind = -1 },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = { Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium) },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (dialogKind == 2) "https:// 开头的规则地址" else "例如 ads.example.com") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = input.trim()
                    if (v.isNotEmpty()) {
                        if (dialogKind == 2) {
                            // Manifest 已禁用明文流量，http:// 一定拉不到内容；
                            // 界面不该先收下再让用户在「更新完成：0 条」里猜原因。
                            if (v.startsWith("https://")) {
                                subs = (subs + v).distinct().sorted()
                                prefs.subscriptions = subs.toSet()
                                message = "订阅地址已添加，点「立即更新」生效"
                            } else {
                                message = "本应用禁用明文 HTTP，订阅地址需要以 https:// 开头"
                            }
                        } else {
                            val d = normalizeDomain(v)
                            if (d == null) {
                                message = "这不像一个域名，请检查"
                            } else if (dialogKind == 0) {
                                blocked = (blocked + d).distinct().sorted()
                                prefs.customBlocked = blocked.toSet()
                                notifyService()
                            } else {
                                allowed = (allowed + d).distinct().sorted()
                                prefs.customAllowed = allowed.toSet()
                                notifyService()
                            }
                        }
                    }
                    input = ""
                    dialogKind = -1
                }) { Text("添加", color = ui.accent) }
            },
            dismissButton = {
                TextButton(onClick = { dialogKind = -1 }) { Text("取消", color = ui.sub) }
            },
        )
    }

    if (showLeak) {
        AlertDialog(
            onDismissRequest = { if (!leakSaving) showLeak = false },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = { Text("自定义接管目标", fontSize = 16.sp, fontWeight = FontWeight.Medium) },
            text = {
                Column {
                    OutlinedTextField(
                        value = leakDraft,
                        onValueChange = { leakDraft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        label = { Text("IP / 网段 / 域名 / 规则地址", fontSize = 12.sp) },
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Note(LeakTargets.formatHint())
                    if (leakSaving) {
                        Spacer(Modifier.height(8.dp))
                        Note("正在拉取并解析，可能需要几秒…", ui.warn)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !leakSaving,
                    onClick = {
                        leakSaving = true
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { LeakTargets.refresh(leakDraft) }
                            prefs.leakTargetsText = leakDraft
                            prefs.leakTargetIps = r.ips.toSet()
                            prefs.leakTargetNote = r.note
                            leakText = leakDraft
                            leakNote = r.note
                            leakCount = r.ips.size
                            leakSaving = false
                            showLeak = false
                            message = r.note
                            LocalVpnService.send(ctx, LocalVpnService.ACTION_RESTART)
                        }
                    },
                ) { Text("保存并生效", color = ui.accent) }
            },
            dismissButton = {
                TextButton(enabled = !leakSaving, onClick = { showLeak = false }) {
                    Text("取消", color = ui.sub)
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ui.bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp),
    ) {
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .clickable(role = Role.Button, onClickLabel = "返回") { onBack() }
                    .semantics { contentDescription = "返回" },
                contentAlignment = Alignment.Center,
            ) {
                GlyphIcon(Glyph.BACK, ui.text, Modifier.size(21.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(item.label, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = ui.text)
        }
        Text(
            item.caption,
            fontSize = 12.sp,
            color = ui.sub,
            modifier = Modifier.padding(start = 50.dp, top = 2.dp),
        )
        Spacer(Modifier.height(22.dp))

        if (message.isNotEmpty()) {
            Hint(message, toneOf(message))
            Spacer(Modifier.height(12.dp))
        }

        when (section) {
            "blocklog" -> BlockLogPage(
                totalBlocked = counts.second,
                enabled = blockLogOn,
                onToggle = {
                    blockLogOn = it
                    prefs.blockLog = it
                    BlockLog.enabled = it
                    if (!it) BlockLog.clear()
                },
                onReset = {
                    Counters.clear()
                    BlockLog.clear()
                    message = "今日统计与本次运行的明细已清零"
                },
            )

            "rules" -> RulesPage(
                builtin = builtin,
                tier = tier,
                customCount = blocked.size,
                subCount = subCount,
                running = running,
                onBuiltinChange = {
                    builtin = it
                    prefs.builtinEnabled = it
                    notifyService()
                },
                onTierChange = {
                    tier = it
                    prefs.ruleTier = it.key
                    notifyService()
                },
            )

            "upstream" -> UpstreamPage(mode, ip, doh, ui, leakGuard,
                onModeChange = { mode = it; prefs.upstreamMode = it },
                onIpChange = { ip = it; prefs.upstreamIp = it },
                onDohChange = { doh = it; prefs.dohUrl = it },
            )

            "shield" -> ShieldPage(
                leakGuard = leakGuard,
                stripEcs = stripEcs,
                blockBypass = blockBypass,
                mode = mode,
                doh = doh,
                running = running,
                bypasses = bypasses,
                checks = checks,
                checking = checking,
                onLeakGuard = {
                    leakGuard = it
                    prefs.leakGuard = it
                    // 打开防泄露就等于选加密上游，否则开关名不副实
                    if (it && mode != "doh") {
                        mode = "doh"
                        prefs.upstreamMode = "doh"
                    }
                    notifyService()
                },
                onStripEcs = {
                    stripEcs = it
                    prefs.stripEcs = it
                },
                onBlockBypass = {
                    blockBypass = it
                    prefs.blockBypass = it
                    // 路由集合变了，只能重建隧道才生效
                    LocalVpnService.send(ctx, LocalVpnService.ACTION_RESTART)
                },
                onCheck = {
                    checking = true
                    checks = emptyList()
                    scope.launch {
                        checks = LeakCheck.run(ctx, prefs)
                        checking = false
                    }
                },
                onOpenPrivateDns = { openPrivateDns(ctx) },
                leakCount = leakCount,
                leakNote = leakNote,
                leakSaving = leakSaving,
                onEditTargets = {
                    leakDraft = leakText
                    showLeak = true
                },
                captureCount = captureCount,
                privateDns = privateDnsState,
                privateDnsDropped = privateDnsDropped,
                dohHits = dohHits,
                onCapture = { host ->
                    scope.launch {
                        val before = prefs.leakTargetIps
                        val ips = withContext(Dispatchers.IO) {
                            LeakTargets.captureHosts(before, listOf(host))
                        }
                        if (ips.size == before.size) {
                            // 域名解析不出地址（NXDOMAIN、或只有 IPv6 而本机没有 v6）时说清楚，
                            // 不要报一个「已接管（共 0 个地址）」让用户以为生效了
                            message = "没解析到 $host 的新地址，没有加入接管列表。可以稍后重试，或手动填它的 IP。"
                        } else {
                            prefs.leakTargetIps = ips.toSet()
                            val note = "已接管 $host（新增 ${ips.size - before.size} 个地址）"
                            prefs.leakTargetNote = note
                            // 同步写回编辑框，用户下次打开能看到这一条，也方便自己删
                            leakText = if (leakText.isBlank()) host else "${leakText.trimEnd()}\n$host"
                            prefs.leakTargetsText = leakText
                            leakNote = note
                            leakCount = ips.size
                            DohWatch.forget(host)
                            hitsVersion++
                            message = "$note。它的 443/853 会被丢弃：应用要么退回系统 DNS（被正常过滤），要么直接解析失败。"
                            LocalVpnService.send(ctx, LocalVpnService.ACTION_RESTART)
                        }
                    }
                },
                onForgetHits = {
                    DohWatch.clear()
                    hitsVersion++
                },
            )

            "blocked" -> ListPage(
                entries = blocked,
                empty = "还没有手动拦截的域名。误拦以外的广告域名，建议用订阅批量导入。",
                addLabel = "＋ 添加拦截域名",
                onAdd = { input = ""; dialogKind = 0 },
                onRemove = { d ->
                    blocked = blocked - d
                    prefs.customBlocked = blocked.toSet()
                    notifyService()
                },
            )

            "allowed" -> ListPage(
                entries = allowed,
                empty = "还没有自己添加的放行域名。某个站点被误拦时，把它的域名加到这里。内置另有 ${BuiltinRules.ALLOWED.size} 条防误拦放行，在「过滤规则」页可见，不在此列表、也不能删。",
                addLabel = "＋ 添加放行域名",
                onAdd = { input = ""; dialogKind = 1 },
                onRemove = { d ->
                    allowed = allowed - d
                    prefs.customAllowed = allowed.toSet()
                    notifyService()
                },
            )

            "subs" -> SubsPage(
                entries = subs,
                subCount = subCount,
                refreshing = refreshing,
                onAdd = { input = ""; dialogKind = 2 },
                onRefresh = { refresh() },
                onRemove = { u ->
                    subs = subs - u
                    prefs.subscriptions = subs.toSet()
                    // 只丢这一条源的缓存，其余订阅的规则照常生效
                    val map = prefs.subscriptionCacheMap.toMutableMap()
                    map.remove(u)
                    prefs.subscriptionCacheMap = map
                    val merged = map.values.joinToString("\n")
                    prefs.subscriptionCache = merged
                    subCount = RuleParser.parse(merged).size
                    notifyService()
                },
            )

            "about" -> AboutPage(
                onClear = {
                    Counters.clear()
                    message = "今日计数已清空"
                },
                onCheckUpdate = onCheckUpdate,
                onShareLink = onShareLink,
                onCopyLink = onCopyLink,
                autoCheck = autoCheck,
                onAutoCheckChange = onAutoCheckChange,
                onOpenSource = onOpenSource,
                releaseInfo = remember(prefs.releaseInfoCache) {
                    com.chengliu.app.update.UpdateManager.cached(prefs)
                },
            )

            "skipad" -> SkipAdPage(ctx = ctx, prefs = prefs, scope = scope)
            "apprules" -> AppRulesPage()

            "overview" -> OverviewPage()
            "health" -> HealthPage()
            "observe" -> ObservePage()
            "privacy" -> PrivacyPage()
            "subguard" -> SubGuardPage()
        }

        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun BlockLogPage(
    totalBlocked: Long,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onReset: () -> Unit,
) {
    val ui = LocalUi.current
    val hits by BlockLog.hits.collectAsState()
    val summary by BlockLog.summary.collectAsState()
    var query by remember { mutableStateOf("") }
    var kindFilter by remember { mutableStateOf<ServiceKind?>(null) }
    var recogFilter by remember { mutableStateOf<Recognition?>(null) }
    var expandedKey by remember { mutableStateOf("") }
    // 过滤与排序都走 BlockDigest，页面不自己算一遍，免得和统计口径对不上
    val ranked = remember(hits, query, kindFilter, recogFilter) {
        BlockDigest.search(hits, query, kindFilter)
            .filter { recogFilter == null || it.recognition == recogFilter }
            .sortedByDescending { it.count }
    }
    val shown = ranked.take(BlockLog.MAX_SHOWN)
    val kindCounts = summary.byKind
    val filtering = query.isNotBlank() || kindFilter != null || recogFilter != null

    Card {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(fmt(totalBlocked), fontSize = 32.sp, fontWeight = FontWeight.Bold, color = ui.text)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.padding(bottom = 4.dp)) {
                Text("次拦截", fontSize = 12.sp, color = ui.sub)
                Text("今天", fontSize = 10.sp, color = ui.sub)
            }
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 4.dp)) {
                Text("${summary.services} 个服务", fontSize = 13.sp, fontWeight = FontWeight.Medium, color = ui.text)
                Text(
                    if (hits.isEmpty()) "等待拦截" else "${summary.domains} 个域名",
                    fontSize = 10.sp,
                    color = ui.sub,
                )
            }
        }

        if (kindCounts.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp)),
            ) {
                kindCounts.forEach { (kind, n) ->
                    Box(
                        Modifier
                            .weight(n.toFloat())
                            .fillMaxHeight()
                            .background(kindTint(kind)),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            // 固定两列，不再把所有分类塞进一条 Row：类别一多，最后一项分到的
            // 宽度会趋近于 0，Text 按极窄宽度换行成十几行，整张卡被撑出大块空白。
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                kindCounts.chunked(2).forEach { group ->
                    Row(Modifier.fillMaxWidth()) {
                        group.forEach { (kind, n) ->
                            Row(
                                Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(kindTint(kind)))
                                Spacer(Modifier.width(5.dp))
                                // n 是该分类的拦截次数（sumOf count），不是服务数；写清「次」避免被读成个数
                                Text(
                                    "${kind.label} ${fmt(n)} 次",
                                    fontSize = 10.sp,
                                    color = ui.sub,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Spacer(Modifier.height(10.dp))
            Text(
                if (enabled) "还没有新的拦截。明细只从本次运行开始算，左边是今天的总次数；有 App 想连广告或统计服务时，这里会写清它是谁、想干什么、以及是哪份名单把它拦下的。"
                else "拦截明细已关闭，只统计总次数。需要看原因就重新打开下面那个开关。",
                fontSize = 12.sp,
                color = ui.sub,
                lineHeight = 18.sp,
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            ConfirmTextLink(
                text = "清零今日统计",
                confirmTitle = "清零今日统计",
                confirmBody = "只重置今日的统计数字，配置与名单不受影响。",
                confirmText = "确定清零",
                onClickLabel = "清零今日统计",
                onConfirm = onReset,
            )
        }
    }

    if (hits.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("搜域名、服务名或归属") },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    TextButton(onClick = { query = "" }) { Text("清除") }
                }
            },
        )
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val chips = listOf<ServiceKind?>(null) + summary.byKind.map { it.first }
            chips.forEach { kind ->
                val on = kindFilter == kind
                val label = if (kind == null) "全部 ${fmt(summary.total)}" else {
                    val n = summary.byKind.firstOrNull { it.first == kind }?.second ?: 0L
                    "${kind.label} ${fmt(n)}"
                }
                Text(
                    label,
                    fontSize = 11.sp,
                    color = if (on) ui.onAccent else ui.sub,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (on) ui.accent else ui.line)
                        .clickable { kindFilter = if (on) null else kind }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("识别度", fontSize = 10.sp, color = ui.sub, modifier = Modifier.padding(start = 4.dp))
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val chips = listOf<Recognition?>(null) + Recognition.values().toList()
            chips.forEach { recog ->
                val on = recogFilter == recog
                val label = if (recog == null) "全部" else {
                    val n = summary.byRecognition.firstOrNull { it.first == recog }?.second ?: 0L
                    "${recog.label} ${fmt(n)}"
                }
                Text(
                    label,
                    fontSize = 11.sp,
                    color = if (on) ui.onAccent else ui.sub,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (on) ui.accent else ui.line)
                        .clickable { recogFilter = if (on) null else recog }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
        if (BlockLog.capped) {
            Spacer(Modifier.height(6.dp))
            Note("域名记录已达到上限，更早的域名被丢弃；次数统计不受影响。", ui.warn)
        }
    }

    if (shown.isNotEmpty()) {
        Spacer(Modifier.height(14.dp))
        Text(
            if (filtering) "匹配 ${ranked.size} 个服务 · 按次数排序"
            else "按次数排序 · 点开无需展开，原因直接写在下面",
            fontSize = 10.sp,
            color = ui.sub,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
        )
        shown.forEachIndexed { index, hit ->
            if (index > 0) Spacer(Modifier.height(10.dp))
            ServiceCard(
                hit = hit,
                expanded = expandedKey == hit.key,
                onToggleDomains = { expandedKey = if (expandedKey == hit.key) "" else hit.key },
            )
        }
        if (ranked.size > shown.size) {
            Spacer(Modifier.height(10.dp))
            Note("还有 ${ranked.size - shown.size} 个服务没显示，用上面的搜索或分类缩小范围。")
        }
    } else if (filtering && hits.isNotEmpty()) {
        Spacer(Modifier.height(14.dp))
        Note("没有匹配「${query.ifBlank { kindFilter?.label ?: "" }}」的服务。换个关键字，或点「全部」看回完整列表。")
    }

    Spacer(Modifier.height(14.dp))
    Card {
        SectionLabel("这份记录怎么存的")
        Note(
            "只放在内存里：不写磁盘、不上传、不留时间线。退出应用或停止过滤就清空，" +
                "最多保留 ${BlockLog.LIMIT} 个服务、每个服务最多 ${BlockLog.PER_SERVICE_DOMAINS} 个域名，" +
                "全部合计 ${BlockLog.DOMAIN_TOTAL_LIMIT} 个上限。",
        )
        Spacer(Modifier.height(4.dp))
        ToggleLine(
            "记录拦截明细",
            "关掉后不再判断「谁被拦了」，只保留总次数，列表立刻清空。",
            enabled,
            onToggle,
        )
        DestructiveButton(
            "清空这份记录",
            "要清空拦截记录吗",
            "只清掉这份列表，不影响规则、统计与放行名单。清空后无法恢复。",
            Modifier.fillMaxWidth(),
            onCard = true,
        ) { BlockLog.clear() }
        Spacer(Modifier.height(8.dp))
        Note("归属说明共 ${ServiceCatalog.size() + ServiceCatalog.generatedSize()} 条：人工核实 ${ServiceCatalog.size()} 个域名后缀（依据见卡片的「资料依据」），另有 ${ServiceCatalog.generatedSize()} 条来自厂商域名族与 anti-AD 上游争议清单，随规则版本 ${ServiceCatalog.ruleSourceLabel()} 生成。查不到归属的只按名称与形态说明，明确标注「推断、未核实」，不编造公司名；识别全在本地，不联网、不上传查询过的域名。")
        Spacer(Modifier.height(4.dp))
        Note("当前生效的规则：${SourceInfo.summary()}。切换档位、开关内置规则或刷新订阅后，这里与之后新拦下的记录会立即同步；已有卡片保留命中当时的那份名单，不会改口说成一份当时没生效的来源。")
    }
}

@Composable
private fun ServiceCard(
    hit: com.chengliu.app.core.BlockHit,
    expanded: Boolean = false,
    onToggleDomains: () -> Unit = {},
) {
    val ui = LocalUi.current
    val tint = kindTint(hit.kind)
    Card {
        Row {
            ServiceBadge(hit.name, hit.kind, 38)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        hit.name,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = ui.text,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("${hit.count} 次", fontSize = 12.sp, color = ui.sub)
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    "${hit.owner} · ${hit.kind.label} · ${hit.recognition.label}",
                    fontSize = 10.sp,
                    color = ui.sub,
                    maxLines = 1,
                )

                Spacer(Modifier.height(9.dp))
                LabeledLine("它做什么", hit.what, ui.text.copy(alpha = 0.9f))
                Spacer(Modifier.height(7.dp))
                LabeledLine("命中时来自", hit.origin, ui.sub.copy(alpha = 0.9f))
                if (hit.rule.isNotEmpty()) {
                    Spacer(Modifier.height(7.dp))
                    LabeledLine("命中规则", hit.rule, ui.sub.copy(alpha = 0.9f))
                }
                Spacer(Modifier.height(7.dp))
                LabeledLine("资料依据", hit.evidence, ui.sub.copy(alpha = 0.9f))
                Spacer(Modifier.height(7.dp))
                Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
                    Box(
                        Modifier
                            .width(2.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(1.dp))
                            .background(tint),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "为什么拦：${hit.why}",
                        fontSize = 11.sp,
                        color = ui.sub,
                        lineHeight = 17.sp,
                    )
                }
                // 域名一行：收起时给概览，展开时全量列出（都在内存里，退出即消失）
                if (hit.domains.isNotEmpty()) {
                    Spacer(Modifier.height(7.dp))
                    Text(
                        if (expanded) hit.domains.joinToString("\n") else BlockDigest.domainLabel(hit),
                        fontSize = 10.sp,
                        color = ui.sub,
                        lineHeight = 15.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (expanded) "收起域名" else "展开全部 ${hit.domains.size} 个域名",
                        fontSize = 10.sp,
                        color = ui.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(role = Role.Button) { onToggleDomains() }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LabeledLine(label: String, value: String, color: Color) {
    val ui = LocalUi.current
    Column {
        Text(label, fontSize = 10.sp, color = ui.sub)
        Spacer(Modifier.height(3.dp))
        Text(value, fontSize = 12.sp, color = color, lineHeight = 18.sp)
    }
}

private fun fmt(n: Long): String {
    val s = n.toString()
    if (s.length <= 3) return s
    val sb = StringBuilder()
    for (i in s.indices) {
        if (i > 0 && (s.length - i) % 3 == 0) sb.append(',')
        sb.append(s[i])
    }
    return sb.toString()
}

@Composable
private fun RulesPage(
    builtin: Boolean,
    tier: RuleTier,
    customCount: Int,
    subCount: Int,
    running: Boolean,
    onBuiltinChange: (Boolean) -> Unit,
    onTierChange: (RuleTier) -> Unit,
) {
    val ui = LocalUi.current
    val ctx = LocalContext.current
    // 规则在后台线程解析，页面得自己盯着它完成，否则会一直停在「正在载入」。
    var loaded by remember(tier) { mutableStateOf(RuleStore.isLoaded(tier.key)) }
    LaunchedEffect(tier, running) {
        var waited = 0
        while (!loaded && waited < 80) {
            delay(100)
            loaded = RuleStore.isLoaded(tier.key)
            waited++
        }
    }
    // 各档条数写在各自文件头里；载入完成后改用真实解析结果，两者差几条是重复项。
    val counts = remember(tier, loaded) {
        RuleTier.values().associateWith { RuleStore.metaCount(ctx, it.key) ?: 0 }
    }
    val loadedBlocked = if (loaded) RuleStore.blockedOf(tier.key).size else 0
    val loadedAllowed = if (loaded) RuleStore.allowedOf(tier.key).size else 0
    val builtinNow = when {
        !builtin -> 0
        loadedBlocked > 0 -> loadedBlocked
        else -> counts[tier] ?: 0
    }
    val allowNow = if (loadedAllowed > 0) loadedAllowed else BuiltinRules.ALLOWED.size

    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("内置规则", fontSize = 15.sp, color = ui.text)
                Spacer(Modifier.height(4.dp))
                Note("弱 / 中 / 推荐 / 强四档都随安装包带着，切换即用，不需要联网下载。")
            }
            Switch(checked = builtin, onCheckedChange = onBuiltinChange)
        }
    }

    Spacer(Modifier.height(16.dp))
    SectionLabel("拦截强度")
    RuleTier.values().forEach { t ->
        val on = t == tier
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(if (on) ui.accent.copy(alpha = 0.12f) else ui.card)
                .clickable(enabled = builtin) { if (!on) onTierChange(t) }
                .padding(start = 6.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
        ) {
            RadioButton(
                selected = on,
                enabled = builtin,
                onClick = { if (!on) onTierChange(t) },
            )
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(t.label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ui.text)
                    Spacer(Modifier.width(8.dp))
                    Text("${fmt((counts[t] ?: 0).toLong())} 条", fontSize = 11.sp, color = ui.sub)
                    if (t == RuleTier.RECOMMENDED) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(ui.accent.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        ) {
                            Text("默认", fontSize = 9.sp, color = ui.accent)
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(t.desc, fontSize = 11.sp, color = ui.sub, lineHeight = 16.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
    }

    Spacer(Modifier.height(8.dp))
    Card {
        Text("当前生效 ${fmt((builtinNow + customCount + subCount).toLong())} 条", fontSize = 15.sp, color = ui.text)
        Spacer(Modifier.height(10.dp))
        Note(
            "内置 ${if (builtin) "${tier.label} ${fmt(builtinNow.toLong())} 条" else "已关闭"}" +
                " · 放行 ${fmt(allowNow.toLong())} 条",
        )
        Spacer(Modifier.height(6.dp))
        Note("手动拦截 $customCount 条 · 订阅 $subCount 条")
        Spacer(Modifier.height(10.dp))
        Note("匹配按域名后缀进行：规则 ads.example.com 也会拦下 img.ads.example.com。放行始终优先于拦截。")
        Spacer(Modifier.height(8.dp))
        Note(
            "档位自带的放行条目是公开规则集里的误拦修正，恒定生效，关掉上面的开关也不失效。" +
                "切换档位立即生效；已经被系统缓存过的域名要等缓存过期才会重新查询。",
        )
        if (!loaded && builtin) {
            Spacer(Modifier.height(8.dp))
            Note("规则正在后台载入（强档约 9.6 万条），载入完成后自动生效。", ui.warn)
        }
        if (!running) {
            Spacer(Modifier.height(8.dp))
            Note("过滤未开启，档位选择会在下次开启时生效。", ui.warn)
        }
    }
}

@Composable
private fun UpstreamPage(
    mode: String,
    ip: String,
    doh: String,
    ui: UiColors,
    leakGuard: Boolean,
    onModeChange: (String) -> Unit,
    onIpChange: (String) -> Unit,
    onDohChange: (String) -> Unit,
) {
    if (leakGuard) {
        Card {
            Note("「防泄露」已开启，上游被强制为加密 DoH，下面选明文也只会在关闭该模式后生效。")
        }
        Spacer(Modifier.height(12.dp))
    }
    Card {
        val options = listOf(
            "system" to "跟随系统 DNS",
            "ip" to "指定上游 IP",
            "doh" to "加密 DoH",
        )
        // 防泄露模式下上游被强制为 DoH，下面三个选项此时无效：
        // 既不让点（避免「选了却没生效」的错觉），也把 DoH 标成选中状态，和真实行为对齐。
        val locked = leakGuard
        options.forEach { (key, label) ->
            val on = if (locked) key == "doh" else mode == key
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clickable(enabled = !locked) { onModeChange(key) },
            ) {
                RadioButton(
                    selected = on,
                    enabled = !locked,
                    onClick = { if (!locked) onModeChange(key) },
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    label,
                    fontSize = 14.sp,
                    color = if (locked && key != "doh") ui.sub else ui.text,
                )
            }
        }
        if (locked) {
            Spacer(Modifier.height(8.dp))
            Note("防泄露已开启，上游锁定为加密 DoH；在「防泄露」页关闭该模式后才能改这里。", ui.warn)
        }
    }
    Spacer(Modifier.height(12.dp))
    if (mode == "ip" || mode == "doh") {
        Card {
            OutlinedTextField(
                value = if (mode == "ip") ip else doh,
                onValueChange = if (mode == "ip") onIpChange else onDohChange,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (mode == "ip") "例如 223.5.5.5" else "DoH 地址") },
            )
            Spacer(Modifier.height(10.dp))
            Note(
                if (mode == "ip") "输入即生效。留空会自动探测；填错会退回国内公共递归。"
                else "输入即生效。常见公共 DoH 已内置 IP，连接时不会再发明文解析；不在表内的地址仍需一次明文引导，防泄露页会标出来。",
            )
        }
        Spacer(Modifier.height(12.dp))
    }
    Card {
        Note("只有没被规则拦下的查询才会转发给上游。默认使用内置的加密 DoH 上游，未被拦截的查询会以 DNS 报文发送到那里；上游由你选择，本应用不代理、不保留、不上传查询内容。")
    }
}

@Composable
private fun ShieldPage(
    leakGuard: Boolean,
    stripEcs: Boolean,
    blockBypass: Boolean,
    mode: String,
    doh: String,
    running: Boolean,
    bypasses: Long,
    checks: List<LeakCheck.Result>?,
    checking: Boolean,
    onLeakGuard: (Boolean) -> Unit,
    onStripEcs: (Boolean) -> Unit,
    onBlockBypass: (Boolean) -> Unit,
    onCheck: () -> Unit,
    onOpenPrivateDns: () -> Unit,
    leakCount: Int,
    leakNote: String,
    leakSaving: Boolean,
    onEditTargets: () -> Unit,
    captureCount: Int,
    privateDns: PrivateDns.State,
    privateDnsDropped: List<String>,
    dohHits: List<DohWatch.Hit>,
    onCapture: (String) -> Unit,
    onForgetHits: () -> Unit,
) {
    val ui = LocalUi.current
    val dohHost = remember(doh) {
        try {
            URL(doh).host ?: ""
        } catch (_: Exception) {
            ""
        }
    }
    val known = remember(dohHost) { DohEndpoints.isKnown(dohHost) }

    Card {
        SectionLabel("出口状态")
        StatLine(
            title = "上游解析",
            value = if (leakGuard) "强制加密 DoH · ${dohHost.ifEmpty { "地址无效" }}"
            else if (mode == "doh") "加密 DoH · ${dohHost.ifEmpty { "地址无效" }}" else "明文 · ${modeText(mode)}",
            color = if (leakGuard || mode == "doh") ui.active else ui.warn,
        )
        StatLine(
            title = "明文引导",
            value = when {
                !leakGuard && mode != "doh" -> "当前是明文上游，无需引导；查询以明文发出"
                dohHost.isEmpty() -> "DoH 地址无效，转发会直接失败"
                known -> "不需要，内置了该地址的 IP，连接全程无明文查询"
                else -> "需要一次明文解析，这一项在当前地址上无法消除"
            },
            color = if (known) ui.active else IconOrange,
        )
        StatLine(
            title = "绕过硬编码",
            value = if (blockBypass) "已接管 $bypasses 次" else "未开启，应用可以直接连公共 DNS",
            color = if (blockBypass) ui.active else ui.warn,
        )
        StatLine(
            title = "接管范围",
            value = if (blockBypass) "$captureCount 条路由（IPv4 + IPv6 各一套）"
            else "总开关关闭，只接管虚拟 DNS",
            color = if (blockBypass) ui.active else ui.sub,
        )
        StatLine(
            title = "过滤服务",
            value = if (running) "运行中" else "未开启，下面的改动要等启动后才生效",
            color = if (running) ui.active else ui.sub,
        )
        // 系统严格私人 DNS 的地址被从接管列表排除时必须说明，
        // 否则用户会疑惑「为什么少了几条路由」。隐私审计页也显示同一条说明。
        PrivateDns.exclusionNote(privateDnsDropped)?.let {
            Spacer(Modifier.height(8.dp))
            Note(it)
        }
    }

    Spacer(Modifier.height(12.dp))
    Card {
        SectionLabel("防护项")
        ToggleLine(
            "防泄露模式",
            "忽略上面的明文上游，一律走加密 DoH；连不上就失败，不回退明文。",
            leakGuard,
            onLeakGuard,
        )
        ToggleLine(
            "剥离 ECS",
            "转发前删掉 DNS 报文里的 ECS 选项；上游仍能看到你的出口 IP。",
            stripEcs,
            onStripEcs,
        )
        ToggleLine(
            "接管硬编码 DNS",
            "把常见公共 DNS 地址纳入隧道。改动会重建一次隧道，网络中断约一秒。",
            blockBypass,
            onBlockBypass,
        )
    }

    Spacer(Modifier.height(12.dp))
    Card(modifier = Modifier.clickable { onEditTargets() }) {
        SectionLabel("自定义接管目标")
        StatLine(
            title = "已生效",
            value = when {
                !blockBypass -> "接管总开关已关闭，自定义目标暂不生效"
                leakCount == 0 ->
                    "还没有自定义目标；内置已覆盖 ${Privacy.BYPASS_DNS.size} 个 v4 与 " +
                        "${Privacy.BYPASS_DNS6.size} 个 v6 公共 DNS"
                else -> "自定义 $leakCount 个地址"
            },
            color = if (blockBypass && leakCount > 0) ui.active else ui.sub,
        )
        if (leakNote.isNotEmpty()) {
            Note(leakNote)
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (leakSaving) "处理中…" else "编辑自定义目标 ›",
            fontSize = 13.sp,
            color = ui.accent,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        Note("用来补齐内置表没覆盖的 DNS 服务器，或导入一份 IP 规则。保存后会重建隧道。")
    }

    Spacer(Modifier.height(12.dp))
    Card {
        SectionLabel("自检")
        ActionButton(
            if (checking) "检测中…" else "开始自检",
            onCheck,
            Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        val done = checks
        when {
            done == null -> Note("发三条固定域名的探测查询，不含任何浏览记录，结果只留在本页。")
            done.isEmpty() -> Note("正在探测本机解析链路…")
            else -> done.forEachIndexed { index, r ->
                if (index > 0) Spacer(Modifier.height(10.dp))
                StatLine(
                    title = r.title,
                    value = r.detail,
                    color = when (r.level) {
                        LeakCheck.PASS -> ui.active
                        LeakCheck.NOTICE -> IconOrange
                        else -> ui.warn
                    },
                )
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    Card {
        SectionLabel("系统私人 DNS")
        StatLine(
            title = "当前状态",
            value = when (privateDns.mode) {
                PrivateDns.Mode.OFF -> "关闭"
                PrivateDns.Mode.AUTO -> "自动（尝试 DoT，失败回退明文）"
                PrivateDns.Mode.STRICT -> "指定服务器 · ${privateDns.specifier.ifEmpty { "未知" }}"
                PrivateDns.Mode.UNKNOWN -> "读不到系统设置"
            },
            color = when (privateDns.mode) {
                PrivateDns.Mode.OFF -> ui.active
                PrivateDns.Mode.AUTO -> ui.active
                PrivateDns.Mode.STRICT -> ui.warn
                else -> IconOrange
            },
        )
        Spacer(Modifier.height(8.dp))
        when (privateDns.mode) {
            PrivateDns.Mode.STRICT -> {
                Note(
                    "检测到严格模式：系统把全部查询走 DoT 到「${privateDns.specifier.ifEmpty { "指定服务器" }}」，" +
                        "这是加密通道，本应用看不见内容，按设计不经本地过滤。",
                    ui.sub,
                )
                Spacer(Modifier.height(8.dp))
                Note(
                    "已主动避让：本应用不再接管系统 DNS，改由系统直接走 DoT，避免整机解析失败。" +
                        "代价是系统级查询不再被本地过滤。需要过滤时，请在系统设置把私人 DNS 改为「关闭」或「自动」。",
                    ui.warn,
                )
            }
            PrivateDns.Mode.AUTO -> {
                Note(
                    "「自动」会先尝试对当前网络做 DoT，失败时回退到普通 DNS，因此仍会经过本应用的本地过滤，无需特殊处理。",
                    ui.sub,
                )
            }
            else -> {
                Note(PrivateDns.summary(privateDns), ui.sub)
            }
        }
        Spacer(Modifier.height(12.dp))
        ActionButton("打开系统私人 DNS 设置", onOpenPrivateDns, Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Note("这一项只能用系统设置改：写 private_dns_mode 需要系统级权限，普通应用拿不到。所以这里是「读状态 + 主动避让」，不是替用户改。")
    }

    if (dohHits.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        Card {
            SectionLabel("疑似加密 DNS 域名")
            Note("这些名字看着就是应用自带的加密 DNS 服务器。它真正的 TLS 连接去的是表外地址，隧道按 IP 看不见；纳入接管后它的 443/853 会被丢弃 —— 应用要么退回系统 DNS（被正常过滤），要么直接解析失败。")
            Spacer(Modifier.height(4.dp))
            dohHits.forEach { hit ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(hit.name, fontSize = 13.sp, color = ui.text)
                        Spacer(Modifier.height(2.dp))
                        Text("出现 ${hit.count} 次", fontSize = 11.sp, color = ui.sub)
                    }
                    TextButton(onClick = { onCapture(hit.name) }) {
                        Text("接管", color = ui.accent, fontSize = 13.sp)
                    }
                }
            }
            TextButton(onClick = onForgetHits) {
                Text("清空记录", color = ui.sub, fontSize = 12.sp)
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    Card {
        SectionLabel("仍然覆盖不到的情况")
        Note("应用把加密 DNS 服务器的地址直接写死成 IP、从不去解析域名：DNS 层看不到这次解析，也就无从接管。可以在「自定义接管目标」里手工补上那个地址。")
        Spacer(Modifier.height(8.dp))
        Note("非 53 端口的自有协议（例如 DNS over QUIC）同理 —— 目标地址不在接管表里就看不见。")
    }
}

@Composable
private fun StatLine(title: String, value: String, color: Color) {
    val ui = LocalUi.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 6.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 12.sp, color = ui.sub)
            Spacer(Modifier.height(2.dp))
            Text(value, fontSize = 13.sp, color = ui.text, lineHeight = 19.sp)
        }
    }
}

@Composable
private fun ToggleLine(title: String, note: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val ui = LocalUi.current
    // 说明长短差很多：短的照原样铺开，长的先给一句摘要，点「展开」再看全文。
    // 二十几行说明全铺开，真正需要他拍板的那两项就淹在字里了。
    var expanded by remember { mutableStateOf(false) }
    val long = note.length > 56
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, color = ui.text)
            Spacer(Modifier.height(3.dp))
            if (!long || expanded) {
                Note(note)
                if (long) {
                    Text(
                        "收起",
                        fontSize = 11.sp,
                        color = ui.accent,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable(role = Role.Button, onClickLabel = "收起这段说明") { expanded = false }
                            .padding(vertical = 6.dp),
                    )
                }
            } else {
                val dot = note.indexOf('。')
                val cut = if (dot in 1 until 60) dot + 1 else minOf(note.length, 56)
                Note(note.take(cut) + if (cut < note.length) "…" else "")
                Text(
                    "展开",
                    fontSize = 11.sp,
                    color = ui.accent,
                    modifier = Modifier.clickable { expanded = true },
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun modeText(mode: String): String = when (mode) {
    "ip" -> "指定上游 IP"
    "doh" -> "加密 DoH"
    else -> "跟随系统 DNS"
}

private fun openPrivateDns(ctx: Context) {
    if (Build.VERSION.SDK_INT < 28) return
    // 这个 action 没有公开常量，用的是系统 Settings 里的字符串值；
    // 个别 ROM 不认就退回无线设置页，不让按钮点了没反应。
    try {
        ctx.startActivity(
            Intent("android.settings.PRIVATE_DNS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: Exception) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: Exception) {
        }
    }
}

@Composable
private fun ListPage(
    entries: List<String>,
    empty: String,
    addLabel: String,
    onAdd: () -> Unit,
    onRemove: (String) -> Unit,
) {
    Card {
        if (entries.isEmpty()) {
            Note(empty)
        } else {
            entries.forEach { d -> RuleRow(d) { onRemove(d) } }
        }
    }
    Spacer(Modifier.height(12.dp))
    ActionButton(addLabel, onAdd)
    Spacer(Modifier.height(12.dp))
    Card {
        Note("改动会立刻通知正在运行的过滤服务，不需要重启。这里只保存域名文本，不记录任何访问行为。")
    }
}

@Composable
private fun SubsPage(
    entries: List<String>,
    subCount: Int,
    refreshing: Boolean,
    onAdd: () -> Unit,
    onRefresh: () -> Unit,
    onRemove: (String) -> Unit,
) {
    Card {
        if (entries.isEmpty()) Note("还没有订阅地址。支持 hosts、AdGuard 的 ||域名^，以及 Clash / Subconverter 的 DOMAIN-SUFFIX 等常见格式。") else {
            entries.forEach { u -> RuleRow(u) { onRemove(u) } }
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
        ActionButton("＋ 添加订阅", onAdd, Modifier.weight(1f))
        ActionButton(if (refreshing) "更新中…" else "立即更新", onRefresh, Modifier.weight(1f))
    }
    Spacer(Modifier.height(12.dp))
    Card {
        Note("已缓存 $subCount 条订阅规则。更新只在你手动点击时联网，不会后台自动同步。")
        Spacer(Modifier.height(8.dp))
        Note("内置规则里的公开名单部分取自 anti-AD（GPL-3.0），只取域名清单，不含其代码；其余为手工整理。订阅内容由原作者提供，权利归各自作者。")
    }
}

@Composable
private fun AboutPage(
    onClear: () -> Unit,
    onCheckUpdate: () -> Unit,
    onShareLink: () -> Unit = {},
    onCopyLink: () -> Unit = {},
    autoCheck: Boolean = true,
    onAutoCheckChange: (Boolean) -> Unit = {},
    onOpenSource: () -> Unit = {},
    releaseInfo: com.chengliu.app.update.ReleaseInfo? = null,
) {
    Card {
        SectionLabel("隐私")
        Note("拦截与放行的域名只留在内存里，退出应用即清空，不上传、不进系统日志。")
        Spacer(Modifier.height(8.dp))
        Note(
            "「拦截记录」里的服务名和域名只在内存里保留，最多 ${BlockLog.LIMIT} 个服务、合计 ${BlockLog.DOMAIN_TOTAL_LIMIT} 个域名，" +
                "退出应用即清空，可以在那一页关掉或随时清空。",
        )
        Spacer(Modifier.height(8.dp))
        Note("磁盘上只保留今日计数、放行域名数量与最近一次的判定摘要，不保存完整域名和包名，跨天自动归零。")
        Spacer(Modifier.height(8.dp))
        Note("无账号、无统计 SDK、无崩溃上报、无推送、无后台数据同步。")
        Spacer(Modifier.height(14.dp))
        DestructiveButton(
            text = "清空今日计数",
            confirmTitle = "清空今日计数",
            confirmBody = "只清空今日的查询、拦截与绕过次数，配置和名单不受影响。",
            confirmText = "确定清空",
            onConfirm = onClear,
        )
    }
    Spacer(Modifier.height(12.dp))
    Card {
        SectionLabel("能力边界")
        Note("接管系统 DNS 与常见公共 DNS 的 IPv4 / IPv6 明文查询，默认强制加密上游并剥离 ECS。")
        Spacer(Modifier.height(8.dp))
        Note("仍覆盖不到：应用把加密 DNS 地址写死成 IP 且从不解析域名、非 53 端口的自有协议，以及系统「私人 DNS」——最后一项只能用系统设置关，本应用会读状态并主动避让。")
        Spacer(Modifier.height(8.dp))
        Note("本版本不接管完整流量，因此不能按应用单独断网；该能力已预留扩展接口。")
        Spacer(Modifier.height(8.dp))
        Note("内置规则分弱 / 中 / 推荐 / 强四档，全部随安装包提供，在「过滤规则」页切换即可；默认推荐档＝中档 + 1220 条精选广告与追踪子域；订阅只是补充，不是必需。误拦时优先加进放行名单。")
    }
    Spacer(Modifier.height(12.dp))
    Card {
        SectionLabel("关于")
        Note("Time Leak ${BuildConfig.VERSION_NAME}")
        Spacer(Modifier.height(8.dp))
        Note("以 GPL-3.0 发布：可自由使用、修改、分发；二次分发须同样以 GPL-3.0 开放源码并保留版权声明。完整源码与许可证见项目主页。")
        Spacer(Modifier.height(6.dp))
        Note("Copyright (C) 2026 xyzOvO")
        Spacer(Modifier.height(10.dp))
        ActionButton("项目主页 / 许可证", onOpenSource, onCard = true)
        Spacer(Modifier.height(10.dp))
        Note("内置规则中的公开名单部分取自 anti-AD（GPL-3.0），只取域名清单，不含其代码，权利归原作者；订阅内容权利归各自作者。")
    }
    Spacer(Modifier.height(12.dp))
    Card {
        SectionLabel("更新")
        Note("当前版本 ${com.chengliu.app.update.UpdateConfig.APP_NAME} ${BuildConfig.VERSION_NAME}")
        Spacer(Modifier.height(10.dp))
        ActionButton("检查更新", onCheckUpdate, onCard = true)
        Spacer(Modifier.height(8.dp))
        ToggleLine(
            title = "自动检查更新",
            note = "启动后延迟检查，24 小时内只查一次；发现新版本才提醒，不打断使用。",
            checked = autoCheck,
            onChange = onAutoCheckChange,
        )
        Spacer(Modifier.height(8.dp))
        ActionButton("分享下载链接", onShareLink, onCard = true)
        Spacer(Modifier.height(8.dp))
        ActionButton("复制下载链接", onCopyLink, onCard = true)
        if (releaseInfo != null) {
            Spacer(Modifier.height(10.dp))
            SectionLabel("当前发布版本 v${releaseInfo.version}")
            if (releaseInfo.changelog.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                releaseInfo.changelog.forEach { Note("· $it") }
            }
        }
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val ui = LocalUi.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ui.card)
            .then(modifier)
            .padding(16.dp),
        content = content,
    )
}

/**
 * 可折叠的一张小卡：标题 + 一行摘要，默认收起。
 * 设置项越加越多，全摊开一屏放不下，也看不清重点；收起时只留「是什么」。
 */
@Composable
private fun FoldCard(
    title: String,
    note: String,
    open: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ui = LocalUi.current
    Card {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (open) "收起$title" else "展开$title",
                ) { onToggle() }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, color = ui.text, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
                Note(note)
            }
            Spacer(Modifier.width(8.dp))
            Text(if (open) "收起 ∧" else "展开 ∨", fontSize = 12.sp, color = ui.accent)
        }
        if (open) {
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    val ui = LocalUi.current
    Text(text, fontSize = 12.sp, color = ui.accent, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun Note(text: String, color: Color? = null) {
    val ui = LocalUi.current
    Text(text, fontSize = 12.sp, color = color ?: ui.sub, lineHeight = 19.sp)
}

/**
 * 提示语气：决定配色。
 *
 * 之前所有提示（包括「订阅地址已添加」这种成功消息）都涂成警告红，
 * 用户没法从颜色判断刚才那下是成了还是没成。现在按语气分三档。
 */
internal enum class Tone { OK, WARN, INFO }

/**
 * 按文案判语气。中文提示里「失败 / 无法 / 连不上」一定是错误，「已…」基本都是成了。
 *
 * 先判错误词再判成功词：像「已停止」这种两个都沾的，必须落在 WARN 上。
 */
internal fun toneOf(text: String): Tone {
    val bad = arrayOf(
        "失败", "无法", "错误", "已停止", "被拒", "不支持", "禁用",
        "没解析到", "没有加入", "连不上", "超时", "不合法", "请检查",
        "请输入", "请填写", "不能为空",
        "未执行", "未完成", "未生效", "未信任", "未授权", "异常",
    )
    if (bad.any { text.contains(it) }) return Tone.WARN
    val good = arrayOf("已", "完成", "成功", "生效")
    if (good.any { text.contains(it) }) return Tone.OK
    return Tone.INFO
}

/** 语气对应的文字颜色：成功走强调色，失败走警告红，其余保持中性。 */
@Composable
internal fun toneColor(tone: Tone): Color {
    val ui = LocalUi.current
    return when (tone) {
        Tone.OK -> ui.active
        Tone.WARN -> ui.warn
        Tone.INFO -> ui.sub
    }
}

@Composable
private fun Hint(text: String, tone: Tone = Tone.INFO) {
    val ui = LocalUi.current
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ui.card)
            .padding(14.dp),
    ) { Text(text, fontSize = 12.sp, color = toneColor(tone), lineHeight = 18.sp) }
}

/**
 * 全项目唯一的二次确认弹窗。
 *
 * 会丢数据、不可撤销的动作一律走这里，别再各写一份 AlertDialog —— 之前就是这样
 * 散成两套：一半操作有确认、一半点一下即毁，同一个 App 里策略都不统一。
 */
@Composable
internal fun ConfirmDialog(
    title: String,
    body: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ui = LocalUi.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ui.card,
        titleContentColor = ui.text,
        textContentColor = ui.sub,
        title = { Text(title, fontSize = 16.sp) },
        text = { Text(body, fontSize = 13.sp, lineHeight = 20.sp) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(confirmText, color = ui.warn) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = ui.sub) }
        },
    )
}

/**
 * 会丢数据的动作走这里：先弹一次确认再执行。
 *
 * 原来「清空这份记录」「清空自定义规则」都是一击即清、没有撤销，手指滑一下就没了。
 */
@Composable
internal fun DestructiveButton(
    text: String,
    confirmTitle: String,
    confirmBody: String,
    modifier: Modifier = Modifier,
    onCard: Boolean = false,
    confirmText: String = "确定清空",
    onConfirm: () -> Unit,
) {
    var ask by remember { mutableStateOf(false) }
    ActionButton(text, { ask = true }, modifier, onCard = onCard)
    if (ask) {
        ConfirmDialog(confirmTitle, confirmBody, confirmText, onConfirm) { ask = false }
    }
}

/**
 * 文字型危险动作：和 DestructiveButton 同一套确认，只是外观是小号文字链接。
 *
 * 之前「清零今日统计」「清零」跳过次数、「移除」一条规则都是裸 clickable 一击生效，
 * 12sp 的小字配上手滑，删了就找不回来。
 */
@Composable
internal fun ConfirmTextLink(
    text: String,
    confirmTitle: String,
    confirmBody: String,
    modifier: Modifier = Modifier,
    color: Color? = null,
    confirmText: String = "确定",
    onClickLabel: String? = null,
    onConfirm: () -> Unit,
) {
    val ui = LocalUi.current
    var ask by remember { mutableStateOf(false) }
    Text(
        text,
        fontSize = 12.sp,
        color = color ?: ui.accent,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable(role = Role.Button, onClickLabel = onClickLabel ?: text) { ask = true }
            .padding(horizontal = 8.dp, vertical = 6.dp),
    )
    if (ask) {
        ConfirmDialog(confirmTitle, confirmBody, confirmText, onConfirm) { ask = false }
    }
}

@Composable
private fun ActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onCard: Boolean = false,
) {
    val ui = LocalUi.current
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            // 放在卡片里时用页面底色，否则和卡片同色会看不见边界
            .background(if (onCard) ui.bg else ui.card)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, fontSize = 13.sp, color = ui.accent, fontWeight = FontWeight.Medium)
    }
}

/** 高级卡内部的小节标题：比 SectionLabel 弱一级，避免折叠卡展开后喧宾夺主。 */
@Composable
private fun AdvancedGroupLabel(text: String) {
    val ui = LocalUi.current
    Spacer(Modifier.height(8.dp))
    Text(text, fontSize = 12.sp, color = ui.text, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(4.dp))
}

/**
 * 长按改文案的行。单击只给一句操作提示，真正的编辑入口是长按，
 * 免得在开关密布的设置页里滑一下就弹对话框。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LongPressLine(
    title: String,
    value: String,
    hint: String,
    onLongClick: () -> Unit,
    onHintTap: () -> Unit,
) {
    val ui = LocalUi.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                role = Role.Button,
                onClickLabel = "查看提示",
                onLongClickLabel = "修改$title",
                onClick = onHintTap,
                onLongClick = onLongClick,
            )
            .padding(vertical = 8.dp, horizontal = 4.dp),
    ) {
        Text(title, fontSize = 14.sp, color = ui.text)
        Spacer(Modifier.height(3.dp))
        Text(
            value,
            fontSize = 12.sp,
            color = ui.sub,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(3.dp))
        Note(hint)
    }
}

@Composable
private fun RuleRow(text: String, onRemove: () -> Unit) {
    val ui = LocalUi.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) {
        Text(text, fontSize = 13.sp, color = ui.text, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(10.dp))
        ConfirmTextLink(
            text = "移除",
            confirmTitle = "移除这条规则",
            confirmBody = text,
            confirmText = "确定移除",
            color = ui.warn,
            onClickLabel = "移除 $text",
            onConfirm = onRemove,
        )
    }
}

/** 应用级策略的一行：左名字、右当前档位，点开切换。 */
@Composable
private fun PolicyEntryRow(name: String, mode: PolicyMode, custom: Boolean, onClick: () -> Unit) {
    val ui = LocalUi.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(vertical = 9.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, fontSize = 13.sp, color = ui.text)
            if (custom) Text("自定义", fontSize = 10.sp, color = ui.accent)
        }
        Spacer(Modifier.width(8.dp))
        Text(
            mode.label,
            fontSize = 12.sp,
            color = if (mode == PolicyMode.DISABLED) ui.warn else ui.accent,
        )
        Spacer(Modifier.width(6.dp))
        Text("›", fontSize = 14.sp, color = ui.sub)
    }
}

/** 「上次更新」的人话描述。 */
private fun subTimeLabel(at: Long): String {
    if (at <= 0L) return "尚未拉取过规则"
    val min = (System.currentTimeMillis() - at) / 60000L
    return when {
        min < 1 -> "刚刚更新"
        min < 60 -> "${min} 分钟前更新"
        min < 60 * 24 -> "${min / 60} 小时前更新"
        else -> "${min / 1440} 天前更新"
    }
}

/**
 * 检测本应用的无障碍服务是否已在系统设置里启用（只代表系统记录，不代表服务真的在跑）。
 *
 * 直接读 Secure 表，不用 AccessibilityManager.getEnabledAccessibilityServiceList：
 * 后者是客户端缓存，系统设置变化后不一定立刻更新，页面停留时状态会一直停在旧结论。
 */
private fun isAccessibilityEnabled(ctx: Context): Boolean {
    val r = ctx.contentResolver
    if (Settings.Secure.getInt(r, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) return false
    val flat = Settings.Secure.getString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    // flatten 形如 com.chengliu.app/com.chengliu.app.core.SkipAdService 或 com.chengliu.app/.core.SkipAdService
    return flat.split(':').any { part ->
        val name = part.trim()
        name.startsWith("${ctx.packageName}/") && name.endsWith("SkipAdService")
    }
}

/**
 * 跳过广告的真实状态：应用内开关、系统授权、服务连接、是否只观察四层分开看。
 *
 * OBSERVING 必须单独成态：安全观察模式下服务一切正常，旧实现仍显示「正在工作」，
 * 用户会以为「开着就该跳过广告」，而实际上一个点击都不会发生。
 */
internal enum class SkipAdStatus { OFF, NEED_PERMISSION, NOT_CONNECTED, OBSERVING, RUNNING }

internal data class SkipAdSnapshot(val status: SkipAdStatus, val lastEventAt: Long)

private fun readSkipAdStatus(ctx: Context, enabled: Boolean): SkipAdSnapshot = SkipAdSnapshot(
    status = when {
        !enabled -> SkipAdStatus.OFF
        !isAccessibilityEnabled(ctx) -> SkipAdStatus.NEED_PERMISSION
        !SkipAdState.connected -> SkipAdStatus.NOT_CONNECTED
        AppPrefs(ctx).observeMode -> SkipAdStatus.OBSERVING
        else -> SkipAdStatus.RUNNING
    },
    lastEventAt = SkipAdState.lastEventAt,
)

internal fun SkipAdStatus.shortLabel(): String = when (this) {
    SkipAdStatus.OFF -> "未开启"
    SkipAdStatus.NEED_PERMISSION -> "待授权"
    SkipAdStatus.NOT_CONNECTED -> "未生效"
    SkipAdStatus.OBSERVING -> "只观察"
    SkipAdStatus.RUNNING -> "已开启"
}

internal fun SkipAdStatus.title(): String = when (this) {
    SkipAdStatus.OFF -> "跳过广告未开启"
    SkipAdStatus.NEED_PERMISSION -> "未开启 · 需要授权"
    SkipAdStatus.NOT_CONNECTED -> "已授权，但服务没连上"
    SkipAdStatus.OBSERVING -> "已开启 · 只观察，不点击"
    SkipAdStatus.RUNNING -> "已开启 · 正在工作"
}

private fun eventTimeLabel(at: Long): String {
    val sec = (System.currentTimeMillis() - at) / 1000L
    return when {
        sec < 10 -> "刚刚"
        sec < 60 -> "$sec 秒前"
        sec < 3600 -> "${sec / 60} 分钟前"
        else -> "${sec / 3600} 小时前"
    }
}

/** LocalContext 可能被包了一层，逐层解包找到 Activity 的 Lifecycle。 */
private fun Context.lifecycleOrNull(): Lifecycle? {
    var c: Context? = this
    while (c != null) {
        if (c is LifecycleOwner) return c.lifecycle
        c = (c as? ContextWrapper)?.baseContext
    }
    return null
}

private fun openAccessibilitySettings(ctx: Context): Boolean = runCatching {
    ctx.startActivity(
        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}.isSuccess

/**
 * 每次回到页面（尤其是从系统设置授权后返回）都重读状态。
 * 只依赖已有的 lifecycle-runtime，不引入新库；进程内静态量不落盘。
 */
@Composable
internal fun rememberSkipAdStatus(enabled: Boolean): SkipAdSnapshot {
    val ctx = LocalContext.current
    val lifecycle = remember { ctx.lifecycleOrNull() }
    val scope = rememberCoroutineScope()
    var snap by remember { mutableStateOf(readSkipAdStatus(ctx, enabled)) }
    fun refresh() { snap = readSkipAdStatus(ctx, enabled) }

    DisposableEffect(lifecycle, enabled) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refresh()
                // 系统设置写入 Secure 表有短暂延迟，稍后再读一次，别停在旧结论上
                scope.launch { delay(400L); refresh() }
            }
        }
        lifecycle?.addObserver(observer)
        refresh()
        onDispose { lifecycle?.removeObserver(observer) }
    }
    // 停留在本页时也定期核对：快捷设置 / 其它途径改授权不会触发 ON_RESUME。
    // 授权状态是低频系统设置，5 秒粒度足够；读 Secure 表不便宜，不必 2 秒一次。
    LaunchedEffect(enabled) {
        while (true) {
            delay(5_000L)
            refresh()
        }
    }
    return snap
}

@Composable
private fun SkipAdPage(ctx: Context, prefs: AppPrefs, scope: kotlinx.coroutines.CoroutineScope) {
    val ui = LocalUi.current
    var enabled by remember { mutableStateOf(prefs.skipAdEnabled) }
    var builtin by remember { mutableStateOf(prefs.skipBuiltin) }
    var subs by remember { mutableStateOf(prefs.skipSubs.sorted()) }
    var subCount by remember { mutableIntStateOf(SkipEngine.groupCount()) }
    var refreshing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var shake by remember { mutableStateOf(prefs.shakeBlock) }
    var showCustom by remember { mutableStateOf(false) }
    var customInput by remember { mutableStateOf(prefs.customRules) }
    var customCount by remember { mutableIntStateOf(SkipEngine.keywordCount() + SkipEngine.popupCount()) }
    var autoUpdate by remember { mutableStateOf(prefs.skipAutoUpdate) }
    var updatedLabel by remember { mutableStateOf(subTimeLabel(prefs.skipSubAt)) }
    var showSensorHelp by remember { mutableStateOf(false) }
    var skipCount by remember { mutableIntStateOf(prefs.skipToday) }
    var shakeCount by remember { mutableIntStateOf(prefs.shakeToday) }
    // 计数由无障碍服务在后台写入；页面停留时也要跟着涨，
    // 否则「已跳过广告」和同页会自动刷新的状态卡自相矛盾。
    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000L)
            skipCount = prefs.skipToday
            shakeCount = prefs.shakeToday
        }
    }
    // 安全观察模式：只识别不点击，是规则上线前的确认环节
    var observe by remember { mutableStateOf(prefs.observeMode) }
    // 唯一状态源：页面可见时自动刷新，避免授权回来后还显示旧结论
    val skipStatus = rememberSkipAdStatus(enabled)

    // 应用级跳过策略：只持久化用户改过的条目，预置表由 SkipPolicyStore 提供
    var policies by remember { mutableStateOf(prefs.appPolicies) }
    var editPolicyPkg by remember { mutableStateOf<String?>(null) }
    var showAddPolicy by remember { mutableStateOf(false) }
    var policyQuery by remember { mutableStateOf("") }
    var showAllPresets by remember { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf(emptyList<Pair<String, String>>()) }

    // ---------------- 高级（默认折叠，不新增页面、不占主界面） ----------------
    var advancedTap by remember { mutableStateOf(false) }
    var advancedNotice by remember { mutableStateOf(false) }
    var advancedExtra by remember { mutableStateOf(false) }
    var gestureFallback by remember { mutableStateOf(prefs.gestureFallback) }
    var memoryAccel by remember { mutableStateOf(prefs.memoryAccel) }
    var fastPath by remember { mutableStateOf(prefs.skipFastPath) }
    var geoTap by remember { mutableStateOf(prefs.skipGeoTap) }
    var guessApps by remember { mutableStateOf(prefs.guessApps) }
    var showAddGuess by remember { mutableStateOf(false) }
    var guessQuery by remember { mutableStateOf("") }
    var guessError by remember { mutableStateOf("") }
    var roundCountdown by remember { mutableStateOf(prefs.roundCountdown) }
    var skipToast by remember { mutableStateOf(prefs.skipToast) }
    var toastText by remember { mutableStateOf(prefs.skipToastText) }
    var guardTitle by remember { mutableStateOf(prefs.guardTitle) }
    var guardText by remember { mutableStateOf(prefs.guardText) }
    var teenPopup by remember { mutableStateOf(prefs.teenPopup) }
    var wechatOriginal by remember { mutableStateOf(prefs.wechatOriginal) }
    var sendOriginal by remember { mutableStateOf(prefs.wechatSendOriginal) }
    var blockInstall by remember { mutableStateOf(prefs.blockInstall) }
    var installTestMode by remember { mutableStateOf(prefs.installTestMode) }
    var hideRecents by remember { mutableStateOf(prefs.hideFromRecents) }

    var showToastEdit by remember { mutableStateOf(false) }
    var toastInput by remember { mutableStateOf("") }
    var showGuardEdit by remember { mutableStateOf(false) }
    var guardTitleInput by remember { mutableStateOf("") }
    var guardTextInput by remember { mutableStateOf("") }

    // 只搬广告跳过规则：自定义规则正文 + 订阅地址，不带订阅正文缓存。
    val adExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use {
                it.write(BackupRestore.exportAdRules(ctx).toByteArray(Charsets.UTF_8))
            }
            message = "广告规则已导出（自定义规则 + 订阅地址，不含订阅正文）"
        }.onFailure { message = "导出失败：${it.message}" }
    }
    val adImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val text = ctx.contentResolver.openInputStream(uri)?.use {
                it.bufferedReader(Charsets.UTF_8).readText()
            }.orEmpty()
            message = BackupRestore.importAdRules(ctx, text)
            // 导入是替换语义：界面上的订阅列表、规则编辑框与解析条数都要同步。
            subs = prefs.skipSubs.sorted()
            customInput = prefs.customRules
            scope.launch {
                withContext(Dispatchers.Default) {
                    SkipEngine.ensureLoaded(prefs.skipSubCache, prefs.customRules)
                }
                subCount = SkipEngine.groupCount()
                customCount = SkipEngine.keywordCount() + SkipEngine.popupCount()
            }
        }.onFailure { message = "导入失败：${it.message}" }
    }

    LaunchedEffect(showAddPolicy, showAddGuess) {
        // 猜测白名单对话框和「添加应用」共用这份已装应用清单。
        // 原来只监听 showAddPolicy：从白名单点进来时清单是空的，搜索框怎么打都搜不到东西。
        if (!showAddPolicy && !showAddGuess) return@LaunchedEffect
        if (installedApps.isNotEmpty()) return@LaunchedEffect
        installedApps = withContext(Dispatchers.Default) {
            val pm = ctx.packageManager
            // Android 11+ 的 getInstalledApplications 受包可见性限制，只会返回
            // 寥寥几个系统应用；查 LAUNCHER 入口能拿到用户真正装了的 App。
            runCatching {
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, 0)
                    .mapNotNull { ri ->
                        val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                        if (pkg == ctx.packageName) return@mapNotNull null
                        runCatching {
                            pkg to pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        }.getOrNull()
                    }
                    .distinctBy { it.first }
                    .sortedBy { it.second }
            }.getOrDefault(emptyList())
        }
    }

    fun savePolicy(pkg: String, mode: PolicyMode) {
        val map = policies.toMutableMap()
        map[pkg] = mode.name
        policies = map
        prefs.appPolicies = map
        message = "已设置「${SkipPolicyStore.displayName(ctx, pkg)}」为「${mode.label}」"
    }

    fun refresh(auto: Boolean = false) {
        if (refreshing) return
        val list = subs
        if (list.isEmpty()) {
            if (!auto) message = "还没有订阅地址"
            return
        }
        refreshing = true
        scope.launch {
            // 按来源分别存：移除某条订阅时只丢那条，其余规则照常生效
            val bodies = prefs.skipSubCacheMap.toMutableMap()
            var ok = 0
            // 网络必须在 IO 线程：之前直接跑在主线程会抛 NetworkOnMainThreadException
            withContext(Dispatchers.IO) {
                for (u in list) {
                    // 和 DNS 订阅同一套安全网关：公开订阅不无条件信任。
                    if (!SubGuard.isTrusted(prefs, u)) {
                        android.util.Log.w("SkipAd", "订阅 $u 未在来源白名单中，已跳过")
                        continue
                    }
                    var conn: HttpURLConnection? = null
                    try {
                        conn = URL(u).openConnection() as HttpURLConnection
                        conn.connectTimeout = 10000
                        conn.readTimeout = 15000
                        conn.requestMethod = "GET"
                        conn.instanceFollowRedirects = true
                        conn.setRequestProperty("User-Agent", "TimeLeak/${BuildConfig.VERSION_NAME}")
                        val code = conn.responseCode
                        if (code in 200..299) {
                            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                            if (body.isNotBlank()) {
                                val check = SubGuard.inspect(prefs, u, body, bodies[u].orEmpty())
                                if (check.blocked) {
                                    prefs.subError = "$u：" + check.issues
                                        .filter { it.blocking }.joinToString("；") { it.text }
                                    android.util.Log.w("SkipAd", "订阅 $u 存在阻断级异常，未应用")
                                } else {
                                    bodies[u] = body
                                    SubGuard.commit(ctx, u, body, check)
                                    ok++
                                }
                            }
                            android.util.Log.i("SkipAd", "订阅 $u -> HTTP $code, ${body.length} 字符")
                        } else {
                            android.util.Log.w("SkipAd", "订阅 $u -> HTTP $code")
                        }
                    } catch (ex: Exception) {
                        android.util.Log.w("SkipAd", "订阅 $u 失败: ${ex.javaClass.simpleName} ${ex.message}")
                    } finally { conn?.disconnect() }
                }
            }
            prefs.lastNetworkAt = System.currentTimeMillis()
            refreshing = false
            if (bodies.isEmpty()) {
                if (!auto) message = "更新失败：连不上订阅源，换个网络再试"
                return@launch
            }
            prefs.skipSubCacheMap = bodies
            val merged = bodies.values.joinToString("\n")
            prefs.skipSubCache = merged
            prefs.skipSubAt = System.currentTimeMillis()
            updatedLabel = subTimeLabel(prefs.skipSubAt)
            // 解析 800KB 规则要几百毫秒，别压在主线程
            withContext(Dispatchers.Default) {
                SkipEngine.ensureLoaded(merged, prefs.customRules)
            }
            subCount = SkipEngine.groupCount()
            android.util.Log.i(
                "SkipAd",
                "规则合并 ${merged.length} 字符 -> ${subCount} 组 / ${SkipEngine.ruleCount()} 条",
            )
            message = if (auto) {
                "已自带 $subCount 组应用规则，开箱即用"
            } else {
                "更新完成：$ok/${list.size} 个来源，共 $subCount 组应用跳过规则"
            }
        }
    }

    // 首次进入：先把已有缓存解析出来，再看要不要联网更新
    LaunchedEffect(Unit) {
        // 老版本默认源里有国内连不通的地址，进页面时顺手换掉，免得用户一直看到「更新失败」
        val live = prefs.skipSubs.filterNot { SkipSources.isDeadSource(it) }
        if (live.size != prefs.skipSubs.size) {
            val fixed = (live + SkipSources.DEFAULT_SUBS).distinct()
            prefs.skipSubs = fixed.toSet()
            subs = fixed.sorted()
            // 老用户的白名单快照里只有停更的旧源；不把新默认源加进去，
            // refresh() 会当成「未信任来源」直接跳过，等于换了源却不生效。
            val trusted = prefs.subWhitelist.toMutableSet()
            if (trusted.addAll(SkipSources.DEFAULT_SUBS)) prefs.subWhitelist = trusted
        }
        if (prefs.skipSubCache.isNotBlank() || prefs.customRules.isNotBlank()) {
            withContext(Dispatchers.Default) {
                SkipEngine.ensureLoaded(prefs.skipSubCache, prefs.customRules)
            }
            subCount = SkipEngine.groupCount()
            customCount = SkipEngine.keywordCount() + SkipEngine.popupCount()
        }
        if (prefs.skipAutoDue()) refresh(auto = true)
    }

    if (showAdd) {
        AlertDialog(
            onDismissRequest = { showAdd = false },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = { Text("添加 GKD 订阅地址", fontSize = 16.sp, fontWeight = FontWeight.Medium) },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("https:// 开头的 GKD dist 链接") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = input.trim()
                    if (v.startsWith("https://")) {
                        subs = (subs + v).distinct().sorted()
                        prefs.skipSubs = subs.toSet()
                        message = "订阅地址已添加，点「立即更新」生效"
                    } else {
                        message = "本应用禁用明文 HTTP，订阅地址需要以 https:// 开头"
                    }
                    input = ""
                    showAdd = false
                }) { Text("添加", color = ui.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showAdd = false }) { Text("取消", color = ui.sub) }
            },
        )
    }

    editPolicyPkg?.let { pkg ->
        val preset = SkipPolicyStore.PRESETS.firstOrNull { it.pkg == pkg }
        // 走真实判定链：用户覆盖 > 预置表 > 包名/应用名类别推断 > 默认档
        val current = SkipPolicyStore.forPkg(ctx, pkg).mode
        AlertDialog(
            onDismissRequest = { editPolicyPkg = null },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = {
                Text(
                    "${SkipPolicyStore.displayName(ctx, pkg)} · 跳过策略",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
            },
            text = {
                Column {
                    Note(pkg)
                    if (preset != null) {
                        Spacer(Modifier.height(4.dp))
                        Note(preset.note)
                    }
                    Spacer(Modifier.height(10.dp))
                    PolicyMode.values().forEach { m ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    savePolicy(pkg, m)
                                    editPolicyPkg = null
                                }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = current == m, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(m.label, fontSize = 13.sp, color = ui.text)
                                Note(m.desc)
                            }
                        }
                    }
                    if (policies.containsKey(pkg)) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "恢复默认",
                            fontSize = 12.sp,
                            color = ui.warn,
                            modifier = Modifier.clickable {
                                val map = policies.toMutableMap()
                                map.remove(pkg)
                                policies = map
                                prefs.appPolicies = map
                                editPolicyPkg = null
                                message = "已恢复「${SkipPolicyStore.displayName(ctx, pkg)}」的默认策略"
                            },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { editPolicyPkg = null }) { Text("关闭", color = ui.accent) }
            },
        )
    }

    if (showAddGuess) {
        val q = guessQuery.trim().lowercase()
        val pool = installedApps.filter { (p, _) -> !guessApps.contains(p) }
        val candidates = if (q.isEmpty()) {
            pool.take(40)
        } else {
            pool.filter {
                it.first.lowercase().contains(q) || it.second.lowercase().contains(q)
            }.take(40)
        }
        AlertDialog(
            onDismissRequest = { showAddGuess = false },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = { Text("放行一个应用", fontSize = 16.sp, fontWeight = FontWeight.Medium) },
            text = {
                Column {
                    Note("放行 = 允许在这个应用的开屏页猜无文字按钮。加完先冷启动几次，确认点的是跳过。")
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = guessQuery,
                        onValueChange = { guessQuery = it; guessError = "" },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("搜索应用名，或直接填包名") },
                        isError = guessError.isNotEmpty(),
                    )
                    if (guessError.isNotEmpty()) {
                        Text(guessError, fontSize = 11.sp, color = ui.warn)
                    }
                    Spacer(Modifier.height(8.dp))
                    Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                        candidates.forEach { (p, label) ->
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        prefs.addGuessApp(p)
                                        guessApps = prefs.guessApps
                                        showAddGuess = false
                                    }
                                    .padding(vertical = 8.dp),
                            ) {
                                Text(label, fontSize = 13.sp, color = ui.text)
                                Text(p, fontSize = 10.sp, color = ui.sub)
                            }
                        }
                        if (candidates.isEmpty()) Note("没找到匹配的应用，也可以在下面直接按包名放行。")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    // 三种输入都认：点列表里那行、填完整包名、填到只剩唯一匹配的名字。
                    val typed = GuessTargets.normalizePkg(guessQuery)
                    val pick = typed
                        ?: candidates.singleOrNull()?.first
                        ?: candidates.firstOrNull { it.first.equals(guessQuery.trim(), true) }?.first
                    if (pick != null) {
                        prefs.addGuessApp(pick)
                        guessApps = prefs.guessApps
                        guessQuery = ""
                        guessError = ""
                        showAddGuess = false
                    } else {
                        // 错误必须显示在对话框里：以前写页面级 message，对话框盖着看不见，像按钮没反应
                        guessError = "填完整包名，像 com.example.app；也可以直接点上面搜到的应用"
                    }
                }) { Text("按包名放行", color = ui.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showAddGuess = false }) { Text("取消", color = ui.sub) }
            },
        )
    }

    if (showAddPolicy) {
        val q = policyQuery.trim().lowercase()
        val candidates = if (q.isEmpty()) {
            installedApps.take(40)
        } else {
            installedApps.filter {
                it.first.lowercase().contains(q) || it.second.lowercase().contains(q)
            }.take(40)
        }
        AlertDialog(
            onDismissRequest = { showAddPolicy = false },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = { Text("添加应用策略", fontSize = 16.sp, fontWeight = FontWeight.Medium) },
            text = {
                Column {
                    OutlinedTextField(
                        value = policyQuery,
                        onValueChange = { policyQuery = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("搜索应用名，或直接填包名") },
                    )
                    Spacer(Modifier.height(8.dp))
                    Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                        candidates.forEach { (p, label) ->
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showAddPolicy = false
                                        editPolicyPkg = p
                                    }
                                    .padding(vertical = 8.dp),
                            ) {
                                Text(label, fontSize = 13.sp, color = ui.text)
                                Text(p, fontSize = 10.sp, color = ui.sub)
                            }
                        }
                        if (candidates.isEmpty()) Note("没找到匹配的应用，也可以直接输入完整包名添加。")
                    }
                    Spacer(Modifier.height(6.dp))
                    Note("列表来自本机已安装应用；找不到时可以直接填完整包名。")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val p = policyQuery.trim()
                    if (p.contains('.') && p.length > 3) {
                        showAddPolicy = false
                        editPolicyPkg = p
                    } else {
                        message = "请输入完整包名，例如 com.example.app"
                    }
                }) { Text("按包名添加", color = ui.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showAddPolicy = false }) { Text("取消", color = ui.sub) }
            },
        )
    }

    if (showSensorHelp) {
        AlertDialog(
            onDismissRequest = { showSensorHelp = false },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = { Text("从源头关掉摇一摇", fontSize = 16.sp, fontWeight = FontWeight.Medium) },
            text = {
                Column {
                    Note("没有 root 的应用读不到别的 App 的传感器数据，所以我们做的是「跳到广告落地页就立刻退回」。想从源头断掉，可以关掉对应 App 的加速度传感器权限：")
                    Spacer(Modifier.height(8.dp))
                    Note("小米 / 澎湃：设置 → 应用设置 → 授权管理 → 应用权限管理 → 权限管理 → 获取加速度传感器信息，把常弹广告的 App 逐个关掉。")
                    Spacer(Modifier.height(6.dp))
                    Note("关掉后该 App 的横竖屏切换、摇一摇功能也会失效，按需取舍。")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showSensorHelp = false
                    try {
                        ctx.startActivity(
                            Intent(Settings.ACTION_APPLICATION_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    } catch (_: Exception) {
                    }
                }) { Text("去应用设置", color = ui.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showSensorHelp = false }) { Text("知道了", color = ui.sub) }
            },
        )
    }

    if (showCustom) {
        AlertDialog(
            onDismissRequest = { showCustom = false },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = { Text("自定义跳过规则", fontSize = 16.sp, fontWeight = FontWeight.Medium) },
            text = {
                Column {
                    OutlinedTextField(
                        value = customInput,
                        onValueChange = { customInput = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(170.dp),
                        label = { Text("{\"keywords\":[\"跳过\"]} 或 popup_rules") },
                    )
                    Spacer(Modifier.height(8.dp))
                    Note("可选。内置规则和订阅已经覆盖大部分 App，这里只用来补漏。支持 keywords / keywords_append / popup_rules；文字前加 + 是开头匹配、- 是结尾匹配、= 是完全相同，多个条件用 & 连接。")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    prefs.customRules = customInput
                    showCustom = false
                    scope.launch {
                        withContext(Dispatchers.Default) {
                            SkipEngine.ensureLoaded(prefs.skipSubCache, customInput)
                        }
                        customCount = SkipEngine.keywordCount() + SkipEngine.popupCount()
                        message = "已保存自定义规则，共 $customCount 条"
                    }
                }) { Text("保存", color = ui.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showCustom = false }) { Text("取消", color = ui.sub) }
            },
        )
    }

    // 高级 · 长按改「跳过成功」提示语
    if (showToastEdit) {
        AlertDialog(
            onDismissRequest = { showToastEdit = false },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = { Text("跳过成功提示语", fontSize = 16.sp, fontWeight = FontWeight.Medium) },
            text = {
                Column {
                    OutlinedTextField(
                        value = toastInput,
                        onValueChange = { toastInput = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("最多 40 字，留空用「${AppPrefs.DEFAULT_SKIP_TOAST}」") },
                    )
                    Spacer(Modifier.height(8.dp))
                    Note("每次成功跳过后弹一条短暂提示；同一屏连续命中 0.8 秒内只提示一次。留空即恢复默认。")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    prefs.skipToastText = toastInput
                    toastText = prefs.skipToastText
                    showToastEdit = false
                    message = if (toastText.isEmpty()) "已恢复默认提示语" else "提示语已保存"
                }) { Text("保存", color = ui.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showToastEdit = false }) { Text("取消", color = ui.sub) }
            },
        )
    }

    // 高级 · 长按改前台保活通知文案；保存后重建通知，让用户立刻看到新文案。
    if (showGuardEdit) {
        AlertDialog(
            onDismissRequest = { showGuardEdit = false },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = { Text("前台保活通知文案", fontSize = 16.sp, fontWeight = FontWeight.Medium) },
            text = {
                Column {
                    OutlinedTextField(
                        value = guardTitleInput,
                        onValueChange = { guardTitleInput = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("标题（最多 30 字）") },
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = guardTextInput,
                        onValueChange = { guardTextInput = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("正文（最多 60 字）") },
                    )
                    Spacer(Modifier.height(8.dp))
                    Note("留空回退到默认文案。通知只是把进程钉在前台，屏蔽或关掉通知不影响跳过广告授权。")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    prefs.guardTitle = guardTitleInput
                    prefs.guardText = guardTextInput
                    guardTitle = prefs.guardTitle
                    guardText = prefs.guardText
                    // ensure 是幂等的：同一通知 id 再 startForeground 一次即可刷新文案。
                    SkipGuardService.ensure(ctx)
                    showGuardEdit = false
                    message = "保活通知文案已更新"
                }) { Text("保存", color = ui.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showGuardEdit = false }) { Text("取消", color = ui.sub) }
            },
        )
    }

    if (message.isNotEmpty()) {
        Hint(message, toneOf(message))
        Spacer(Modifier.height(12.dp))
    }

    // 开启状态卡：把「开关开了没」「系统授权了没」「服务真的连上了没」讲清楚
    Card {
        ToggleLine(
            title = "自动跳过开屏广告",
            note = "功能总开关；是否真正生效，看下面这一行状态",
            checked = enabled,
            onChange = { want ->
                enabled = want
                prefs.skipAdEnabled = want
                // 已授权但服务没连上（假绑定）也要引导去设置重开，不能只看系统开关；
                // 只观察模式属于正常状态，不该误报成「没生效」。
                val st = readSkipAdStatus(ctx, want).status
                if (want && st != SkipAdStatus.RUNNING && st != SkipAdStatus.OBSERVING) {
                    message = if (openAccessibilitySettings(ctx)) {
                        "请在「已安装的服务」里找到 ⭐Time Leak跳过广告⭐ 并开启"
                    } else {
                        "无法打开无障碍设置，请手动前往系统设置"
                    }
                }
            },
        )
        Spacer(Modifier.height(10.dp))
        val tint = when (skipStatus.status) {
            SkipAdStatus.RUNNING -> ui.active
            SkipAdStatus.OFF -> ui.sub
            else -> ui.warn
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(tint))
            Spacer(Modifier.width(8.dp))
            Text(
                skipStatus.status.title(),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = tint,
            )
        }
        Spacer(Modifier.height(8.dp))
        when (skipStatus.status) {
            SkipAdStatus.OFF ->
                Note("上方开关还没打开。打开后还需要在系统设置里授权无障碍服务，跳过才会工作。")
            SkipAdStatus.NEED_PERMISSION ->
                Note("系统设置里没有开启「⭐Time Leak跳过广告⭐」。点下面按钮，在「已安装的服务」里找到它并打开。")
            SkipAdStatus.NOT_CONNECTED ->
                Note("系统显示已授权，但本应用的无障碍服务没有真正连上。小米 / 澎湃常见于省电策略把服务冻住：去系统设置把这个开关关掉再开一次，并把省电策略设为「无限制」。")
            SkipAdStatus.OBSERVING ->
                Note("服务已连上，但「只识别规则，不执行点击」开着：跳过按钮会被识别并逐条记录，不会自动点、也不会按返回键。关掉下面的安全观察开关即恢复自动跳过。")
            SkipAdStatus.RUNNING -> {
                Note("无障碍服务已连上，开屏广告与摇一摇跳转都在本机处理，不上传任何界面内容。")
                Spacer(Modifier.height(4.dp))
                Note(
                    if (skipStatus.lastEventAt <= 0L) {
                        "刚连上，还没收到界面事件。"
                    } else {
                        "最近一次收到界面事件：${eventTimeLabel(skipStatus.lastEventAt)}。息屏或手机闲置时不会刷新，属正常。"
                    },
                )
            }
        }
        // 只观察不是授权故障，不该把用户送去系统设置重开服务。
        if (skipStatus.status == SkipAdStatus.OFF ||
            skipStatus.status == SkipAdStatus.NEED_PERMISSION ||
            skipStatus.status == SkipAdStatus.NOT_CONNECTED
        ) {
            Spacer(Modifier.height(12.dp))
            ActionButton(
                if (skipStatus.status == SkipAdStatus.NOT_CONNECTED) {
                    "去系统设置重新开启"
                } else {
                    "去系统设置开启"
                },
                {
                    message = if (openAccessibilitySettings(ctx)) {
                        "请在「已安装的服务」里找到 ⭐Time Leak跳过广告⭐ 并开启"
                    } else {
                        "无法打开无障碍设置，请手动前往系统设置"
                    }
                },
                Modifier.fillMaxWidth(),
                onCard = true,
            )
            Spacer(Modifier.height(6.dp))
            Note("授权后回到这一页，状态会自动更新。")
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("今日 $skipCount 次跳过 · 拦下 $shakeCount 次摇一摇", fontSize = 12.sp, color = ui.sub)
            Spacer(Modifier.weight(1f))
            ConfirmTextLink(
                text = "清零",
                confirmTitle = "清零今日统计",
                confirmBody = "只重置今天的跳过与摇一摇拦截次数，配置与名单不受影响。",
                confirmText = "确定清零",
                color = ui.sub,
                onClickLabel = "清零今日统计",
                onConfirm = {
                    prefs.resetSkipStats()
                    skipCount = 0
                    shakeCount = 0
                },
            )
        }
    }
    Spacer(Modifier.height(12.dp))

    // 安全观察模式放在状态卡正下方：这是规则上线前最该先看到的东西。
    Card {
        SectionLabel("安全观察模式（核心功能）")
        Note(
            "只有两项真需要你拍板：观察模式 " + (if (observe) "开（只识别不点）" else "关（命中就点）") +
                "；猜测白名单 " + (if (guessApps.isEmpty()) "空（谁都不猜）" else "${guessApps.size} 个应用可猜") +
                "。其余开关都有安全默认值。",
        )
        Spacer(Modifier.height(6.dp))
        ToggleLine(
            "只识别规则，不执行点击",
            "开启后照常识别并逐条记录文本 / ID / 规则 / 置信度，但不点控件、不按返回键",
            observe,
        ) {
            observe = it
            prefs.observeMode = it
        }
        Spacer(Modifier.height(6.dp))
        Note(
            if (observe) {
                "当前：观察模式。确认侧栏「安全观察」里的命中详情没问题后，关掉本开关即切回自动执行。"
            } else {
                "当前：自动执行。建议先开观察模式跑几个应用，确认没有误命中再保持自动执行。"
            },
            if (observe) ui.warn else ui.sub,
        )
        Spacer(Modifier.height(4.dp))
        Note("识别记录只存内存，退出即清空。")
    }
    Spacer(Modifier.height(12.dp))

    Card {
        ToggleLine(
            title = "内置通用跳过词",
            note = "跳过 / Skip / 跳过广告 等常见按钮，无需订阅即可生效",
            checked = builtin,
            onChange = { builtin = it; prefs.skipBuiltin = it },
        )
        Spacer(Modifier.height(10.dp))
        ToggleLine(
            title = "拦截摇一摇跳转",
            note = "打开 App 时手机一晃就跳去浏览器/应用商店/电商？跳过去的一瞬间自动退回原应用。",
            checked = shake,
            onChange = { shake = it; prefs.shakeBlock = it },
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "怎么从源头关掉 ›",
            fontSize = 12.sp,
            color = ui.accent,
            modifier = Modifier.clickable { showSensorHelp = true },
        )
    }
    Spacer(Modifier.height(12.dp))
    Card {
        SectionLabel("规则")
        Note("内置广告 SDK 特征（穿山甲 / 优量汇 / 快手 / 百度等），跨应用通用，不需要任何订阅；下面是按 App 精调的订阅规则。")
        Spacer(Modifier.height(8.dp))
        if (subs.isEmpty()) {
            Note("当前没有订阅源，仅靠内置规则工作。")
        } else {
            subs.forEach { u ->
                RuleRow(u) {
                    subs = (subs - u).also { prefs.skipSubs = it.toSet() }
                    // 只丢这一条订阅的缓存，其余规则照常生效
                    val map = prefs.skipSubCacheMap.toMutableMap()
                    map.remove(u)
                    prefs.skipSubCacheMap = map
                    val merged = map.values.joinToString("\n")
                    prefs.skipSubCache = merged
                    scope.launch {
                        withContext(Dispatchers.Default) {
                            SkipEngine.ensureLoaded(merged, prefs.customRules)
                        }
                        subCount = SkipEngine.groupCount()
                    }
                    message = "已移除该订阅源，其余规则仍在"
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Note("$updatedLabel · 已解析 $subCount 组应用规则")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton("＋ 添加源", { showAdd = true }, Modifier.weight(1f))
            ActionButton(if (refreshing) "更新中…" else "立即更新", { refresh() }, Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        ToggleLine(
            title = "每天自动更新规则",
            note = "打开这一页时检查一次，超过一天就静默拉取。只下载规则文本，不上传任何东西。",
            checked = autoUpdate,
            onChange = { autoUpdate = it; prefs.skipAutoUpdate = it },
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "恢复默认订阅源 ›",
            fontSize = 12.sp,
            color = ui.accent,
            modifier = Modifier.clickable {
                subs = SkipSources.DEFAULT_SUBS.sorted()
                prefs.skipSubs = subs.toSet()
                // 「恢复默认订阅源」也要信任新源，否则点完立即更新直接跳过它。
                val trusted = prefs.subWhitelist.toMutableSet()
                if (trusted.addAll(SkipSources.DEFAULT_SUBS)) prefs.subWhitelist = trusted
                message = "已恢复默认订阅源，点「立即更新」生效"
            },
        )
        Spacer(Modifier.height(12.dp))
        SectionLabel("自定义规则")
        Note("内置和订阅都没覆盖到的 App，可以在这里补一条。语法和主流跳过工具一致，但不需要安装它们。")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton("编辑规则", { showCustom = true }, Modifier.weight(1f))
            DestructiveButton(
                "清空",
                "要清空自定义规则吗",
                "这段规则是你手输的，清空后无法恢复；内置与订阅规则不受影响。",
                Modifier.weight(1f),
            ) {
                prefs.customRules = ""
                customInput = ""
                scope.launch {
                    withContext(Dispatchers.Default) {
                        SkipEngine.ensureLoaded(prefs.skipSubCache, "")
                    }
                    customCount = 0
                    message = "已清空自定义规则"
                }
            }
        }
        if (customCount > 0) {
            Spacer(Modifier.height(6.dp))
            Note("当前 $customCount 条自定义规则生效中。")
        }
    }
    Spacer(Modifier.height(12.dp))
    Card {
        SectionLabel("按应用")
        Note("按应用决定要不要自动点。点条目可改档位；没列出的应用会按包名和应用名自动归类。")
        Spacer(Modifier.height(8.dp))

        val presetList = if (showAllPresets) {
            SkipPolicyStore.PRESETS
        } else {
            SkipPolicyStore.PRESETS.take(4)
        }
        presetList.forEach { p ->
            PolicyEntryRow(
                name = p.label,
                // 走真实判定：保护名单 / 临时关闭 / 用户覆盖都会反映在这里
                mode = SkipPolicyStore.forPkg(ctx, p.pkg).mode,
                custom = policies.containsKey(p.pkg),
                onClick = { editPolicyPkg = p.pkg },
            )
        }
        policies.keys
            .filterNot { k -> SkipPolicyStore.PRESETS.any { it.pkg == k } }
            .sorted()
            .forEach { pkg ->
                PolicyEntryRow(
                    name = SkipPolicyStore.displayName(ctx, pkg),
                    mode = SkipPolicyStore.forPkg(ctx, pkg).mode,
                    custom = true,
                    onClick = { editPolicyPkg = pkg },
                )
            }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton(
                if (showAllPresets) "收起" else "全部 ${SkipPolicyStore.PRESETS.size} 项",
                { showAllPresets = !showAllPresets },
                Modifier.weight(1f),
                onCard = true,
            )
            ActionButton(
                "＋ 添加应用",
                { policyQuery = ""; showAddPolicy = true },
                Modifier.weight(1f),
                onCard = true,
            )
        }
        Spacer(Modifier.height(8.dp))
        Note("自动归类：银行 / 支付 / 政务 → 不自动点击；电商 → 只跳过开屏；短视频 → 仅明确开屏按钮；其余 → 开屏 + 推广弹窗。")
        Spacer(Modifier.height(6.dp))
        Note("逐应用的开关、保护名单、最近使用与导入导出在侧栏「应用规则」页；这里保留常用预置的快捷入口。")
        Spacer(Modifier.height(12.dp))
        SectionLabel("猜测白名单（按应用）")
        Note("猜测有风险（普通设置页右上角的「去设置」长得一模一样，真机上被点掉过），所以默认谁都不猜；放行的应用才开放四个角，每窗口最多两次，仍走完整判定与点后复核。")
        Spacer(Modifier.height(8.dp))
        ToggleLine(
            "允许在名单内猜测",
            "关掉后名单里的应用也不再猜；名单外的应用无论开关如何都不猜",
            geoTap,
        ) { geoTap = it; prefs.skipGeoTap = it }
        guessApps.sorted().forEach { pkg ->
            RuleRow(SkipPolicyStore.displayName(ctx, pkg)) {
                prefs.removeGuessApp(pkg)
                guessApps = prefs.guessApps
            }
        }
        if (guessApps.isEmpty()) {
            Note("名单为空：目前没有任何应用允许猜测，遇到自绘跳过按钮会漏掉。")
        }
        Spacer(Modifier.height(6.dp))
        ActionButton(
            "＋ 放行一个应用",
            { guessQuery = ""; showAddGuess = true },
            Modifier.fillMaxWidth(),
            onCard = true,
        )
        Spacer(Modifier.height(6.dp))
        Note("只在「按文案怎么都点不掉」的应用上加；加完拿它冷启动几次，确认点的是跳过而不是别的按钮。")
    }
    Spacer(Modifier.height(12.dp))

    // 高级项拆成三张可折叠小卡：默认都收起，只留一句「是什么」，需要时再展开。
    FoldCard(
        title = "点得准一点",
        note = "手势兜底 · 按 id 直取 · 圆形倒计时",
        open = advancedTap,
        onToggle = { advancedTap = !advancedTap },
    ) {
        ToggleLine(
            "手势点击兜底",
            "控件自身点不动时，按坐标补一次手势点击；仍然走原来的广告判定与二次验证",
            gestureFallback,
        ) { gestureFallback = it; prefs.gestureFallback = it }
        ToggleLine(
            "按 id 直取跳过按钮",
            "记住上次点中的控件 id，下次开屏直接定位它，不再遍历整棵节点树（约 110ms）；" +
                "取到的仍是真节点，判定与二次验证一步不少。异常时关掉即回到完整扫描",
            fastPath,
        ) { fastPath = it; prefs.skipFastPath = it }
        ToggleLine(
            "记忆加速",
            "记住上次点中跳过按钮的位置，开屏窗口一到先按坐标点一次，" +
                "省掉 220~260ms 的整树遍历。点空会被效果复核发现并退回完整扫描；" +
                "广告换了模板、位置不稳时，关掉它更稳",
            memoryAccel,
        ) { memoryAccel = it; prefs.memoryAccel = it }
        ToggleLine(
            "识别圆形倒计时按钮",
            "开屏角落只有「3」「3s」的圆形跳过按钮，按内置强信号识别；不是自绘坐标点击",
            roundCountdown,
        ) { roundCountdown = it; prefs.roundCountdown = it }

        
    }
    Spacer(Modifier.height(12.dp))
    FoldCard(
        title = "提示与保活",
        note = "成功提示、两处文案、隐藏最近任务",
        open = advancedNotice,
        onToggle = { advancedNotice = !advancedNotice },
    ) {
        ToggleLine(
            "跳过成功时轻提示",
            "成功点击后弹一条短提示；观察模式只识别不点击，也不弹提示",
            skipToast,
        ) { skipToast = it; prefs.skipToast = it }
        LongPressLine(
            title = "提示语文案",
            value = if (toastText.isBlank()) AppPrefs.DEFAULT_SKIP_TOAST else toastText,
            hint = "长按此行修改（最多 40 字）",
            onLongClick = { toastInput = toastText; showToastEdit = true },
            onHintTap = { message = "长按这一行即可修改提示语" },
        )
        LongPressLine(
            title = "保活通知文案",
            value = "${guardTitle.ifBlank { SkipGuardService.DEFAULT_TITLE }} · " +
                guardText.ifBlank { SkipGuardService.DEFAULT_TEXT },
            hint = "长按此行修改标题与正文；前台服务已在运行，无需另开开关",
            onLongClick = {
                guardTitleInput = guardTitle
                guardTextInput = guardText
                showGuardEdit = true
            },
            onHintTap = { message = "长按这一行即可修改保活通知文案" },
        )
        ToggleLine(
            "隐藏最近任务卡片",
            "在最近任务里不显示本应用；桌面图标、通知、前台服务与无障碍授权都不受影响",
            hideRecents,
        ) {
            hideRecents = it
            prefs.hideFromRecents = it
            RecentsVisibility.apply(ctx, it)
        }

        
    }
    Spacer(Modifier.height(12.dp))
    FoldCard(
        title = "附加动作与规则备份",
        note = "附加动作默认全关 · 安装拦截会点系统界面 · 备份只含规则",
        open = advancedExtra,
        onToggle = { advancedExtra = !advancedExtra },
    ) {
        ToggleLine(
            "自动关闭青少年模式弹窗",
            "同屏出现「青少年模式」提示、且只有一个「我知道了 / 关闭」按钮时才点；不会点「开启」类按钮",
            teenPopup,
        ) { teenPopup = it; prefs.teenPopup = it }
        ToggleLine(
            "微信自动查看原图",
            "只在微信图片预览页识别「查看原图」；按钮不在无障碍树里的版本，会按预览页结构在左下角兜底点一次并提示「已查看原图」。会消耗流量，按需开启",
            wechatOriginal,
        ) { wechatOriginal = it; prefs.wechatOriginal = it }
        ToggleLine(
            "发图时自动勾「原图」",
            "只在微信的发图选择页动作：看到底部那颗「原图」复选框没勾就勾上，已勾就不动。发出的是原件、更清晰，但流量和存储也更大",
            sendOriginal,
        ) { sendOriginal = it; prefs.wechatSendOriginal = it }
        ToggleLine(
            "拦截安装弹窗",
            "流氓 App 借应用商店的静默安装拉起确认框时，自动点「取消」。只认系统安装器，且同屏必须有「安装」按钮；你正常装 App 时也会被拦下，按需开启",
            blockInstall,
        ) { blockInstall = it; prefs.blockInstall = it }
        ToggleLine(
            "安装拦截测试模式",
            "反复测同一个 APK 时，取消按钮会被「同一控件最多点 2 次」挡住。打开后不受这条上限限制，方便连测；只影响安装拦截，300ms 冷却仍在。测完记得关掉",
            installTestMode,
        ) { installTestMode = it; prefs.installTestMode = it }
        Spacer(Modifier.height(4.dp))
        Note("这几项点的不是广告，走独立通道，但仍复用二次验证、冷却与每窗口点击上限；观察模式和设为「不自动点击」的应用一律不执行。安装拦截会点系统界面，默认关闭。")

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton(
                "导出规则",
                { adExportLauncher.launch("timeleak-ad-rules.json") },
                Modifier.weight(1f),
                onCard = true,
            )
            ActionButton(
                "导入规则",
                { adImportLauncher.launch(arrayOf("application/json", "*/*")) },
                Modifier.weight(1f),
                onCard = true,
            )
        }
        Spacer(Modifier.height(6.dp))
        Note("只含自定义规则正文与订阅地址，不含订阅缓存、应用策略、DNS 配置和任何记录。导入是替换：文件里没有的字段保留当前值；订阅正文请点上面的「立即更新」重新拉取。")
        Spacer(Modifier.height(6.dp))
        Note("开关改动会在下一次界面事件生效，不需要重启服务。")
    }
    Spacer(Modifier.height(12.dp))
    Card {
        Note("本能力通过 Android 无障碍服务实现，需要你授予「无障碍」权限。所有匹配都在你的手机上完成，不上传任何界面内容；今日计数只存在本机，不记录具体跳过什么。")
        Spacer(Modifier.height(6.dp))
        Note("小米 / 澎湃机型建议把 Time Leak 的省电策略设为「无限制」并允许自启动，否则后台被清理后无障碍服务会被系统挂起，跳过时好时坏。")
        Spacer(Modifier.height(6.dp))
        Note("只自动点击开屏广告和带明确广告信号的推广弹窗。信息流广告、激励视频、付费 / 下载广告以及认不出来的目标一律不点；宁可漏点，不可误点。")
    }
}
