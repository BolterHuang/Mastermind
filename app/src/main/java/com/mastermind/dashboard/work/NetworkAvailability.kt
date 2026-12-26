package com.mastermind.dashboard.work

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.delay

/**
 * 后台唤醒时的网络可用性判断：
 * - 长期 Doze / 息屏后刚被 WorkManager 唤醒的瞬间，系统网络常常还没就绪，直接发请求会得到
 *   UnknownHostException（无法解析域名）或连接失败；先等待网络真正可用再刷新即可避免误报。
 */
object NetworkAvailability {

    /** 是否存在具备 INTERNET 能力的活动网络（不强制 VALIDATED，兼容内网/代理/模拟器环境）。 */
    fun hasInternet(context: Context): Boolean {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** 是否已连通互联网且通过系统验证（可解析域名、可出网）。 */
    fun hasValidatedInternet(context: Context): Boolean {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * 等待网络就绪：优先等到 VALIDATED；若设备已持有 INTERNET 但系统尚未完成验证，
     * 等待一小段宽限期后仍视为可用（避免代理 / 校园网等环境被误判为断网）。
     * 返回 false 表示等待超时仍无任何可用网络。
     */
    suspend fun awaitInternet(context: Context, timeoutMs: Long): Boolean {
        if (hasValidatedInternet(context)) return true
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            delay(250)
            if (hasValidatedInternet(context)) return true
        }
        return hasInternet(context)
    }
}
