package com.mastermind.dashboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuickActionId
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaBar
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.remote.formatTokens
import com.mastermind.dashboard.ui.theme.AppColors
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

@Composable
fun AccountCard(
    account: QuotaAccount,
    snapshot: QuotaSnapshot?,
    isLoading: Boolean,
    onClick: () -> Unit,
    onAction: (QuickActionId) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        insideMargin = androidx.compose.foundation.layout.PaddingValues(16.dp),
        pressFeedbackType = PressFeedbackType.Sink,
        onClick = onClick,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // 标题行
            Row(verticalAlignment = Alignment.CenterVertically) {
                BrandBadge(account.kind, size = 32.dp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        account.label.ifBlank { account.kind.displayName },
                        style = MiuixTheme.textStyles.subtitle,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                    val titleText = account.label.ifBlank { account.kind.displayName }
                    val sub = snapshot?.subtitle
                    if (!sub.isNullOrBlank() && sub != titleText) {
                        Text(
                            sub,
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                }
                if (snapshot != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(statusColor(snapshot.status)),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            if (isLoading) "刷新中…" else statusLabel(snapshot.status),
                            style = MiuixTheme.textStyles.footnote2,
                            color = statusColor(snapshot.status),
                        )
                    }
                } else if (isLoading) {
                    Text("刷新中…", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.primary)
                }
            }

            if (snapshot == null) {
                Text(
                    if (isLoading) "正在获取额度数据…" else "暂无数据，下拉刷新或点击卡片配置凭据",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                snapshot.primary?.let { primary ->
                    val display = if (primary.amount == null && primary.label.contains("无限")) "∞" else formatPrimaryAmount(primary.amount, primary.unit)
                    val metricColor = if (snapshot.status == SnapshotStatus.AUTH_EXPIRED) {
                        AppColors.Danger
                    } else {
                        MiuixTheme.colorScheme.onSurface
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        if (display == "—" || display == "∞") {
                            Text(
                                display,
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Medium,
                                color = metricColor,
                            )
                        } else if (primary.unit == "¥" || primary.unit == "$") {
                            Text(
                                primary.unit,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Medium,
                                color = MiuixTheme.colorScheme.primary,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                            Spacer(Modifier.width(2.dp))
                            Text(
                                display,
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Medium,
                                color = metricColor,
                                maxLines = 1,
                            )
                        } else {
                            Text(
                                display,
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Medium,
                                color = metricColor,
                                maxLines = 1,
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                primary.unit,
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(bottom = 4.dp),
                                maxLines = 1,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            primary.label,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(bottom = 5.dp),
                            maxLines = 1,
                        )
                    }
                }

                if (snapshot.breakdown.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        snapshot.breakdown.chunked(2).forEach { rowItems ->
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                rowItems.forEach { item ->
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            item.label,
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            maxLines = 1,
                                        )
                                        val c = toneColor(item.tone)
                                        Text(
                                            item.value,
                                            style = MiuixTheme.textStyles.body2,
                                            color = if (c == Color.Unspecified) MiuixTheme.colorScheme.onSurface else c,
                                            maxLines = 2,
                                        )
                                    }
                                }
                                if (rowItems.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }

                if (snapshot.bars.isNotEmpty()) {
                    HorizontalDivider(color = MiuixTheme.colorScheme.dividerLine)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        snapshot.bars.forEach { bar -> QuotaBarRow(bar) }
                    }
                }

                snapshot.nearestExpiry?.let { exp ->
                    val text = buildString {
                        append("⏳ ").append(exp.label).append("：")
                        exp.timestampMs?.let { append(formatDateOnly(it)) }
                        exp.daysLeft?.let { days ->
                            if (days >= 0) append("（剩 $days 天）") else append("（已过期 ${-days} 天）")
                        }
                        exp.note?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                    }
                    val urgent = exp.daysLeft != null && exp.daysLeft <= 3
                    Text(
                        text,
                        style = MiuixTheme.textStyles.footnote1,
                        color = if (urgent) AppColors.Danger else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }

                snapshot.usage?.let { u ->
                    val parts = buildList {
                        u.todayCost?.let { add("${it.label} ${it.unit}${formatPrimaryAmount(it.amount, it.unit)}") }
                        u.monthCost?.let { add("${it.label} ${it.unit}${formatPrimaryAmount(it.amount, it.unit)}") }
                        u.todayTokens?.let { add("今日 ${formatTokens(it)} Tokens") }
                        u.monthTokens?.let { add("近 7/30 天 ${formatTokens(it)} Tokens") }
                    }
                    if (parts.isNotEmpty()) {
                        Text(
                            parts.joinToString(" · "),
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }

                snapshot.staleNote?.takeIf { it.isNotBlank() }?.let { note ->
                    Text(
                        note,
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (snapshot.status == SnapshotStatus.OK) MiuixTheme.colorScheme.onSurfaceVariantSummary else AppColors.Warn,
                    )
                }

                // 底部：更新时间 + 操作
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "更新于 ${formatTimeShort(snapshot.fetchedAt)}" +
                            if (snapshot.lastSuccessAt > 0 && snapshot.lastSuccessAt != snapshot.fetchedAt)
                                "（成功 ${formatTimeShort(snapshot.lastSuccessAt)}）" else "",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                    )
                    if (snapshot.availableActions.contains(QuickActionId.CHECKIN)) {
                        TextButton(
                            text = "签到",
                            onClick = { onAction(QuickActionId.CHECKIN) },
                            minHeight = 32.dp,
                            minWidth = 56.dp,
                            insideMargin = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    TextButton(
                        text = if (snapshot.status == SnapshotStatus.AUTH_EXPIRED) "去授权" else "编辑",
                        onClick = onClick,
                        minHeight = 32.dp,
                        minWidth = 56.dp,
                        insideMargin = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun QuotaBarRow(bar: QuotaBar) {
    val color = when (bar.tone) {
        MetricTone.DANGER -> AppColors.Danger
        MetricTone.WARN -> AppColors.Warn
        MetricTone.GOOD -> AppColors.Good
        else -> MiuixTheme.colorScheme.primary
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                bar.label,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                bar.text,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        LinearProgressIndicator(
            progress = bar.progress.coerceIn(0f, 1f),
            colors = ProgressIndicatorDefaults.progressIndicatorColors(foregroundColor = color),
            height = 6.dp,
        )
        bar.caption?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
    }
}
