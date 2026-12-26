package com.mastermind.dashboard

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.mastermind.dashboard.ui.AppRoot
import com.mastermind.dashboard.ui.theme.MastermindTheme

class MainActivity : ComponentActivity() {
    private val deepLinkAccountId = mutableStateOf<String?>(null)
    private val requestedTab = mutableStateOf<Int?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        MastermindApp.repository.ensureLoaded()
        com.mastermind.dashboard.work.WorkScheduler.reschedule(this)
        deepLinkAccountId.value = intent?.getStringExtra("account_id")
        requestedTab.value = parseTab(intent?.getStringExtra("open_tab"))
        setContent {
            MastermindTheme {
                AppRoot(
                    deepLinkAccountId = deepLinkAccountId.value,
                    requestedTab = requestedTab.value,
                    onDeepLinkHandled = { deepLinkAccountId.value = null },
                    onTabHandled = { requestedTab.value = null },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // 仅当用户打开 App（页面回到前台）时检测 GitHub 最新版本；后台 / 杀进程后不检测
        com.mastermind.dashboard.update.UpdateManager.checkAutomatically(applicationContext)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("account_id")?.let { deepLinkAccountId.value = it }
        parseTab(intent.getStringExtra("open_tab"))?.let { requestedTab.value = it }
    }

    private fun parseTab(raw: String?): Int? = when (raw) {
        "stats" -> 1
        "settings" -> 2
        "dashboard" -> 0
        else -> null
    }
}
