package com.mastermind.dashboard.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mastermind.dashboard.MastermindApp
import kotlinx.coroutines.launch

/**
 * 通知上的操作按钮回调：
 * - 暂停自动签到：关闭所有账号的自动签到并撤下签到通知与实时动态卡片。
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val pending = goAsync()
        MastermindApp.appScope.launch {
            try {
                if (intent.action == Notifications.ACTION_PAUSE_AUTO_CHECKIN) {
                    val repo = MastermindApp.repository
                    repo.ensureLoaded()
                    repo.setAllAutoCheckin(false)
                    Notifications.cancelCheckinLive(appContext)
                    Notifications.cancelCheckinResult(appContext)
                }
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }
    }
}
