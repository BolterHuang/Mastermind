package com.mastermind.dashboard

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.mastermind.dashboard.shortcut.ShortcutContract
import com.mastermind.dashboard.ui.AppRoot
import com.mastermind.dashboard.ui.theme.MastermindTheme

class MainActivity : ComponentActivity() {
    private val deepLinkAccountId = mutableStateOf<String?>(null)
    private val requestedTab = mutableStateOf<Int?>(null)
    private val requestedCheckin = mutableIntStateOf(0)
    private var checkinSeq = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        MastermindApp.repository.ensureLoaded()
        com.mastermind.dashboard.work.WorkScheduler.reschedule(this)
        handleLaunchIntent(intent, coldStart = true, allowCheckin = savedInstanceState == null)
        setContent {
            MastermindTheme {
                AppRoot(
                    deepLinkAccountId = deepLinkAccountId.value,
                    requestedTab = requestedTab.value,
                    requestedCheckin = requestedCheckin.value,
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
        handleLaunchIntent(intent, coldStart = false, allowCheckin = true)
    }

    private fun handleLaunchIntent(intent: Intent?, coldStart: Boolean, allowCheckin: Boolean = true) {
        if (intent == null) {
            if (coldStart) {
                deepLinkAccountId.value = null
                requestedTab.value = null
            }
            return
        }
        if (coldStart) {
            deepLinkAccountId.value = intent.getStringExtra("account_id")
            requestedTab.value = parseTab(intent.getStringExtra("open_tab"))
        } else {
            intent.getStringExtra("account_id")?.let { deepLinkAccountId.value = it }
            parseTab(intent.getStringExtra("open_tab"))?.let { requestedTab.value = it }
        }
        when (ShortcutContract.resolveAction(intent.dataString, intent.getStringExtra(ShortcutContract.EXTRA_SHORTCUT_ACTION))) {
            ShortcutContract.ACTION_CHECKIN -> {
                if (!allowCheckin) return
                // 签到快捷方式：回到看板并立即对所有已具备签到条件的账号执行一次手动签到
                deepLinkAccountId.value = null
                requestedTab.value = 0
                checkinSeq += 1
                requestedCheckin.value = checkinSeq
            }
            ShortcutContract.ACTION_STATS -> {
                deepLinkAccountId.value = null
                requestedTab.value = 1
            }
        }
    }

    private fun parseTab(raw: String?): Int? = when (raw) {
        "stats" -> 1
        "settings" -> 2
        "dashboard" -> 0
        else -> null
    }
}
