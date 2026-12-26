package com.mastermind.dashboard.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mastermind.dashboard.update.UpdateManager
import com.mastermind.dashboard.update.UpdateState
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog

/** 自动更新下载完成后弹出安装确认；点「稍后」后仍可在设置页「应用更新」重新唤起安装。 */
@Composable
fun UpdateInstallPrompt() {
    val context = LocalContext.current
    val state by UpdateManager.state.collectAsState()
    var dismissedVersion by remember { mutableStateOf<String?>(null) }
    val ready = state as? UpdateState.ReadyToInstall
    val show = ready != null && dismissedVersion != ready.version
    OverlayDialog(
        show = show,
        title = "发现新版本 v${ready?.version.orEmpty()}",
        summary = "已通过 gh-proxy.com 下载完成（${formatApkSize(ready?.sizeBytes ?: 0L)}），是否立即安装？",
        onDismissRequest = { ready?.let { dismissedVersion = it.version } },
    ) {
        val r = ready ?: return@OverlayDialog
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(
                text = "稍后",
                onClick = { dismissedVersion = r.version },
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    dismissedVersion = r.version
                    UpdateManager.install(context, r.apkPath)
                },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text("立即安装")
            }
        }
    }
}

fun formatApkSize(bytes: Long): String {
    if (bytes <= 0L) return "未知大小"
    val mb = bytes / 1048576.0
    return if (mb >= 1.0) "%.2f MB".format(mb) else "%.0f KB".format(bytes / 1024.0)
}
