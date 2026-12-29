package com.mastermind.dashboard.work

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mastermind.dashboard.MainActivity
import com.mastermind.dashboard.R
import java.math.BigDecimal

/** 一次自动签到的展示数据（由 AutoCheckinWorker 组装）。 */
data class CheckinResultUi(
    val accountName: String,
    val success: Boolean,
    val message: String,
    val balanceText: String? = null,
)

object Notifications {
    const val CHANNEL_ALERTS = "mastermind_alerts_v3"
    const val CHANNEL_CHECKIN_RESULT = "mastermind_checkin_result_v2"

    /** Live Updates 专用渠道：IMPORTANCE_DEFAULT（高于 MIN，且进度刷新不反复弹横幅响铃） */
    const val CHANNEL_LIVE = "mastermind_live_updates"
    const val NOTIFY_ID_AUTO_CHECKIN = 4201
    const val NOTIFY_ID_MANUAL_CHECKIN = 4202

    /** 实时动态（Live Updates）专用通知 ID：与常驻普通结果通知分开，互不覆盖 */
    private const val NOTIFY_ID_CHECKIN_LIVE = 20261226

    /** 低阈值预警横幅通知 ID：独立于签到与实时动态卡片，首次触发一定会响铃/弹横幅 */
    const val NOTIFY_ID_LOW_BALANCE = 20261227

    /** 低阈值预警的短时实时动态卡片 ID：与主横幅分开，自动超时撤下不占常驻位 */
    private const val NOTIFY_ID_LOW_LIVE = 20261228

    // 旧版「积分守护」与旧预警渠道：升级后自动清理
    private const val LEGACY_CHANNEL_ALERTS = "mastermind_alerts"
    private const val LEGACY_CHANNEL_ALERTS_V2 = "mastermind_alerts_v2"
    private const val LEGACY_CHANNEL_CHECKIN = "mastermind_checkin"
    private const val LEGACY_CHANNEL_GUARD = "mastermin_points_guard"
    private const val LEGACY_NOTIFY_ID_GUARD = 20261225

    /** 签到结果 Live 卡保留 5 分钟（原先 15 秒用户根本来不及看就被系统撤掉） */
    private const val CHECKIN_LIVE_TIMEOUT_MS = 5 * 60_000L
    private const val CHECKIN_PROGRESS_MAX_MS = 10 * 60_000L
    private const val TEST_LIVE_TIMEOUT_MS = 3 * 60_000L
    private const val NOTIFY_ID_TEST_LIVE = 20261229

    /** API 36.1（Android 16 QPR1）起才有 setRequestPromotedOngoing；36.0 初版调用会抛 NoSuchMethodError，须用反射判断 */
    private val isPromotedMethodSupported: Boolean by lazy {
        runCatching {
            Notification.Builder::class.java.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
            true
        }.getOrDefault(false)
    }

    /** 直接读取运行时 Flags.uiRichOngoing()（与 AOSP hasPromotableCharacteristics() 使用的判断完全一致） */
    private val uiRichOngoingFlag: Boolean? by lazy {
        runCatching {
            Class.forName("android.app.flags.Flags").getMethod("uiRichOngoing").invoke(null) as? Boolean
        }.getOrNull()
    }

    /** true = Android 16 QPR1+ 新模型（requestPromotedOngoing + 禁止彩色）；false = 初版旧模型（要求彩色 ongoing 卡片） */
    private fun useModernLiveModel(): Boolean = uiRichOngoingFlag ?: isPromotedMethodSupported

    const val ACTION_PAUSE_AUTO_CHECKIN = "com.mastermind.dashboard.action.PAUSE_AUTO_CHECKIN"

