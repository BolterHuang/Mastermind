package com.mastermind.dashboard.verify

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.model.AccountConfig
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.settings.AppSettings
import com.mastermind.dashboard.widget.MastermindWidgetProvider
import com.mastermind.dashboard.work.Notifications
import com.mastermind.dashboard.work.WorkScheduler
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** 仅存在于 debug 包的后台/小组件测试辅助 Activity，正式包不包含。 */
class BackgroundVerifyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent.getStringExtra("cmd") ?: "seed"
        when (action) {
            "seed" -> {
                val threshold = intent.getStringExtra("threshold") ?: "10"
                val interval = intent.getIntExtra("interval", 1)
                val baseUrl = intent.getStringExtra("url") ?: "http://10.0.2.2:18991/quota"
                val settings = AppSettings(this)
                settings.refreshIntervalMinutes = interval
                settings.notificationsEnabled = true
                settings.wifiOnly = false
                runBlocking {
                    val repo = MastermindApp.repository
                    repo.ensureLoaded()
                    val acc = QuotaAccount(
                        id = "verify-bg-1",
                        kind = ProviderKind.RELAY_CUSTOM,
                        label = "阈值测试账号",
                        warnThreshold = threshold,
                        config = AccountConfig(
                            baseUrl = baseUrl,
                            primaryPath = "balance",
                            allowInsecureHttp = true,
                            currencySymbol = "¥",
                        ),
                    )
                    repo.saveAccount(acc, StoredCredentials(apiKey = "sk-mock"))
                    repo.refreshAccount(acc.id, force = true)
                }
                WorkScheduler.reschedule(this)
                Notifications.ensureChannels(this)
                Log.i("BG_VERIFY", "seeded threshold=$threshold interval=$interval")
            }
            "pin_widget" -> {
                val mgr = AppWidgetManager.getInstance(this)
                val provider = ComponentName(this, MastermindWidgetProvider::class.java)
                val ok = mgr.requestPinAppWidget(provider, null, null)
                Log.i("BG_VERIFY", "requestPinAppWidget=$ok")
            }
            "check_now" -> {
                MastermindApp.appScope.launch {
                    MastermindApp.repository.ensureLoaded()
                    MastermindApp.repository.refreshAll(force = true)
                    Log.i("BG_VERIFY", "manual refreshAll done")
                }
            }
            "test_live" -> {
                val ok = Notifications.postTestLiveCard(this)
                Log.i("BG_VERIFY", "postTestLiveCard returned=$ok canPostLiveUpdate=${Notifications.canPostLiveUpdate(this)}")
                // 即便当前模拟器系统无原生提升权限，也校验卡片结构是否满足官方 hasPromotableCharacteristics
                runCatching {
                    val liveCardCls = Class.forName("com.mastermind.dashboard.work.Notifications\$LiveCard")
                    val liveCardCons = liveCardCls.declaredConstructors.first()
                    liveCardCons.isAccessible = true
                    val liveActionCls = Class.forName("com.mastermind.dashboard.work.Notifications\$LiveAction")
                    val liveActionCons = liveActionCls.declaredConstructors.first()
                    liveActionCons.isAccessible = true
                    val pi = Class.forName("com.mastermind.dashboard.work.Notifications\$LiveCard")
                    val m = Class.forName("android.app.Notification\$Action")
                    val dummyPi = android.app.PendingIntent.getActivity(this, 1, Intent(this, com.mastermind.dashboard.MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE)
                    val act = liveActionCons.newInstance("测试动作", dummyPi)
                    val actList = java.util.ArrayList<Any>().apply { add(act) }
                    val card = liveCardCons.newInstance("结构校验测试", "副标题", "测试", "正文内容测试", false, actList)
                    val bm = Notifications::class.java.getDeclaredMethod("buildLiveNotification", android.content.Context::class.java, liveCardCls, java.lang.Long::class.java, String::class.java)
                    bm.isAccessible = true
                    val n = bm.invoke(Notifications, this, card, 60000L, android.app.Notification.CATEGORY_PROGRESS) as android.app.Notification
                    Log.i("BG_VERIFY", "STRUCT_CHECK hasPromotableCharacteristics=${n.hasPromotableCharacteristics()} color=${n.color} flags=0x${Integer.toHexString(n.flags)}")
                }.onFailure { Log.e("BG_VERIFY", "STRUCT_CHECK failed", it) }
                val nm = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
                MastermindApp.appScope.launch {
                    kotlinx.coroutines.delay(2000)
                    nm.activeNotifications.filter { it.packageName == packageName }.forEach { sbn ->
                        val promoted = (sbn.notification.flags and android.app.Notification.FLAG_PROMOTED_ONGOING) != 0
                        Log.i("BG_VERIFY", "active id=${sbn.id} flags=0x${Integer.toHexString(sbn.notification.flags)} promoted=$promoted chan=${sbn.notification.channelId} color=${Integer.toHexString(sbn.notification.color)}")
                    }
                }
            }
            "run_checkin" -> {
                MastermindApp.appScope.launch {
                    Notifications.postCheckinProgress(this@BackgroundVerifyActivity, 2, 0, "账号A")
                    kotlinx.coroutines.delay(3000)
                    Notifications.postCheckinProgress(this@BackgroundVerifyActivity, 2, 1, "账号B")
                    kotlinx.coroutines.delay(3000)
                    Notifications.postCheckinNotifications(
                        this@BackgroundVerifyActivity,
                        listOf(
                            com.mastermind.dashboard.work.CheckinResultUi("账号A", true, "签到成功 +50 积分", "余额 120 积分"),
                            com.mastermind.dashboard.work.CheckinResultUi("账号B", true, "已签到 +30 积分", "余额 200 积分"),
                        ),
                        "08:00",
                    )
                    kotlinx.coroutines.delay(2500)
                    val nm = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
                    nm.activeNotifications.filter { it.packageName == packageName }.forEach { sbn ->
                        val promoted = (sbn.notification.flags and android.app.Notification.FLAG_PROMOTED_ONGOING) != 0
                        Log.i("BG_VERIFY", "checkin result active id=${sbn.id} promoted=$promoted flags=0x${Integer.toHexString(sbn.notification.flags)} chan=${sbn.notification.channelId} color=${Integer.toHexString(sbn.notification.color)}")
                    }
                }
            }
            "update_info" -> {
                MastermindApp.appScope.launch {
                    val info = com.mastermind.dashboard.update.UpdateManager.debugLatestReleaseInfo()
                    Log.i("BG_VERIFY", "UPDATE_INFO $info")
                }
            }
            "update_check" -> {
                com.mastermind.dashboard.update.UpdateManager.checkNow(this)
                MastermindApp.appScope.launch {
                    kotlinx.coroutines.delay(15_000)
                    Log.i("BG_VERIFY", "UPDATE_STATE ${com.mastermind.dashboard.update.UpdateManager.state.value}")
                }
            }
            "update_download" -> {
                MastermindApp.appScope.launch {
                    val r = runCatching { com.mastermind.dashboard.update.UpdateManager.debugDownloadLatestApk(this@BackgroundVerifyActivity) }
                    Log.i("BG_VERIFY", "UPDATE_DOWNLOAD ${r.getOrNull() ?: r.exceptionOrNull()?.message}")
                }
            }
            "update_ready" -> {
                com.mastermind.dashboard.update.UpdateManager.debugSetReady(this)
                Log.i("BG_VERIFY", "UPDATE_READY ${com.mastermind.dashboard.update.UpdateManager.state.value}")
            }
            "seed_newapi" -> {
                val baseUrl = intent.getStringExtra("url") ?: "http://10.0.2.2:18991"
                runBlocking {
                    val repo = MastermindApp.repository
                    repo.ensureLoaded()
                    val acc = QuotaAccount(
                        id = "verify-newapi-1",
                        kind = ProviderKind.RELAY_NEWAPI,
                        label = "慢中转站测试",
                        config = AccountConfig(
                            baseUrl = baseUrl,
                            userId = "1",
                            allowInsecureHttp = true,
                            currencySymbol = "¥",
                            quotaDivisor = "500000",
                        ),
                    )
                    repo.saveAccount(acc, StoredCredentials(accessToken = "tok-test"))
                    val t0 = System.currentTimeMillis()
                    val snap = repo.refreshAccount(acc.id, force = true)
                    Log.i("BG_VERIFY", "NEWAPI_REFRESH elapsed=${System.currentTimeMillis() - t0} status=${snap?.status} primary=${snap?.primary?.amount} note=${snap?.staleNote}")
                }
            }
            "seed_slow" -> {
                val url = intent.getStringExtra("url") ?: "http://10.0.2.2:18991/slow_quota?delay=30"
                val interval = intent.getIntExtra("interval", 1)
                val settings = AppSettings(this)
                settings.refreshIntervalMinutes = interval
                settings.wifiOnly = false
                runBlocking {
                    val repo = MastermindApp.repository
                    repo.ensureLoaded()
                    val acc = QuotaAccount(
                        id = "verify-slow-1",
                        kind = ProviderKind.RELAY_CUSTOM,
                        label = "慢请求测试",
                        config = AccountConfig(
                            baseUrl = url,
                            primaryPath = "balance",
                            allowInsecureHttp = true,
                            currencySymbol = "¥",
                        ),
                    )
                    repo.saveAccount(acc, StoredCredentials(apiKey = "sk-mock"))
                }
                WorkScheduler.reschedule(this)
                Log.i("BG_VERIFY", "SLOW_SEEDED url=$url interval=$interval")
            }
            "bg_refresh" -> {
                MastermindApp.appScope.launch {
                    val repo = MastermindApp.repository
                    repo.ensureLoaded()
                    val t0 = System.currentTimeMillis()
                    val results = repo.refreshAll(force = true, background = true)
                    val elapsed = System.currentTimeMillis() - t0
                    val summary = results.joinToString(" | ") { "${it.title}:${it.status}:${it.primary?.amount}:${it.staleNote}" }
                    Log.i("BG_VERIFY", "BG_REFRESH elapsed=$elapsed results=$summary")
                }
            }
            "seed_collection" -> {
                MastermindApp.appScope.launch {
                    val repo = MastermindApp.repository
                    repo.ensureLoaded()
                    val now = System.currentTimeMillis()
                    fun ts(minsAgo: Long) = now - minsAgo * 60_000L
                    val today = java.time.LocalDate.now().toString()
                    val yesterday = java.time.LocalDate.now().minusDays(1).toString()
                    val wb = QuotaAccount(id = "col-wb", kind = ProviderKind.WORKBUDDY, label = "WorkBuddy 主号")
                    val trae = QuotaAccount(id = "col-trae", kind = ProviderKind.TRAE, label = "Trae 小号")
                    val ds = QuotaAccount(id = "col-ds", kind = ProviderKind.DEEPSEEK, label = "DeepSeek")
                    repo.db.upsertAccount(wb)
                    repo.db.upsertAccount(trae)
                    repo.db.upsertAccount(ds)
                    val wbSnap = com.mastermind.dashboard.data.model.QuotaSnapshot(
                        accountId = wb.id, title = wb.label, subtitle = "WorkBuddy 积分",
                        primary = com.mastermind.dashboard.data.model.MetricValue("800", "积分", "总积分"),
                        status = com.mastermind.dashboard.data.model.SnapshotStatus.OK,
                        fetchedAt = now, lastSuccessAt = now,
                        ledger = listOf(
                            com.mastermind.dashboard.data.model.LedgerEntry("claude-sonnet-4.5", "30", false, ts(25), "来源 web", "积分"),
                            com.mastermind.dashboard.data.model.LedgerEntry("claude-sonnet-4.5", "20", false, ts(90), null, "积分"),
                            com.mastermind.dashboard.data.model.LedgerEntry("gpt-5", "15", false, ts(150), null, "积分"),
                            com.mastermind.dashboard.data.model.LedgerEntry("模型调用消耗", "5", false, ts(600), null, "积分"),
                            com.mastermind.dashboard.data.model.LedgerEntry("签到奖励", "100", true, ts(400), null, "积分"),
                        ),
                    )
                    val traeSnap = com.mastermind.dashboard.data.model.QuotaSnapshot(
                        accountId = trae.id, title = trae.label, subtitle = "Trae 积分",
                        primary = com.mastermind.dashboard.data.model.MetricValue("1200", "积分", "剩余积分"),
                        status = com.mastermind.dashboard.data.model.SnapshotStatus.OK,
                        fetchedAt = now, lastSuccessAt = now,
                        ledger = listOf(
                            com.mastermind.dashboard.data.model.LedgerEntry("模型消耗 · gemini-3-pro", "10", false, ts(5), null, "积分"),
                            com.mastermind.dashboard.data.model.LedgerEntry("模型消耗 · gemini-3-pro", "10", false, ts(60), null, "积分"),
                            com.mastermind.dashboard.data.model.LedgerEntry("模型消耗 · claude-sonnet-4.5", "10", false, ts(120), null, "积分"),
                            com.mastermind.dashboard.data.model.LedgerEntry("每日签到", "50", true, ts(500), null, "积分"),
                        ),
                        modelUsage = listOf(
                            com.mastermind.dashboard.data.model.ModelUsage("gemini-3-pro", "20", null, 2),
                            com.mastermind.dashboard.data.model.ModelUsage("claude-sonnet-4.5", "10", null, 1),
                        ),
                    )
                    val dsSnap = com.mastermind.dashboard.data.model.QuotaSnapshot(
                        accountId = ds.id, title = ds.label, subtitle = "DeepSeek 余额",
                        primary = com.mastermind.dashboard.data.model.MetricValue("12.50", "¥", "总余额"),
                        status = com.mastermind.dashboard.data.model.SnapshotStatus.OK,
                        fetchedAt = now - 30 * 60_000L, lastSuccessAt = now - 30 * 60_000L,
                        daily = listOf(
                            com.mastermind.dashboard.data.model.DailyPoint(day = yesterday, cost = "2.00", tokens = 900, calls = 2),
                            com.mastermind.dashboard.data.model.DailyPoint(day = today, cost = "1.25", tokens = 1200, calls = 3),
                        ),
                        modelUsage = listOf(
                            com.mastermind.dashboard.data.model.ModelUsage("deepseek-chat", "2.5", 5000, 2),
                            com.mastermind.dashboard.data.model.ModelUsage("deepseek-reasoner", "0.75", 800, 1),
                        ),
                    )
                    repo.db.saveSnapshot(wbSnap)
                    repo.db.saveSnapshot(traeSnap)
                    repo.db.saveSnapshot(dsSnap)
                    repo.reloadFromDb()
                    Log.i("BG_VERIFY", "COLLECTION_SEEDED accounts=${repo.accounts.value.size}")
                }
            }
            "set_interval" -> {
                val interval = intent.getIntExtra("interval", 5)
                val settings = AppSettings(this)
                settings.refreshIntervalMinutes = interval
                MastermindApp.appScope.launch {
                    com.mastermind.dashboard.work.WorkScheduler.rescheduleNow(this@BackgroundVerifyActivity)
                    Log.i("BG_VERIFY", "INTERVAL_SET $interval")
                }
            }
        }
        // 更新相关命令需要保持前台进程直到网络请求完成（否则 Activity 结束后进程会被系统冻结导致协程停住）
        if (action !in setOf("update_info", "update_check", "update_download", "update_ready", "set_interval", "seed_newapi", "seed_slow", "bg_refresh", "seed_collection")) finish()
    }
}
