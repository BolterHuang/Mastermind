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
        }
        finish()
    }
}
