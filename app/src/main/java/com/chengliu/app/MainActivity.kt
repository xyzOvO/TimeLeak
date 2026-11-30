package com.chengliu.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chengliu.app.core.AppPrefs
import com.chengliu.app.core.BlockLog
import com.chengliu.app.core.LocalVpnService
import com.chengliu.app.core.RecentsVisibility
import com.chengliu.app.core.SkipGuardService
import com.chengliu.app.core.Counters
import com.chengliu.app.core.VpnState
import com.chengliu.app.ui.AppDrawerContent
import com.chengliu.app.ui.ChengliuTheme
import com.chengliu.app.ui.DetailScreen
import com.chengliu.app.ui.HomeScreen
import com.chengliu.app.ui.LocalUi
import kotlinx.coroutines.launch

import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.FileProvider
import com.chengliu.app.BuildConfig
import com.chengliu.app.core.RunStats
import com.chengliu.app.core.SourceInfo
import com.chengliu.app.core.UpdateChecker
import com.chengliu.app.update.UpdateManager
import com.chengliu.app.update.UpdateVerifier
import com.chengliu.app.update.UpdateSharer
import com.chengliu.app.update.UpdateInfoParser
import com.chengliu.app.update.CheckResult
import com.chengliu.app.update.ReleaseInfo
import com.chengliu.app.update.VerifyFail
import com.chengliu.app.update.UpdateConfig
import android.widget.Toast
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import java.io.File
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var vpnLauncher: ActivityResultLauncher<Intent>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Counters.init(this)
        RunStats.init(this)
        // 进程被回收后用户重新打开 App，也要把跳过广告的前台保活补回来。
        SkipGuardService.ensure(this)
        // 最近任务隐藏是运行时设置，每次冷启动都要重新应用到本 task。
        RecentsVisibility.apply(this, AppPrefs(this).hideFromRecents)
        // 服务没启动时也要能显示规则来源（打开拦截记录页即是最新的一批规则）
        SourceInfo.refresh(this, AppPrefs(this))
        // 更新结果确认：只有实际版本变大才认定成功，未安装则清掉待确认标记，允许重新检查
        val bootPrefs = AppPrefs(this)
        if (bootPrefs.pendingUpdateCode > 0L) {
            if (BuildConfig.VERSION_CODE.toLong() >= bootPrefs.pendingUpdateCode) {
                bootPrefs.updateDismissedCode = 0L
            }
            bootPrefs.pendingUpdateCode = 0L
        }

        vpnLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                LocalVpnService.send(this, LocalVpnService.ACTION_START)
            } else {
                VpnState.setError("未获得 VPN 授权，过滤没有启动")
            }
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
        }

        setContent {
            val prefs = remember { AppPrefs(this) }
            var themeMode by remember { mutableStateOf(prefs.themeMode) }
            ChengliuTheme(mode = themeMode) {
                Surface(modifier = Modifier.fillMaxSize(), color = LocalUi.current.bg) {
                    AppRoot(
                        onToggle = ::toggleVpn,
                        themeMode = themeMode,
                        onThemeChange = {
                            themeMode = it
                            prefs.themeMode = it
                        },
                        appPrefs = prefs,
                    )
                }
            }
        }
    }

    private fun toggleVpn() {
        if (VpnState.running.value) {
            LocalVpnService.send(this, LocalVpnService.ACTION_STOP)
            return
        }
        val consent = VpnService.prepare(this)
        if (consent != null) {
            vpnLauncher.launch(consent)
        } else {
            LocalVpnService.send(this, LocalVpnService.ACTION_START)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(
    onToggle: () -> Unit,
    themeMode: String,
    onThemeChange: (String) -> Unit,
    appPrefs: AppPrefs,
) {
    val ui = LocalUi.current
    val context = LocalContext.current
    // rememberSaveable：切系统深色模式 / 改字体导致 Activity 重建时，
    // 用户不该被从「拦截记录」这类深层页面直接踢回首页。
    var page by rememberSaveable { mutableStateOf("home") }
    var showTheme by remember { mutableStateOf(false) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var updateUi by remember { mutableStateOf<UpdateUi>(UpdateUi.Hidden) }
    var updateJob by remember { mutableStateOf<Job?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    // 启动自动检查：延迟一点，避免阻塞首页首帧；24h 节流与「暂不更新」记忆都在 UpdateManager
    LaunchedEffect(Unit) {
        delay(1500L)
        if (!appPrefs.autoCheckUpdate) return@LaunchedEffect
        when (val r = UpdateManager.check(appPrefs, force = false)) {
            is CheckResult.Available -> {
                // 只有前台可见时才弹，避免用户切后台回来被弹窗吓一跳
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                    updateUi = UpdateUi.Available(r.info)
                }
            }
            else -> Unit
        }
    }

    fun shareOrCopy(info: ReleaseInfo) {
        val text = UpdateManager.shareText(info)
        if (!UpdateSharer.share(context, text)) {
            // 系统分享面板不可用，降级复制
            if (UpdateSharer.copy(context, info.downloadUrl)) toast("已复制下载链接") else toast("暂时无法分享")
        }
    }

    fun copyLink(info: ReleaseInfo) {
        if (UpdateSharer.copy(context, info.downloadUrl)) toast("已复制下载链接") else toast("下载地址不可用")
    }

    // 关闭弹窗时若还有任务在跑，必须先取消，否则下一次进度回调会把弹窗又弹回来
    fun dismissUpdate() {
        updateJob?.cancel()
        updateJob = null
        updateUi = UpdateUi.Hidden
    }

    val running by VpnState.running.collectAsState()
    val error by VpnState.error.collectAsState()
    val foreign by VpnState.foreign.collectAsState()
    val counts by Counters.today.collectAsState()
    val bypass by Counters.bypass.collectAsState()
    val recent by BlockLog.hits.collectAsState()

    fun closeDrawer() {
        scope.launch { drawerState.close() }
    }

    fun navigate(key: String) {
        page = key
        closeDrawer()
    }

    fun checkUpdate() {
        if (updateJob?.isActive == true) return
        updateJob = scope.launch {
            updateUi = UpdateUi.Checking
            val r = UpdateManager.check(appPrefs, force = true)
            // 用户可能在检查期间关掉了弹窗：别把结果再写回去
            if (updateUi !is UpdateUi.Checking) return@launch
            updateUi = when (r) {
                is CheckResult.Latest -> UpdateUi.Latest
                is CheckResult.Available -> UpdateUi.Available(r.info)
                is CheckResult.Error -> UpdateUi.Error(r.message)
                is CheckResult.Skipped -> return@launch
            }
        }
    }

    fun verifyFailText(f: VerifyFail): String = when (f) {
        VerifyFail.SHA_MISMATCH -> "下载文件校验失败（SHA-256 不匹配），已删除安装包"
        VerifyFail.PACKAGE_MISMATCH -> "安装包包名与当前应用不一致，已删除安装包"
        VerifyFail.VERSION_MISMATCH -> "安装包版本与服务器声明不一致，已删除安装包"
        VerifyFail.VERSION_NOT_NEWER -> "安装包并不比当前版本新，已删除安装包"
        VerifyFail.UNREADABLE -> "无法读取安装包信息，已删除安装包"
        VerifyFail.NONE -> "安装包校验失败，已删除安装包"
    }

    fun apkSize(done: Long, total: Long): Long = if (total > 0) total else done

    fun downloadAndInstall(info: ReleaseInfo) {
        if (updateJob?.isActive == true) return
        updateJob = scope.launch {
            updateUi = UpdateUi.Downloading(0, 0, 0L, 0L)
            val apk = UpdateManager.download(context, info) { done, total ->
                if (updateUi is UpdateUi.Downloading) {
                    updateUi = UpdateUi.Downloading(done, total, info.fileSize, apkSize(done, total))
                }
            }
            if (updateUi !is UpdateUi.Downloading) return@launch
            if (apk == null) {
                updateUi = UpdateUi.Error("下载失败，请检查网络后重试")
                return@launch
            }
            // 完整性 + 包名 + 目标版本 + 是否更新，四项全过才交给系统安装器
            val vr = UpdateVerifier.verifyApk(context, apk, info, BuildConfig.VERSION_CODE.toLong())
            if (!vr.ok) {
                runCatching { apk.delete() }
                updateUi = UpdateUi.VerifyFailed(verifyFailText(vr.fail))
                return@launch
            }
            // 再看一眼签名，读不到就放行交给系统；明确不一致才拦
            if (!UpdateChecker.signaturesMatch(context, apk.absolutePath)) {
                runCatching { apk.delete() }
                updateUi = UpdateUi.VerifyFailed("安装包签名与当前版本不一致，已停止安装")
                return@launch
            }
            appPrefs.pendingUpdateCode = info.versionCode
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            // 打开系统安装器后把 UI 收起；是否成功由下次启动的实际版本判定
            runCatching { context.startActivity(intent) }
            updateUi = UpdateUi.Hidden
        }
    }

    BackHandler(enabled = drawerState.isOpen || page != "home") {
        if (drawerState.isOpen) closeDrawer() else page = "home"
    }

    if (showTheme) {
        AlertDialog(
            onDismissRequest = { showTheme = false },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = { Text("外观", fontSize = 16.sp) },
            text = {
                Column {
                    listOf(
                        "system" to "跟随系统",
                        "light" to "浅色",
                        "dark" to "深色",
                    ).forEach { (key, label) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .clickable {
                                    onThemeChange(key)
                                    showTheme = false
                                },
                        ) {
                            RadioButton(
                                selected = themeMode == key,
                                onClick = {
                                    onThemeChange(key)
                                    showTheme = false
                                },
                            )
                            Text(label, fontSize = 14.sp, color = ui.text)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTheme = false }) { Text("关闭", color = ui.accent) }
            },
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = ui.bg,
                modifier = Modifier.width(280.dp),
            ) {
                AppDrawerContent(
                    current = page,
                    onNavigate = { navigate(it) },
                    onThemeClick = {
                        showTheme = true
                        closeDrawer()
                    },
                    onCheckUpdate = { checkUpdate() },
                )
            }
        },
    ) {
        when (page) {
            "home" -> HomeScreen(
                running = running,
                error = error,
                queries = counts.first,
                blocked = counts.second,
                bypass = bypass,
                foreign = foreign,
                recent = recent,
                onToggle = onToggle,
                onOpenMenu = { scope.launch { drawerState.open() } },
                onOpen = { page = it },
            )
            // key 让切页时整棵 DetailScreen 组合重建：顶层几十个 prefs 快照、
            // 弹窗输入与提示条都不会从上一页残留到这一页。
            else -> key(page) {
                DetailScreen(
                    section = page,
                    onBack = { page = "home" },
                    onCheckUpdate = { checkUpdate() },
                    onOpenSource = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(UpdateConfig.REPO_URL)),
                            )
                        }
                    },
                    onShareLink = {
                        val info = UpdateManager.cached(appPrefs)
                        if (info == null) {
                            // 缓存为空时按需请求一次（手动触发，不高频）
                            scope.launch {
                                when (val r = UpdateManager.check(appPrefs, force = true)) {
                                    is CheckResult.Available -> shareOrCopy(r.info)
                                    is CheckResult.Latest -> {
                                        val cached = UpdateManager.cached(appPrefs)
                                        if (cached != null) shareOrCopy(cached) else toast("暂时无法获取下载链接")
                                    }
                                    is CheckResult.Error -> toast("暂时无法获取下载链接")
                                    is CheckResult.Skipped -> Unit
                                }
                            }
                        } else {
                            shareOrCopy(info)
                        }
                    },
                    onCopyLink = {
                        val info = UpdateManager.cached(appPrefs)
                        if (info == null) {
                            scope.launch {
                                when (UpdateManager.check(appPrefs, force = true)) {
                                    is CheckResult.Available, is CheckResult.Latest -> {
                                        val cached = UpdateManager.cached(appPrefs)
                                        if (cached != null) copyLink(cached) else toast("暂时无法获取下载链接")
                                    }
                                    is CheckResult.Error -> toast("暂时无法获取下载链接")
                                    is CheckResult.Skipped -> Unit
                                }
                            }
                        } else {
                            copyLink(info)
                        }
                    },
                    autoCheck = appPrefs.autoCheckUpdate,
                    onAutoCheckChange = { appPrefs.autoCheckUpdate = it },
                )
            }
        }
    }

    if (updateUi !is UpdateUi.Hidden) {
        val s = updateUi
        AlertDialog(
            onDismissRequest = { dismissUpdate() },
            containerColor = ui.card,
            titleContentColor = ui.text,
            textContentColor = ui.text,
            title = {
                Text(
                    when (s) {
                        is UpdateUi.Checking -> "检查更新"
                        is UpdateUi.Latest -> "已是最新"
                        is UpdateUi.Available -> "发现新版本 v${s.info.version}"
                        is UpdateUi.Downloading -> "下载中"
                        is UpdateUi.Error -> "更新失败"
                        is UpdateUi.VerifyFailed -> "校验未通过"
                        else -> ""
                    },
                    fontSize = 16.sp, fontWeight = FontWeight.Medium,
                )
            },
            text = {
                when (s) {
                    is UpdateUi.Checking -> Text("正在连接更新服务器…", fontSize = 13.sp, color = ui.sub)
                    is UpdateUi.Latest -> Text("当前已是最新版本 ${UpdateConfig.APP_NAME} ${BuildConfig.VERSION_NAME}", fontSize = 13.sp, color = ui.sub)
                    is UpdateUi.Available -> Column {
                        Text("当前 ${BuildConfig.VERSION_NAME} → 最新 ${s.info.version}", fontSize = 12.sp, color = ui.accent)
                        if (s.info.changelog.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            s.info.changelog.forEach { Text("· $it", fontSize = 12.sp, color = ui.sub, lineHeight = 18.sp) }
                        }
                        Spacer(Modifier.height(8.dp))
                        val size = if (s.info.fileSize > 0) formatMB(s.info.fileSize) else "未知"
                        Text("安装包大小：$size", fontSize = 11.sp, color = ui.sub)
                        if (s.info.publishedAt.isNotEmpty()) {
                            Text("发布日期：${s.info.publishedAt}", fontSize = 11.sp, color = ui.sub)
                        }
                    }
                    is UpdateUi.Downloading -> Column {
                        val pct = if (s.total > 0) (s.done * 100 / s.total).toInt() else 0
                        LinearProgressIndicator(
                            { if (s.total > 0) (s.done.toFloat() / s.total).coerceIn(0f, 1f) else 0f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("${formatMB(s.done)} / ${formatMB(s.size)}  ($pct%)", fontSize = 12.sp, color = ui.sub)
                    }
                    is UpdateUi.Error -> Text(s.message, fontSize = 13.sp, color = ui.sub)
                    is UpdateUi.VerifyFailed -> Text(s.message, fontSize = 13.sp, color = ui.sub)
                    else -> {}
                }
            },
            confirmButton = {
                when (s) {
                    is UpdateUi.Available -> TextButton(onClick = { downloadAndInstall(s.info) }) {
                        Text("立即更新", color = ui.accent)
                    }
                    is UpdateUi.Error -> TextButton(onClick = { checkUpdate() }) {
                        Text("重试", color = ui.accent)
                    }
                    is UpdateUi.VerifyFailed -> TextButton(onClick = { checkUpdate() }) {
                        Text("重新下载", color = ui.accent)
                    }
                    is UpdateUi.Checking, is UpdateUi.Downloading ->
                        TextButton(onClick = { dismissUpdate() }) {
                            Text("取消", color = ui.sub)
                        }
                    else -> TextButton(onClick = { dismissUpdate() }) {
                        Text("关闭", color = ui.accent)
                    }
                }
            },
            dismissButton = when (s) {
                is UpdateUi.Available -> {
                    { Row {
                        TextButton(onClick = {
                            UpdateManager.dismiss(appPrefs, s.info.versionCode)
                            dismissUpdate()
                        }) { Text("暂不更新", color = ui.sub) }
                        TextButton(onClick = { shareOrCopy(s.info) }) { Text("分享链接", color = ui.accent) }
                    } }
                }
                is UpdateUi.Error, is UpdateUi.VerifyFailed -> {
                    { TextButton(onClick = {
                        UpdateManager.cached(appPrefs)?.let { shareOrCopy(it) } ?: toast("暂时无法获取下载链接")
                    }) { Text("分享链接", color = ui.accent) } }
                }
                else -> null
            },
        )
    }
}

/** 应用内「检测更新」的弹窗状态机。 */
private sealed interface UpdateUi {
    object Hidden : UpdateUi
    object Checking : UpdateUi
    object Latest : UpdateUi
    data class Available(val info: ReleaseInfo) : UpdateUi
    data class Downloading(val done: Long, val total: Long, val declared: Long, val size: Long) : UpdateUi
    data class Error(val message: String) : UpdateUi
    data class VerifyFailed(val message: String) : UpdateUi
}

private fun formatMB(bytes: Long): String {
    if (bytes <= 0) return "0.0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb < 1) "${bytes / 1024} KB" else String.format(Locale.ROOT, "%.1f MB", mb)
}
