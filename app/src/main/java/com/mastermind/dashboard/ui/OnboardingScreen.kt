package com.mastermind.dashboard.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mastermind.dashboard.R
import com.mastermind.dashboard.ui.theme.AppColors
import com.mastermind.dashboard.work.Notifications
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 首次安装引导页：引导用户开启通知权限、允许自启动/后台运行；Android 16+ 设备额外引导开启实时动态权限。
 * 设置 → 后台保活 → 权限引导 可重新打开本页。
 */
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var notificationsGranted by remember { mutableStateOf(Notifications.canPost(context)) }
    var liveGranted by remember { mutableStateOf(Notifications.canPostLiveUpdate(context)) }
    var liveCapable by remember { mutableStateOf(Notifications.isLiveUpdateCapableDevice(context)) }
    var autostartOpened by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsGranted = granted || Notifications.canPost(context)
    }

    // 从系统设置页返回时刷新各项权限状态
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsGranted = Notifications.canPost(context)
                liveGranted = Notifications.canPostLiveUpdate(context)
                liveCapable = Notifications.isLiveUpdateCapableDevice(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(top = 26.dp, bottom = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painter = painterResource(R.mipmap.ic_launcher),
                contentDescription = "Mastermind 图标",
                modifier = Modifier
                    .size(84.dp)
                    .clip(RoundedCornerShape(22.dp)),
            )
            Spacer(Modifier.height(16.dp))
            Text(
                "欢迎使用 Mastermind",
                style = MiuixTheme.textStyles.title1,
                color = MiuixTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "花半分钟完成下面几项设置，让后台自动刷新、自动签到与额度预警稳定运行。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Spacer(Modifier.height(22.dp))

            OnboardingStepCard(
                index = 1,
                title = "开启通知权限",
                description = "用于在余额或积分低于阈值时发送预警通知，以及接收自动签到结果与实时动态提醒。",
                done = notificationsGranted,
                doneLabel = "已开启",
                todoLabel = "未开启",
                actionLabel = if (notificationsGranted) "打开系统通知设置" else "开启通知权限",
                onAction = {
                    if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        openAppNotificationSettings(context)
                    }
                },
            )
            Spacer(Modifier.height(12.dp))
            OnboardingStepCard(
                index = 2,
                title = "允许自启动与后台运行",
                description = "在系统设置中允许 Mastermind 自启动，并建议关闭电池优化与省电限制，避免定时刷新和自动签到被系统拦截。",
                done = autostartOpened,
                doneLabel = "已前往设置",
                todoLabel = "待设置",
                actionLabel = "打开自启动设置",
                onAction = {
                    autostartOpened = true
                    openAutostartSettings(context)
                },
                secondaryLabel = "打开应用信息页（省电策略）",
                onSecondary = {
                    autostartOpened = true
                    openAppDetailsSettings(context)
                },
            )
            if (liveCapable) {
                Spacer(Modifier.height(12.dp))
                OnboardingStepCard(
                    index = 3,
                    title = "开启实时动态（Live Updates）",
                    description = if (liveGranted) {
                        "系统已允许 Mastermind 发布实时动态卡片，低阈值预警与签到过程会实时展示。"
                    } else {
                        "允许 Mastermind 发布实时动态卡片；未开启时将以普通横幅通知发送低阈值预警与签到结果。"
                    },
                    done = liveGranted,
                    doneLabel = "已允许",
                    todoLabel = "未允许",
                    actionLabel = if (liveGranted) "打开系统实时动态设置" else "开启实时动态权限",
                    onAction = { Notifications.openLiveUpdateSettings(context) },
                )
            }

            Spacer(Modifier.height(26.dp))
            Button(
                onClick = onDone,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text("开始使用 Mastermind", style = MiuixTheme.textStyles.button)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "之后可随时在「设置 → 后台保活 → 权限引导」重新打开本页",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun OnboardingStepCard(
    index: Int,
    title: String,
    description: String,
    done: Boolean,
    doneLabel: String,
    todoLabel: String,
    actionLabel: String,
    onAction: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (done) AppColors.Good else MiuixTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (done) "✓" else index.toString(),
                        color = Color.White,
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    title,
                    style = MiuixTheme.textStyles.subtitle,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (done) AppColors.Good.copy(alpha = 0.14f) else MiuixTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        if (done) doneLabel else todoLabel,
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (done) AppColors.Good else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Text(
                description,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Button(
                onClick = onAction,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(actionLabel, style = MiuixTheme.textStyles.button)
            }
            if (secondaryLabel != null && onSecondary != null) {
                TextButton(
                    text = secondaryLabel,
                    onClick = onSecondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** 打开系统应用通知设置页。 */
fun openAppNotificationSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val ok = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
        if (ok) return
    }
    openAppDetailsSettings(context)
}

/** 打开系统应用信息页。 */
fun openAppDetailsSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * 尝试打开各厂商的自启动管理页（优先小米 / 澎湃 OS），都不存在时退回系统应用信息页。
 */
fun openAutostartSettings(context: Context) {
    val candidates = listOf(
        Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
        Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
        Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartNewActivity")),
        Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")),
        Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
        Intent().setComponent(ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity")),
        Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")),
        Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")),
        Intent().setComponent(ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")),
    )
    for (intent in candidates) {
        val ok = runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (ok) return
    }
    openAppDetailsSettings(context)
}
