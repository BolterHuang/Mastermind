package com.mastermind.dashboard.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mastermind.dashboard.BuildConfig
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.settings.AppSettings
import com.mastermind.dashboard.ui.theme.UiRefreshBus
import com.mastermind.dashboard.update.UpdateManager
import com.mastermind.dashboard.update.UpdateState
import com.mastermind.dashboard.work.Notifications
import com.mastermind.dashboard.work.WorkScheduler
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val PrefInsideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp)

@Composable
fun SettingsTab(showMessage: (String) -> Unit, bottomPadding: Dp = 0.dp, onOpenOnboarding: () -> Unit = {}) {
    val context = LocalContext.current
    val repo = MastermindApp.repository
    val settings = repo.settings
    val scope = rememberCoroutineScope()
    val scrollBehavior = MiuixScrollBehavior()
    var tick by remember { mutableIntStateOf(0) }
    val accounts by repo.accounts.collectAsState()
    var showClearDialog by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }

    fun update(block: () -> Unit) {
        block()
        tick++
    }
    @Suppress("UNUSED_VARIABLE") val unusedTick = tick

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        showMessage(if (granted) "通知权限已授予" else "未授予通知权限，可在系统设置中手动开启")
        update { }
    }

    val intervalPresets = listOf(1, 5, 15, 30, 60, 120)
    val intervalLabels = intervalPresets.map {
        when (it) {
            1 -> "1 分钟（耗电较高）"
            5 -> "5 分钟（较耗电）"
            15, 30 -> "$it 分钟（省电推荐）"
            else -> "$it 分钟"
        }
    } + "自定义…"
    val currentInterval = settings.refreshIntervalMinutes
    val intervalSelectedIndex = intervalPresets.indexOf(currentInterval).let { if (it >= 0) it else intervalPresets.size }
    val checkinTimeText = settings.autoCheckinTimeText()
    var showCustomIntervalDialog by remember { mutableStateOf(false) }
    var customIntervalText by remember { mutableStateOf("") }
    var customIntervalError by remember { mutableStateOf<String?>(null) }
    var showCheckinTimeDialog by remember { mutableStateOf(false) }
    var checkinHourText by remember { mutableStateOf("") }
    var checkinMinuteText by remember { mutableStateOf("") }
    var checkinTimeError by remember { mutableStateOf<String?>(null) }
    val themeIndex = AppSettings.THEME_MODES.indexOf(settings.themeMode).coerceAtLeast(0)

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = "设置",
                largeTitle = "设置",
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp, bottom = bottomPadding + 28.dp,
                ),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp),
            ) {
                item { SmallTitle("刷新设置") }
                item {
                    GroupCard(
                        items = listOf(
                            {
                                OverlayDropdownPreference(
                                    title = "自动刷新周期",
                                    summary = if (intervalSelectedIndex == intervalPresets.size) {
                                        "每 ${formatRefreshInterval(currentInterval)}（自定义）· 后台定时刷新"
                                    } else {
                                        "每 ${formatRefreshInterval(currentInterval)} · 后台定时刷新（可自定义）"
                                    },
                                    items = intervalLabels,
                                    selectedIndex = intervalSelectedIndex,
                                    insideMargin = PrefInsideMargin,
                                    onSelectedIndexChange = { idx ->
                                        if (idx == intervalPresets.size) {
                                            customIntervalText = currentInterval.toString()
                                            customIntervalError = null
                                            showCustomIntervalDialog = true
                                        } else {
                                            val minutes = intervalPresets.getOrElse(idx) { 30 }
                                            update {
                                                settings.refreshIntervalMinutes = minutes
                                                WorkScheduler.reschedule(context)
                                            }
                                            showMessage("刷新周期已设为每 ${formatRefreshInterval(minutes)}")
                                        }
                                    },
                                )
                            },
                            {
                                SwitchPreference(
                                    title = "仅在 Wi-Fi 下刷新",
                                    summary = "使用移动网络时不自动请求",
                                    checked = settings.wifiOnly,
                                    insideMargin = PrefInsideMargin,
                                    onCheckedChange = { checked ->
                                        update {
                                            settings.wifiOnly = checked
                                            WorkScheduler.reschedule(context)
                                        }
                                    },
                                )
                            },
                            {
                                ArrowPreference(
                                    title = if (refreshing) "正在刷新…" else "立即刷新全部账号",
                                    summary = "共 ${accounts.count { it.enabled }} 个启用账号",
                                    enabled = !refreshing,
                                    insideMargin = PrefInsideMargin,
                                    onClick = {
                                        if (!refreshing) {
                                            refreshing = true
                                            scope.launch {
                                                try {
                                                    val results = repo.refreshAll(force = true)
                                                    showMessage("已刷新 ${results.size} 个账号")
                                                } finally {
                                                    refreshing = false
                                                }
                                            }
                                        }
                                    },
                                )
                            },
                        ),
                    )
                }

                item { SmallTitle("自动签到") }
                item {
                    GroupCard(
                        items = listOf(
                            {
                                ArrowPreference(
                                    title = "每天自动签到时间",
                                    summary = "每天 $checkinTimeText · 需在账号编辑页开启自动签到",
                                    insideMargin = PrefInsideMargin,
                                    onClick = {
                                        checkinHourText = settings.autoCheckinHour.toString()
                                        checkinMinuteText = settings.autoCheckinMinute.toString().padStart(2, '0')
                                        checkinTimeError = null
                                        showCheckinTimeDialog = true
                                    },
                                )
                            },
                        ),
                    )
                }

                item { SmallTitle("预警与通知") }
                item {
                    val notifItems = mutableListOf<@Composable () -> Unit>()
                    notifItems += {
                        SwitchPreference(
                            title = "额度预警通知",
                            summary = "积分或金额低于账号预警阈值时推送预警（支持 Live Updates 时同步发实时动态卡）；阈值在各账号编辑页单独设置，留空不提醒",
                            checked = settings.notificationsEnabled,
                            insideMargin = PrefInsideMargin,
                            onCheckedChange = { checked ->
                                update { settings.notificationsEnabled = checked }
                            },
                        )
                    }
                    notifItems += {
                        ArrowPreference(
                            title = "系统通知权限",
                            summary = if (Notifications.canPost(context)) "已允许" else "未开启，点击申请",
                            insideMargin = PrefInsideMargin,
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notifPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    openAppDetails(context)
                                }
                            },
                        )
                    }
                    if (Notifications.isLiveUpdateCapableDevice(context)) {
                        notifItems += {
                            ArrowPreference(
                                title = "实时动态（Live Updates）权限",
                                summary = if (Notifications.canPostLiveUpdate(context)) "已允许：签到进行中与完成摘要将在状态栏/锁屏实时展示" else "未开启或未允许，点击前往系统设置开启（未开启时自动发普通横幅通知）",
                                insideMargin = PrefInsideMargin,
                                onClick = { Notifications.openLiveUpdateSettings(context) },
                            )
                        }
                        notifItems += {
                            ArrowPreference(
                                title = "发送测试实时动态卡片",
                                summary = "立即发一张测试卡（保留 3 分钟），查看状态栏胶囊是否出现",
                                insideMargin = PrefInsideMargin,
                                onClick = {
                                    val ok = Notifications.postTestLiveCard(context)
                                    showMessage(
                                        if (ok) "测试实时动态卡片已发送，请看状态栏胶囊或锁屏顶部"
                                        else "未能发送：请确认普通通知权限与上方「实时动态」权限均已开启",
                                    )
                                },
                            )
                        }
                    }
                    GroupCard(items = notifItems)
                }

                item { SmallTitle("外观") }
                item {
                    GroupCard(
                        items = listOf(
                            {
                                OverlayDropdownPreference(
                                    title = "主题模式",
                                    summary = "Miuix 主题，支持壁纸 Monet 取色",
                                    items = AppSettings.THEME_MODE_LABELS,
                                    selectedIndex = themeIndex,
                                    insideMargin = PrefInsideMargin,
                                    onSelectedIndexChange = { idx ->
                                        update {
                                            settings.themeMode = AppSettings.THEME_MODES.getOrElse(idx) { "System" }
                                            UiRefreshBus.bumpTheme()
                                        }
                                    },
                                )
                            },
                            {
                                SwitchPreference(
                                    title = "Monet 使用图标蓝种子色",
                                    summary = "关闭后 Monet 完全跟随系统壁纸颜色",
                                    checked = settings.useKeyColor,
                                    insideMargin = PrefInsideMargin,
                                    onCheckedChange = { checked ->
                                        update {
                                            settings.useKeyColor = checked
                                            UiRefreshBus.bumpTheme()
                                        }
                                    },
                                )
                            },
                        ),
                    )
                }

                item { SmallTitle("后台保活") }
                item {
                    GroupCard(
                        items = listOf(
                            {
                                ArrowPreference(
                                    title = "权限引导（通知 / 自启动）",
                                    summary = "重新打开首次启动引导页：开启通知权限、自启动与实时动态",
                                    insideMargin = PrefInsideMargin,
                                    onClick = onOpenOnboarding,
                                )
                            },
                            {
                                ArrowPreference(
                                    title = "打开系统应用信息页",
                                    summary = "建议允许自启动并关闭电池优化",
                                    insideMargin = PrefInsideMargin,
                                    onClick = {
                                        openAppDetails(context)
                                        showMessage("请在本页允许自启动并关闭省电限制")
                                    },
                                )
                            },
                        ),
                    )
                }

                item { SmallTitle("凭据与数据") }
                item {
                    GroupCard(
                        items = listOf(
                            {
                                ArrowPreference(
                                    title = "清除所有凭据",
                                    summary = "清除加密 Key / Cookie / PAT，保留账号配置",
                                    insideMargin = PrefInsideMargin,
                                    onClick = { showClearDialog = true },
                                )
                            },
                            {
                                ArrowPreference(
                                    title = "导出非敏感配置备份",
                                    summary = "不含密钥与 Cookie 的配置 JSON 复制到剪贴板",
                                    insideMargin = PrefInsideMargin,
                                    onClick = {
                                        val json = repo.exportConfigJson()
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        cm?.setPrimaryClip(ClipData.newPlainText("Mastermind 配置备份", json))
                                        showMessage("已复制到剪贴板（不含任何凭据）")
                                    },
                                )
                            },
                        ),
                    )
                }

                item { SmallTitle("应用更新") }
                item {
                    val collected by UpdateManager.state.collectAsState()
                    val s = collected
                    val title = when (s) {
                        is UpdateState.Checking -> "正在检查更新…"
                        is UpdateState.Downloading -> "正在下载 v${s.version} · ${(s.progress * 100).toInt()}%"
                        is UpdateState.ReadyToInstall -> "新版本 v${s.version} 已下载，点击安装"
                        is UpdateState.UpToDate -> "已是最新版本"
                        is UpdateState.Failed -> "检查更新失败，点击重试"
                        UpdateState.Idle -> "检查更新"
                    }
                    val summary = when (s) {
                        is UpdateState.Checking -> "当前版本 v${BuildConfig.VERSION_NAME} · 正在连接 GitHub Releases"
                        is UpdateState.Downloading -> {
                            val got = if (s.totalBytes > 0) {
                                "%.1f / %.1f MB".format(s.receivedBytes / 1048576.0, s.totalBytes / 1048576.0)
                            } else {
                                "%.1f MB".format(s.receivedBytes / 1048576.0)
                            }
                            "当前版本 v${BuildConfig.VERSION_NAME} · 正在通过 gh-proxy.com 下载（$got）"
                        }
                        is UpdateState.ReadyToInstall ->
                            "当前版本 v${BuildConfig.VERSION_NAME} → v${s.version} · ${formatApkSize(s.sizeBytes)} · 点击唤起安装"
                        is UpdateState.UpToDate ->
                            "当前版本 v${BuildConfig.VERSION_NAME} · GitHub 最新发布 ${s.latestTag}"
                        is UpdateState.Failed ->
                            "当前版本 v${BuildConfig.VERSION_NAME} · ${s.message}"
                        UpdateState.Idle ->
                            "当前版本 v${BuildConfig.VERSION_NAME} · 启动时自动检测 GitHub 最新版本，发现新版自动下载"
                    }
                    GroupCard(
                        items = listOf(
                            {
                                ArrowPreference(
                                    title = title,
                                    summary = summary,
                                    enabled = s !is UpdateState.Checking && s !is UpdateState.Downloading,
                                    insideMargin = PrefInsideMargin,
                                    onClick = {
                                        when (s) {
                                            is UpdateState.ReadyToInstall -> {
                                                if (!UpdateManager.install(context, s.apkPath)) {
                                                    showMessage("请先在系统页面允许 Mastermind 安装未知应用，返回后再点安装")
                                                }
                                            }
                                            else -> UpdateManager.checkNow(context)
                                        }
                                    },
                                )
                            },
                        ),
                    )
                }

                item { SmallTitle("关于") }
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(16.dp),
                    ) {
                        Text(
                            "Mastermind  v${BuildConfig.VERSION_NAME} · UI by Miuix",
                            style = MiuixTheme.textStyles.body1,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                        Text(
                            "纯本地运行的 AI 额度与积分看板。部分平台使用只读网页会话或非公开接口，接口变动可能影响解析；凭据仅经 Android Keystore 加密保存在本机，不上传任何第三方服务器。",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            OverlayDialog(
                show = showClearDialog,
                title = "确认清除所有凭据？",
                summary = "清除后各账号需要重新填写 Key 或在 App 内重新登录；已保存的余额快照会标记为需授权。账号配置、刷新周期等设置保留。",
                onDismissRequest = { showClearDialog = false },
            ) {
                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                    TextButton(
                        text = "取消",
                        onClick = { showClearDialog = false },
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            showClearDialog = false
                            scope.launch {
                                repo.clearAllCredentials()
                                showMessage("已清除所有凭据")
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text("确认清除")
                    }
                }
            }

            OverlayDialog(
                show = showCustomIntervalDialog,
                title = "自定义自动刷新周期",
                summary = "输入 ${AppSettings.MIN_REFRESH_MINUTES}–${AppSettings.MAX_REFRESH_MINUTES} 之间的分钟数（最短 ${AppSettings.MIN_REFRESH_MINUTES} 分钟，最长 7 天；息屏省电模式下系统可能延后执行）",
                onDismissRequest = { showCustomIntervalDialog = false },
            ) {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                    MiuixInput(
                        label = "刷新间隔（分钟）",
                        value = customIntervalText,
                        placeholder = "例如 45",
                        numberLike = true,
                        onValueChange = { raw ->
                            customIntervalText = raw.filter { it.isDigit() }.take(5)
                            customIntervalError = null
                        },
                    )
                    customIntervalError?.let { err ->
                        Text(
                            err,
                            style = MiuixTheme.textStyles.footnote2,
                            color = com.mastermind.dashboard.ui.theme.AppColors.Danger,
                            modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                        )
                    }
                    Row(
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        TextButton(
                            text = "取消",
                            onClick = { showCustomIntervalDialog = false },
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = {
                                val minutes = customIntervalText.trim().toIntOrNull()
                                when {
                                    minutes == null -> customIntervalError = "请输入数字"
                                    minutes < AppSettings.MIN_REFRESH_MINUTES -> customIntervalError = "最短 ${AppSettings.MIN_REFRESH_MINUTES} 分钟"
                                    minutes > AppSettings.MAX_REFRESH_MINUTES -> customIntervalError = "最长 ${AppSettings.MAX_REFRESH_MINUTES} 分钟（7 天）"
                                    else -> {
                                        showCustomIntervalDialog = false
                                        update {
                                            settings.refreshIntervalMinutes = minutes
                                            WorkScheduler.reschedule(context)
                                        }
                                        showMessage("刷新周期已设为每 ${formatRefreshInterval(minutes)}")
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) {
                            Text("确定")
                        }
                    }
                }
            }

            OverlayDialog(
                show = showCheckinTimeDialog,
                title = "每天自动签到时间",
                summary = "到达设定时间后，为所有已开启「自动签到」的账号执行签到（系统省电策略可能带来几分钟延迟）",
                onDismissRequest = { showCheckinTimeDialog = false },
            ) {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                        MiuixInput(
                            label = "小时（0–23）",
                            value = checkinHourText,
                            placeholder = "8",
                            numberLike = true,
                            modifier = Modifier.weight(1f),
                            onValueChange = { raw ->
                                checkinHourText = raw.filter { it.isDigit() }.take(2)
                                checkinTimeError = null
                            },
                        )
                        MiuixInput(
                            label = "分钟（0–59）",
                            value = checkinMinuteText,
                            placeholder = "00",
                            numberLike = true,
                            modifier = Modifier.weight(1f),
                            onValueChange = { raw ->
                                checkinMinuteText = raw.filter { it.isDigit() }.take(2)
                                checkinTimeError = null
                            },
                        )
                    }
                    checkinTimeError?.let { err ->
                        Text(
                            err,
                            style = MiuixTheme.textStyles.footnote2,
                            color = com.mastermind.dashboard.ui.theme.AppColors.Danger,
                            modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                        )
                    }
                    Row(
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        TextButton(
                            text = "取消",
                            onClick = { showCheckinTimeDialog = false },
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = {
                                val hour = checkinHourText.trim().toIntOrNull()
                                val minute = checkinMinuteText.trim().toIntOrNull()
                                when {
                                    hour == null || minute == null -> checkinTimeError = "请输入数字"
                                    hour !in 0..23 -> checkinTimeError = "小时需在 0–23 之间"
                                    minute !in 0..59 -> checkinTimeError = "分钟需在 0–59 之间"
                                    else -> {
                                        showCheckinTimeDialog = false
                                        update {
                                            settings.autoCheckinHour = hour
                                            settings.autoCheckinMinute = minute
                                            WorkScheduler.reschedule(context)
                                        }
                                        showMessage("自动签到时间已设为每天 ${"%02d:%02d".format(hour, minute)}")
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) {
                            Text("确定")
                        }
                    }
                }
            }
        }
    }
}

/** 刷新周期文案：<60 分钟显示分钟，整小时显示小时，整点天显示天，其余混合显示。 */
private fun formatRefreshInterval(minutes: Int): String {
    if (minutes < 60) return "$minutes 分钟"
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours % 24 == 0 && rest == 0 -> "${hours / 24} 天"
        rest == 0 -> "$hours 小时"
        hours % 24 == 0 -> "${hours / 24} 天 $rest 分钟"
        else -> "$hours 小时 $rest 分钟"
    }
}

private fun openAppDetails(context: Context) {
    runCatching {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.onFailure {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
