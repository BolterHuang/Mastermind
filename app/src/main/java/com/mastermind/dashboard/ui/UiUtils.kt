package com.mastermind.dashboard.ui

import androidx.compose.ui.graphics.Color
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.remote.formatCount
import com.mastermind.dashboard.ui.theme.AppColors
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatPrimaryAmount(amount: String?, unit: String): String {
    if (amount.isNullOrBlank()) return "—"
    val d = amount.toBigDecimalOrNull() ?: return amount
    return when {
        unit == "¥" || unit == "$" -> d.setScale(2, RoundingMode.HALF_UP).toPlainString()
        unit.contains("积分", true) || unit.contains("credit", true) -> formatCount(d, 2)
        else -> formatCount(d, 2)
    }
}

fun formatDateTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

fun formatTimeShort(ms: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

fun formatDateOnly(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ms))

fun statusLabel(status: SnapshotStatus): String = when (status) {
    SnapshotStatus.OK -> "正常"
    SnapshotStatus.PARTIAL -> "部分可用"
    SnapshotStatus.AUTH_EXPIRED -> "需重新授权"
    SnapshotStatus.NETWORK_ERROR -> "网络错误"
    SnapshotStatus.WAF_BLOCKED -> "被安全防护拦截"
    SnapshotStatus.PARSE_ERROR -> "解析失败"
}

fun statusColor(status: SnapshotStatus): Color = when (status) {
    SnapshotStatus.OK -> AppColors.Good
    SnapshotStatus.PARTIAL -> AppColors.Warn
    SnapshotStatus.AUTH_EXPIRED, SnapshotStatus.NETWORK_ERROR, SnapshotStatus.WAF_BLOCKED, SnapshotStatus.PARSE_ERROR -> AppColors.Danger
}

fun toneColor(tone: MetricTone): Color = when (tone) {
    MetricTone.GOOD -> AppColors.Good
    MetricTone.WARN -> AppColors.Warn
    MetricTone.DANGER -> AppColors.Danger
    MetricTone.MUTED -> AppColors.Muted
    MetricTone.NORMAL -> Color.Unspecified
}

fun BigDecimal?.positiveOrNull(): BigDecimal? = this?.takeIf { it > BigDecimal.ZERO }
