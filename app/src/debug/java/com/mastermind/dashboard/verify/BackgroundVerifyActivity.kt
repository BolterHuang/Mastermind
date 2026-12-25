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
        }
        finish()
    }
}