    private val channelsCreated = java.util.concurrent.atomic.AtomicBoolean(false)

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!channelsCreated.compareAndSet(false, true)) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "额度预警", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "余额/积分低于阈值或授权过期时提醒（高重要度横幅 + 响铃振动）"
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setShowBadge(true)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_CHECKIN_RESULT, "自动签到结果提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "自动签到完成后的结果通知（横幅提醒 + 通知栏留档）"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_LIVE, "实时动态卡片", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "签到进行中的进度卡片（展示在状态栏胶囊与锁屏置顶，进度更新不重复响铃）"
                setShowBadge(false)
            },
        )
        runCatching { manager.deleteNotificationChannel(LEGACY_CHANNEL_GUARD) }
        runCatching { manager.deleteNotificationChannel(LEGACY_CHANNEL_ALERTS) }
        runCatching { manager.deleteNotificationChannel(LEGACY_CHANNEL_ALERTS_V2) }
        runCatching { manager.deleteNotificationChannel(LEGACY_CHANNEL_CHECKIN) }
        runCatching { manager.cancel(LEGACY_NOTIFY_ID_GUARD) }
    }

    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    /**
     * 系统是否具备 Live Updates 框架能力：
     * 原生 AOSP Live Updates 正式随 Android 16 QPR1（API 36.1）开放；Android 16 初版（36.0）部分构建连
     * POST_PROMOTED_NOTIFICATIONS 权限都未定义，若只按 SDK>=36 判断会误报「已允许」但系统永不提升。
     */
    fun isLiveUpdateCapableDevice(context: Context? = null): Boolean {
        if (Build.VERSION.SDK_INT < 36) return false
        if (isPromotedMethodSupported || uiRichOngoingFlag == true) return true
        return runCatching {
            context?.packageManager?.getPermissionInfo("android.permission.POST_PROMOTED_NOTIFICATIONS", 0)
            context != null
        }.getOrDefault(false)
    }

    /**
     * 当前是否已获允许发布 Live Updates（实时动态）。
     * 必须同时满足：系统支持 Live Updates 框架 + 普通通知权限已授予 + canPostPromotedNotifications() 为 true。
     */
    fun canPostLiveUpdate(context: Context): Boolean {
        if (!isLiveUpdateCapableDevice(context)) return false
        if (!canPost(context)) return false
        return runCatching {
            NotificationManagerCompat.from(context).canPostPromotedNotifications()
        }.getOrDefault(false)
    }

    fun openLiveUpdateSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= 36) {
            val ok = runCatching {
                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.isSuccess
            if (ok) return
        }
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** 普通一次性通知（授权过期提醒等）。 */
    fun notify(context: Context, id: Int, title: String, text: String, channel: String = CHANNEL_ALERTS) {
        if (!canPost(context)) return
        ensureChannels(context)
        val pi = openAppIntent(context, tab = null, accountId = null, requestCode = id)
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
    }

    // ---------------- 低阈值预警（Live Updates 优先 + 普通高重要度横幅兜底，独立 ID） ----------------

    data class LowBalanceItem(
        val accountId: String,
        val label: String,
        val amount: String,
        val threshold: String,
        val unit: String,
        val metricLabel: String,
    )

    /** 查询低阈值预警通知当前是否仍在通知栏（用于判断用户是否已手动划掉）。 */
    fun isLowBalanceCardActive(context: Context): Boolean {
        return runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return true
            manager.activeNotifications.any { it.id == NOTIFY_ID_LOW_BALANCE }
        }.getOrDefault(true)
    }

    /**
     * 推送当前所有低于阈值账号的聚合预警；items 为空时静默撤下预警卡与实时动态卡。
     * 关键修复：永远先发送 IMPORTANCE_HIGH 普通横幅通知（可响铃/振动/留档），
     * 不再只发一张容易被系统静默折叠的 ongoing Live Updates 卡片导致用户收不到消息。
     */
    fun postLowBalanceAlerts(context: Context, items: List<LowBalanceItem>, playSound: Boolean = true) {
        ensureChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (items.isEmpty()) {
            runCatching { manager.cancel(NOTIFY_ID_LOW_BALANCE) }
            runCatching { manager.cancel(NOTIFY_ID_LOW_LIVE) }
            return
        }
        if (!canPost(context)) return

        val title = if (items.size == 1) "${items.first().label} 低于预警阈值" else "余额/积分低于预警阈值"
        val shortText = if (items.size == 1) {
            val first = items.first()
            val unitShort = if (first.unit.contains("积分")) "分" else first.unit
            val s = "${first.amount}$unitShort"
            if (s.length > 8) s.take(8) else s
        } else {
            "${items.size} 个账号不足"
        }
        val bigText = buildString {
            append("以下账号当前数值已低于设定阈值：")
            items.forEach { item ->
                append('\n').append("• ").append(item.label).append("：")
                    .append(item.amount).append(' ').append(item.unit)
                if (item.metricLabel.isNotBlank()) append("（").append(item.metricLabel).append("）")
                append("，阈值 ").append(item.threshold)
            }
        }

        // 1. 主预警：高重要度普通通知，首次/重新触发时正常响铃弹横幅并留档在通知栏
        val firstId = items.first().accountId
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_warn)
            .setContentTitle(title)
            .setContentText(bigText.lineSequence().drop(1).firstOrNull()?.trim() ?: shortText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setSubText(shortText)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setAutoCancel(true)
            .setOnlyAlertOnce(!playSound)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openAppIntent(context, tab = null, accountId = firstId, requestCode = NOTIFY_ID_LOW_BALANCE))
            .build()
        runCatching { manager.notify(NOTIFY_ID_LOW_BALANCE, notification) }

        // 2. 附加：设备支持实时动态时同步发一张 30 秒自动收起的 Live Update 卡，不与主通知互斥
        if (canPostLiveUpdate(context)) {
            val actions = listOf(
                LiveAction("打开查看", openAppIntent(context, tab = null, accountId = null, requestCode = 9311)),
            )
            val liveCard = LiveCard(
                title = title,
                subText = "${items.size} 个账号低于阈值",
                shortText = shortText,
                bigText = bigText,
                warning = true,
                actions = actions,
            )
            postLiveCard(context, NOTIFY_ID_LOW_LIVE, liveCard, timeoutAfterMs = 60_000L, category = Notification.CATEGORY_STATUS)
        }
    }

    // ---------------- 自动签到：Live Updates 卡片 + 普通结果通知（无常驻健康守护卡） ----------------

    fun postCheckinProgress(context: Context, totalCount: Int, doneCount: Int = 0, currentAccount: String? = null) {
        if (!canPostLiveUpdate(context)) return
        val short = if (totalCount > 0) "$doneCount/$totalCount" else "签到中"
        val detail = when {
            totalCount <= 0 -> "正在检查可自动签到的账号…"
            !currentAccount.isNullOrBlank() -> "正在处理第 ${doneCount + 1} / $totalCount 个：$currentAccount"
            doneCount >= totalCount -> "已完成 $doneCount 个账号，正在汇总签到结果…"
            else -> "正在准备 $totalCount 个账号的自动签到任务…"
        }
        val card = LiveCard(
            title = "正在自动签到",
            subText = "已完成 $doneCount / $totalCount 个账号",
            shortText = short,
            bigText = "$detail\n完成后此卡片会直接更新为签到结果，不会重复响铃。",
            warning = false,
            actions = listOf(LiveAction("查看积分明细", openAppIntent(context, tab = "stats", accountId = null, requestCode = 9301))),
        )
        postLiveCard(context, NOTIFY_ID_CHECKIN_LIVE, card, timeoutAfterMs = CHECKIN_PROGRESS_MAX_MS, category = Notification.CATEGORY_PROGRESS)
    }

    /** 立即发一张测试 Live Updates 卡片（保留 3 分钟），方便用户当场验证权限与状态栏胶囊展示。 */
    fun postTestLiveCard(context: Context): Boolean {
        if (!canPostLiveUpdate(context)) return false
        val card = LiveCard(
            title = "实时动态测试卡片",
            subText = "已获 Live Updates 权限",
            shortText = "已开启",
            bigText = "如果你能在状态栏胶囊或锁屏顶部看到这张卡片，说明 Live Updates 已正常工作。\n签到进行中和完成后都会在这里更新。",
            warning = false,
            actions = listOf(
                LiveAction("查看积分明细", openAppIntent(context, tab = "stats", accountId = null, requestCode = 9301)),
            ),
        )
        return postLiveCard(context, NOTIFY_ID_TEST_LIVE, card, timeoutAfterMs = TEST_LIVE_TIMEOUT_MS, category = Notification.CATEGORY_PROGRESS)
    }

    fun postCheckinNotifications(context: Context, results: List<CheckinResultUi>, nextTimeText: String) {
        if (results.isEmpty()) {
            runCatching {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                manager?.cancel(NOTIFY_ID_CHECKIN_LIVE)
            }
            return
        }
        val success = results.count { it.success }
        val total = results.size
        val totalGain = results.filter { it.success }
            .mapNotNull { parseGain(it.message) }
            .fold(BigDecimal.ZERO) { acc, v -> acc + v }
        val title = when {
            success == 0 -> "自动签到未成功"
            success < total -> "自动签到部分成功"
            else -> "自动签到成功"
        }
        val subText = when {
            totalGain > BigDecimal.ZERO -> "+${trimNumber(totalGain)} 积分"
            success > 0 -> "$success / $total 已签到"
            else -> "0 / $total 成功"
        }
        val shortText = when {
            totalGain > BigDecimal.ZERO -> "+${trimNumber(totalGain)}"
            success == 0 -> "未签到"
            else -> "已签"
        }
        val bigText = buildString {
            when {
                totalGain > BigDecimal.ZERO -> append("今日已自动签到，获得 ${trimNumber(totalGain)} 积分。")
                success > 0 -> append("今日已完成 $success 个账号的自动签到。")
                else -> append("本次自动签到未成功，请打开 Mastermind 查看原因。")
            }
            val balance = results.firstOrNull { it.success && !it.balanceText.isNullOrBlank() }?.balanceText
            if (!balance.isNullOrBlank()) append("当前$balance。")
            append("下次自动签到：明天 $nextTimeText。")
            results.forEach { r ->
                append('\n')
                append(if (r.success) "✓ " else "⚠ ")
                append(r.accountName).append("：").append(r.message)
            }
        }
        val actions = listOf(
            LiveAction("查看积分明细", openAppIntent(context, tab = "stats", accountId = null, requestCode = 9301)),
            LiveAction("暂停自动签到", broadcastIntent(context, ACTION_PAUSE_AUTO_CHECKIN, 9302)),
        )

        // 1) 普通结果通知：始终发送，保留在通知栏，高重要度弹横幅
        if (canPost(context)) {
            ensureChannels(context)
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val notification = NotificationCompat.Builder(context, CHANNEL_CHECKIN_RESULT)
                .setSmallIcon(if (success == 0) R.drawable.ic_stat_warn else R.drawable.ic_stat_checkin)
                .setContentTitle(title)
                .setContentText(bigText.lineSequence().firstOrNull().orEmpty())
                .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
                .setSubText(subText)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(openAppIntent(context, tab = "stats", accountId = null, requestCode = 9320))
                .apply { actions.forEach { addAction(0, it.label, it.pendingIntent) } }
                .build()
            runCatching { manager?.notify(NOTIFY_ID_AUTO_CHECKIN, notification) }
        }

        // 2) Live Updates 结果卡片：更新同一张签到 Live 卡并保留 5 分钟，锁屏/状态栏胶囊能看到结果摘要
        if (canPostLiveUpdate(context)) {
            val card = LiveCard(title, subText, shortText, bigText, warning = success == 0, actions = actions)
            postLiveCard(context, NOTIFY_ID_CHECKIN_LIVE, card, timeoutAfterMs = CHECKIN_LIVE_TIMEOUT_MS, category = Notification.CATEGORY_STATUS)
        }
    }

    fun cancelCheckinLive(context: Context) {
        runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.cancel(NOTIFY_ID_CHECKIN_LIVE)
        }
    }

    private data class LiveCard(
        val title: String,
        val subText: String,
        val shortText: String,
        val bigText: String,
        val warning: Boolean,
        val actions: List<LiveAction>,
    )

    private data class LiveAction(val label: String, val pendingIntent: PendingIntent)

    private fun postLiveCard(
        context: Context,
        notificationId: Int,
        card: LiveCard,
        timeoutAfterMs: Long?,
        category: String,
    ): Boolean {
        if (!canPostLiveUpdate(context)) return false
        ensureChannels(context)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        val notification = runCatching { buildLiveNotification(context, card, timeoutAfterMs, category) }.getOrNull() ?: return false
        val structurallyOk = runCatching { notification.hasPromotableCharacteristics() }.getOrDefault(false)
        val posted = runCatching { manager.notify(notificationId, notification) }.isSuccess
        android.util.Log.i("MastermindLive", "postLiveCard id=$notificationId posted=$posted hasPromotableCharacteristics=$structurallyOk")
        return posted
    }

    @RequiresApi(36)
    private fun buildLiveNotification(
        context: Context,
        card: LiveCard,
        timeoutAfterMs: Long?,
        category: String,
    ): Notification {
        val builder = Notification.Builder(context, CHANNEL_LIVE)
            .setSmallIcon(if (card.warning) R.drawable.ic_stat_warn else R.drawable.ic_stat_checkin)
            .setSubText(card.subText)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setContentTitle(card.title)
            .setContentText(card.bigText.lineSequence().firstOrNull().orEmpty())
            .setStyle(Notification.BigTextStyle().bigText(card.bigText))
            .setShortCriticalText(card.shortText)
            .setCategory(category)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(context, tab = null, accountId = null, requestCode = 9320))
        if (useModernLiveModel()) {
            // QPR1+ 新模型（AOSP hasPromotableCharacteristics 的 uiRichOngoing 分支）：colorized 必须为 false
            builder.setColorized(false)
                .addExtras(Bundle().apply {
                    putBoolean(NotificationCompat.EXTRA_REQUEST_PROMOTED_ONGOING, true)
                    putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
                })
            if (isPromotedMethodSupported) {
                runCatching {
                    Notification.Builder::class.java
                        .getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                        .invoke(builder, true)
                }
            }
        } else {
            // Android 16 初版旧模型：ongoing + 非 CallStyle 时必须 setColorized(true) 才可被系统提升
            builder.setColorized(true).setColor(0xFF2B96F3.toInt())
        }
        timeoutAfterMs?.let { builder.setTimeoutAfter(it) }
        val actionIcon = Icon.createWithResource(context, R.drawable.ic_stat_notify)
        card.actions.forEach { action ->
            builder.addAction(Notification.Action.Builder(actionIcon, action.label, action.pendingIntent).build())
        }
        return builder.build()
    }

    private fun openAppIntent(context: Context, tab: String?, accountId: String?, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            tab?.let { putExtra("open_tab", it) }
            accountId?.let { putExtra("account_id", it) }
        }
        return PendingIntent.getActivity(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun broadcastIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private val gainRegex = Regex("""\+\s*(\d+(?:\.\d+)?)\s*积分""")
    private val gainRegex2 = Regex("""获得\s*(\d+(?:\.\d+)?)\s*积分""")

    private fun parseGain(message: String): BigDecimal? {
        val m = gainRegex.find(message) ?: gainRegex2.find(message) ?: return null
        return m.groupValues.getOrNull(1)?.toBigDecimalOrNull()
    }

    fun cancelCheckinResult(context: Context) {
        runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.cancel(NOTIFY_ID_AUTO_CHECKIN)
        }
    }

    private fun trimNumber(value: BigDecimal): String =
        value.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }.toPlainString()
}
