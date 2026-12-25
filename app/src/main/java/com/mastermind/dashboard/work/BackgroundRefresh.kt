package com.mastermind.dashboard.work

import android.content.Context
import android.net.ConnectivityManager
import android.os.PowerManager
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.settings.AppSettings
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 直接刷新执行器（不依赖 WorkManager 排队）：
 * 仅用于用户在桌面小组件上主动点击「刷新」的场景，执行完立即结束广播交还系统回收。
 */
object BackgroundRefreshRunner {
    private val runMutex = Mutex()

    suspend fun runNow(
        context: Context,
        forceWidgetUpdate: Boolean = true,
        ignoreWifiOnly: Boolean = true,
        overallTimeoutMs: Long = 12_000L,
    ): Boolean {
        val appContext = context.applicationContext
        return withTimeoutOrNull(overallTimeoutMs) {
            runMutex.withLock {
                val settings = AppSettings(appContext)
                if (!ignoreWifiOnly && settings.wifiOnly && isOnMeteredNetwork(appContext)) {
                    return@withLock false
                }
                val repo = MastermindApp.repository
                repo.ensureLoaded()
                repo.refreshAll(force = true, forceWidgetUpdate = forceWidgetUpdate)
                true
            }
        } ?: false
    }

    private fun isOnMeteredNetwork(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}

/** 省电判断：系统省电模式下后台定时刷新直接跳过网络请求。 */
internal fun isPowerSaveActive(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return runCatching { pm.isPowerSaveMode }.getOrDefault(false)
}
