package com.mastermind.dashboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.model.DailyPoint
import com.mastermind.dashboard.data.model.filterLedgerByRange
import com.mastermind.dashboard.data.model.LedgerEntry
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.UsageCollector
import com.mastermind.dashboard.data.remote.formatCount
import com.mastermind.dashboard.data.remote.formatTokens
import com.mastermind.dashboard.ui.theme.AppColors
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneId

@Composable
fun StatsTab(showMessage: (String) -> Unit, bottomPadding: Dp = 0.dp) {
    val scrollBehavior = MiuixScrollBehavior()
    val repo = MastermindApp.repository
    val accounts by repo.accounts.collectAsState()
    val snapshots by repo.snapshots.collectAsState()
    val collectionKey = "__collection_all__"
    var selectedAccountId by rememberSaveable { mutableStateOf<String?>(collectionKey) }
    val showCollection = selectedAccountId == collectionKey

    val effectiveAccount = if (showCollection) {
        null
    } else {
        accounts.firstOrNull { it.id == selectedAccountId }
            ?: accounts.firstOrNull { it.enabled }
            ?: accounts.firstOrNull()
    }
    val labels = listOf("合集 · 全部账号") + accounts.map { it.label.ifBlank { it.kind.displayName } + " · " + it.kind.shortLabel }
    val selectedIndex = if (showCollection) {
        0
    } else {
        1 + accounts.indexOfFirst { it.id == effectiveAccount?.id }.coerceAtLeast(0)
    }
    val snapshot = effectiveAccount?.let { snapshots[it.id] }

    var history by remember { mutableStateOf<List<QuotaSnapshot>>(emptyList()) }
    LaunchedEffect(effectiveAccount?.id, snapshot?.fetchedAt) {
        val id = effectiveAccount?.id
        history = if (id != null) repo.history(id, 80) else emptyList()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = { TopAppBar(title = "统计明细", largeTitle = "统计明细", scrollBehavior = scrollBehavior) },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp, bottom = bottomPadding + 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (accounts.isEmpty()) {
                item {
                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(20.dp)) {
                        Text(
                            "还没有账号。先在「看板」页添加一个平台账号，这里会展示按日用量、积分包到期与本机历史余额趋势。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                return@LazyColumn
            }
            item {
                Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(vertical = 4.dp)) {
                    OverlayDropdownPreference(
                        items = labels,
                        selectedIndex = selectedIndex,
                        title = "选择账号 / 合集",
                        summary = "可切换「合集」查看全部账号汇总，或选单个账号看明细",
                        onSelectedIndexChange = { idx ->
                            if (idx == 0) {
                                selectedAccountId = collectionKey
                            } else {
                                accounts.getOrNull(idx - 1)?.let { selectedAccountId = it.id }
                            }
                        },
                    )
                }
            }
            if (showCollection) {
                item { UsageCollectionSection(accounts, snapshots) }
                return@LazyColumn
            }
            if (snapshot == null) {
                item {
                    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(20.dp)) {
                        Text(
                            "该账号还没有刷新快照，回到看板下拉刷新一次即可。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            } else {
                item { StatsSummaryCard(snapshot) }
                val kind = effectiveAccount?.kind
                // 按日/按模型消费永远是货币金额：优先取 usage.monthCost 币种，避免 Kimi 纯套餐账号 primary 单位为 % 时误当货币前缀
                val currencyUnit = snapshot.usage?.monthCost?.unit?.takeIf { it == "¥" || it == "$" }
                    ?: snapshot.primary?.unit?.takeIf { it == "¥" || it == "$" }
                    ?: "¥"
                if (snapshot.ledger.isNotEmpty() || kind == ProviderKind.WORKBUDDY || kind == ProviderKind.TRAE) {
                    item { LedgerSection(snapshot, kind) }
                }
                if (snapshot.daily.isNotEmpty()) {
                    item { DailySection(snapshot.daily, currencyUnit) }
                }
                if (snapshot.modelUsage.isNotEmpty()) {
                    item { ModelUsageSection(snapshot, currencyUnit) }
                }
                if (kind == ProviderKind.KIMI && snapshot.daily.isEmpty() && snapshot.modelUsage.isEmpty() && snapshot.usage != null) {
                    item {
                        Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
                            Text(
                                "近 30 天暂无已出账的消费记录（刚充值还未调用 API 时这里为空；官方账单在次日早 7:00（UTC+8）出账，产生消耗出账后会自动展示按日消费与模型用量）。",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
                // 历史趋势放在积分包板块上方
                item { HistorySection(history, snapshot) }
                if (snapshot.packs.isNotEmpty()) {
                    item { PacksSection(snapshot) }
                }
                item {
                    Text(
                        (snapshot.detailNote ?: "历史快照保存在本机数据库，每次刷新累积，不会上传。"),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun UsageCollectionSection(accounts: List<QuotaAccount>, snapshots: Map<String, QuotaSnapshot>) {
    val collection = remember(accounts, snapshots) { UsageCollector.collect(accounts, snapshots) }
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("合集", style = MiuixTheme.textStyles.subtitle, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                Text("全部账号 · 近 30 天", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("最近一次使用", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                val recent = collection.recent
                if (recent == null) {
                    Text("暂无使用记录（刷新账号并产生消耗后会显示在这里）", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                } else {
                    Text(
                        "${recent.title} · ${recent.lastUsedLabel.orEmpty()}",
                        style = MiuixTheme.textStyles.body1,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    val detail = listOfNotNull(recent.lastUsedDetail, recent.lastUsedAmount)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (detail.isNotBlank()) {
                        Text(detail, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }

            HorizontalDivider(color = MiuixTheme.colorScheme.dividerLine)

            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("各账号近期消耗", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                if (collection.accountSpends.isEmpty()) {
                    Text("暂无可统计的消耗数据", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                } else {
                    collection.accountSpends.forEach { item ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                item.title,
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (item.hasSpend) formatSpendInline(item.money, item.credits) else "暂无消耗",
                                style = MiuixTheme.textStyles.footnote1,
                                color = if (item.hasSpend) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MiuixTheme.colorScheme.dividerLine)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("合计消耗", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                Text(
                    "${formatMoneyTotals(collection.totalMoney)} · ${formatCount(collection.totalCredits, 2)} 积分",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                )
            }

            Row(verticalAlignment = Alignment.Top) {
                Text("最爱用模型", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                val fav = collection.favoriteModel
                if (fav == null) {
                    Text("暂无模型数据", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                } else {
                    Column(modifier = Modifier.weight(1.5f), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            fav.name,
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurface,
                            textAlign = TextAlign.End,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val usage = buildList {
                            if (fav.calls > 0L) add("调用 ${fav.calls} 次")
                            if (fav.tokens > 0L) add("${formatCount(BigDecimal(fav.tokens), 0)} Tokens")
                            if (isEmpty()) add("近期在用")
                            add("来自 ${fav.accountTitles.joinToString("、")}")
                        }.joinToString(" · ")
                        Text(usage, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, textAlign = TextAlign.End)
                    }
                }
            }
        }
    }
}

private fun formatSpendInline(money: Map<String, BigDecimal>, credits: BigDecimal): String {
    val parts = mutableListOf<String>()
    money.forEach { (unit, value) ->
        if (value > BigDecimal.ZERO) parts += "$unit${formatMoneyValue(value)}"
    }
    if (credits > BigDecimal.ZERO) parts += "${formatCount(credits, 2)} 积分"
    return parts.joinToString(" · ").ifBlank { "暂无消耗" }
}

private fun formatMoneyTotals(money: Map<String, BigDecimal>): String =
    if (money.isEmpty()) "¥0.00"
    else money.entries.joinToString(" + ") { (unit, value) -> "$unit${formatMoneyValue(value)}" }

private fun formatMoneyValue(value: BigDecimal): String =
    value.setScale(2, RoundingMode.HALF_UP).toPlainString()

@Composable
private fun StatsSummaryCard(snapshot: QuotaSnapshot) {
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(snapshot.title, style = MiuixTheme.textStyles.title3, color = MiuixTheme.colorScheme.onSurface)
            snapshot.subtitle?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            snapshot.primary?.let { p ->
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        formatPrimaryAmount(p.amount, p.unit),
                        fontSize = 32.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(p.unit, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(Modifier.width(8.dp))
                    Text(p.label, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
            Text(
                "状态：${statusLabel(snapshot.status)} · 更新于 ${formatDateTime(snapshot.fetchedAt)}",
                style = MiuixTheme.textStyles.footnote2,
                color = statusColor(snapshot.status),
            )
            snapshot.staleNote?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MiuixTheme.textStyles.footnote2, color = AppColors.Warn)
            }
        }
    }
}

@Composable
private fun DailySection(daily: List<DailyPoint>, unit: String) {
    val recent = remember(daily) { daily.sortedBy { it.day }.takeLast(7) }
    val maxCost = remember(recent) {
        recent.maxOfOrNull { it.cost.toBigDecimalOrNull() ?: BigDecimal.ZERO } ?: BigDecimal.ZERO
    }
    val isPointsUnit = unit == "积分"
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (isPointsUnit) "按日消耗（最近 ${recent.size} 天）" else "按日消费（最近 ${recent.size} 天）", style = MiuixTheme.textStyles.subtitle, color = MiuixTheme.colorScheme.onSurface)
            val values = recent.map { p ->
                val v = (p.cost.toBigDecimalOrNull() ?: BigDecimal.ZERO).toFloat()
                if (maxCost > BigDecimal.ZERO) (v / maxCost.toFloat()).coerceIn(0.02f, 1f) else 0f
            }
            val labels = recent.map { it.day.takeLast(5) }
            MiniBarChart(values, labels)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                recent.reversed().forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.day, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.width(78.dp))
                        Text(
                            buildString {
                                val costDec = p.cost.toBigDecimalOrNull()
                                if (isPointsUnit) {
                                    append(costDec?.setScale(2, RoundingMode.HALF_UP)?.stripTrailingZeros()?.toPlainString() ?: p.cost).append(" 积分")
                                } else {
                                    append(unit).append(costDec?.setScale(4, RoundingMode.HALF_UP)?.toPlainString() ?: p.cost)
                                }
                                p.original?.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }?.let { append(" · 原价 ").append(unit).append(it.setScale(4, RoundingMode.HALF_UP).toPlainString()) }
                                p.gift?.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }?.let { append(" · 赠金抵扣 ").append(unit).append(it.setScale(4, RoundingMode.HALF_UP).toPlainString()) }
                                p.tokens?.let { append(" · ").append(formatTokens(it)).append(" Tokens") }
                                p.calls?.let { append(" · ").append(it).append(" 次") }
                            },
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelUsageSection(snapshot: QuotaSnapshot, unit: String) {
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("按模型用量（近 30 天）", style = MiuixTheme.textStyles.subtitle, color = MiuixTheme.colorScheme.onSurface)
            snapshot.modelUsage.take(12).forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(m.name, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    Text(
                        buildList {
                            m.cost.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO }?.let {
                                if (unit == "积分") {
                                    add(it.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + " 积分")
                                } else {
                                    add(unit + it.setScale(4, RoundingMode.HALF_UP).toPlainString())
                                }
                            }
                            m.tokens?.let { add(formatCount(BigDecimal(it), 0) + " Tokens") }
                            m.calls?.let { add("$it 次") }
                        }.joinToString(" · ").ifBlank { "-" },
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

@Composable
private fun LedgerSection(snapshot: QuotaSnapshot, kind: ProviderKind?) {
    var filter by rememberSaveable(snapshot.accountId) { mutableStateOf(0) }
    val filterNames = listOf("全部", "支出", "收入")

    val today = LocalDate.now()
    val zone = ZoneId.systemDefault()
    var rangePreset by rememberSaveable(snapshot.accountId) { mutableStateOf(3) } // 默认近 3 天；3/7/30 或 -1 自定义
    var customStart by rememberSaveable(snapshot.accountId) { mutableStateOf(today.minusDays(2).toString()) }
    var customEnd by rememberSaveable(snapshot.accountId) { mutableStateOf(today.toString()) }
    var showRangeDialog by remember { mutableStateOf(false) }

    val (startDate, endDate, rangeLabel) = when (rangePreset) {
        3, 7, 30 -> {
            val st = today.minusDays((rangePreset - 1).toLong())
            Triple(st, today, "近 $rangePreset 天")
        }
        else -> {
            val st = runCatching { LocalDate.parse(customStart) }.getOrDefault(today.minusDays(2))
            val en = runCatching { LocalDate.parse(customEnd) }.getOrDefault(today)
            Triple(st, en, "自定义")
        }
    }
    val startMs = remember(startDate) { startDate.atStartOfDay(zone).toInstant().toEpochMilli() }
    val endMs = remember(endDate) { endDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1L }

    val inRange = remember(snapshot.ledger, startMs, endMs) {
        filterLedgerByRange(snapshot.ledger, startMs, endMs)
    }
    val filtered = remember(inRange, filter) {
        when (filter) {
            1 -> inRange.filter { !it.isIncome }
            2 -> inRange.filter { it.isIncome }
            else -> inRange
        }
    }
    val expenseSum = remember(inRange) {
        inRange.filter { !it.isIncome }.fold(BigDecimal.ZERO) { acc, e -> acc + (e.amount.toBigDecimalOrNull()?.abs() ?: BigDecimal.ZERO) }
    }
    val incomeSum = remember(inRange) {
        inRange.filter { it.isIncome }.fold(BigDecimal.ZERO) { acc, e -> acc + (e.amount.toBigDecimalOrNull()?.abs() ?: BigDecimal.ZERO) }
    }

    var draftStart by remember(showRangeDialog) { mutableStateOf(startDate.toString()) }
    var draftEnd by remember(showRangeDialog) { mutableStateOf(endDate.toString()) }
    var rangeError by remember(showRangeDialog) { mutableStateOf<String?>(null) }

    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("积分收支明细", style = MiuixTheme.textStyles.subtitle, color = MiuixTheme.colorScheme.onSurface)

            // 时间段快捷胶囊：默认近 3 天，点击切换；点「自定义」或下方日期栏可精确改时间
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(3, 7, 30).forEach { days ->
                    val selected = rangePreset == days
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f) else MiuixTheme.colorScheme.secondaryContainer)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { rangePreset = days }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "近${days}天",
                            style = MiuixTheme.textStyles.footnote1,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                        )
                    }
                }
                val customSelected = rangePreset == -1
                Box(
                    modifier = Modifier
                        .weight(1.15f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (customSelected) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f) else MiuixTheme.colorScheme.secondaryContainer)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            draftStart = startDate.toString()
                            draftEnd = endDate.toString()
                            rangeError = null
                            showRangeDialog = true
                        }
                        .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "自定义",
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = if (customSelected) FontWeight.Medium else FontWeight.Normal,
                        color = if (customSelected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                    )
                }
            }

            // 当前时间范围栏（点击打开修改时间弹窗）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        draftStart = startDate.toString()
                        draftEnd = endDate.toString()
                        rangeError = null
                        showRangeDialog = true
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "$startDate 至 $endDate",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Text("修改时间 ›", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.primary)
            }

            // 收支类型分段筛选（全部 / 支出 / 收入）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MiuixTheme.colorScheme.secondaryContainer)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                filterNames.forEachIndexed { idx, name ->
                    val selected = filter == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (selected) MiuixTheme.colorScheme.surfaceContainer else androidx.compose.ui.graphics.Color.Transparent)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { filter = idx }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            name,
                            style = MiuixTheme.textStyles.body2,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            Text(
                "${rangeLabel}共 ${inRange.size} 条：支出 ${formatCount(expenseSum, 2)} 积分 · 收入 ${formatCount(incomeSum, 2)} 积分",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )

            if (filtered.isEmpty()) {
                val hint = when {
                    snapshot.ledger.isNotEmpty() -> "${rangeLabel}内暂无${if (filter == 0) "" else filterNames[filter]}记录。可点击上方「修改时间」切换或自定义日期。"
                    kind == ProviderKind.WORKBUDDY && filter == 2 ->
                        "近 30 天暂未识别到积分发放记录（签到、赠送、套餐发放等积分包入账会显示在这里）。可点击「修改时间」切换近 30 天查看。"
                    kind == ProviderKind.WORKBUDDY ->
                        "近 30 天暂无已加载的单次扣费流水。回到看板下拉刷新（需有效 Cookie）即可拉取。"
                    kind == ProviderKind.TRAE ->
                        "近 30 天暂无已加载的${if (filter == 0) "" else filterNames[filter]}流水。回到看板下拉刷新（需有效 Trae 授权）后拉取逐笔消耗与发放。"
                    else -> "该平台暂无逐笔收支流水，可查看下方按日消费、模型用量与历史趋势。"
                }
                Text(hint, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            } else {
                filtered.take(100).forEachIndexed { index, entry ->
                    if (index > 0) HorizontalDivider(color = MiuixTheme.colorScheme.dividerLine)
                    LedgerRow(entry)
                }
                if (filtered.size > 100) {
                    Text(
                        "仅展示最近 100 条，共 ${filtered.size} 条；可缩小时间范围查看",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }

    OverlayDialog(
        show = showRangeDialog,
        title = "修改收支时间范围",
        summary = "默认近 3 天；可选快捷时段或自定义起止日期（已拉取最近 30 天流水）",
        onDismissRequest = { showRangeDialog = false },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(3, 7, 30).forEach { days ->
                    TextButton(
                        text = "近${days}天",
                        onClick = {
                            rangePreset = days
                            showRangeDialog = false
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            MiuixInput(
                label = "开始日期（yyyy-MM-dd）",
                value = draftStart,
                placeholder = "例如 ${today.minusDays(2)}",
                onValueChange = { draftStart = it.trim() },
            )
            MiuixInput(
                label = "结束日期（yyyy-MM-dd）",
                value = draftEnd,
                placeholder = "例如 $today",
                onValueChange = { draftEnd = it.trim() },
            )
            rangeError?.let {
                Text(it, style = MiuixTheme.textStyles.footnote2, color = AppColors.Danger)
            }
            Row(
                modifier = Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = { showRangeDialog = false },
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        val st = runCatching { LocalDate.parse(draftStart) }.getOrNull()
                        val en = runCatching { LocalDate.parse(draftEnd) }.getOrNull()
                        when {
                            st == null || en == null -> rangeError = "日期格式不正确，请按 yyyy-MM-dd 填写"
                            st.isAfter(en) -> rangeError = "开始日期不能晚于结束日期"
                            en.isAfter(today) -> rangeError = "结束日期不能晚于今天"
                            st.isBefore(today.minusDays(29)) -> rangeError = "目前仅拉取近 30 天流水，开始日期最早可选 ${today.minusDays(29)}"
                            else -> {
                                customStart = st.toString()
                                customEnd = en.toString()
                                rangePreset = -1
                                showRangeDialog = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text("确定")
                }
            }
        }
    }
}

@Composable
private fun LedgerRow(entry: LedgerEntry) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                entry.title,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!entry.subtitle.isNullOrBlank()) {
                Text(
                    entry.subtitle,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            entry.timestampMs?.let {
                Text(formatDateTime(it), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
        Spacer(Modifier.width(12.dp))
        val dec = entry.amount.toBigDecimalOrNull()
        val amtText = dec?.abs()?.stripTrailingZeros()?.toPlainString() ?: entry.amount.trimStart('-', '+')
        val sign = if (entry.isIncome) "+" else "-"
        Text(
            "$sign$amtText ${entry.unit}",
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            color = if (entry.isIncome) AppColors.Good else AppColors.Danger,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun PacksSection(snapshot: QuotaSnapshot) {
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("积分包 / 资源包（当前剩余）", style = MiuixTheme.textStyles.subtitle, color = MiuixTheme.colorScheme.onSurface)
            snapshot.packs.forEachIndexed { index, p ->
                if (index > 0) HorizontalDivider(color = MiuixTheme.colorScheme.dividerLine)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                        Text("${p.amount} ${p.unit}", style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.primary)
                    }
                    val date = p.expireAtMs
                    val daysText = if (date != null) {
                        val days = ((date - System.currentTimeMillis()) / 86_400_000.0).let { if (it >= 0) Math.ceil(it).toInt() else Math.floor(it).toInt() }
                        "${formatDateOnly(date)} 到期（" + (if (days >= 0) "剩 $days 天" else "已过期 ${-days} 天") + "）"
                    } else null
                    val line = listOfNotNull(date?.let { daysText }, p.note).joinToString(" · ")
                    if (line.isNotBlank()) {
                        Text(line, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                }
            }
        }
    }
}

@Composable
private fun HistorySection(history: List<QuotaSnapshot>, current: QuotaSnapshot) {
    val points = remember(history) {
        history.asReversed().mapNotNull { s ->
            val p = s.primary ?: return@mapNotNull null
            val amount = p.amount?.toBigDecimalOrNull() ?: return@mapNotNull null
            if (s.status == com.mastermind.dashboard.data.model.SnapshotStatus.AUTH_EXPIRED) return@mapNotNull null
            Triple(s.fetchedAt, amount, p.unit)
        }
    }
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(16.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("余额 / 积分历史趋势（本机快照）", style = MiuixTheme.textStyles.subtitle, color = MiuixTheme.colorScheme.onSurface)
            if (points.size < 2) {
                Text(
                    "目前累计 ${points.size} 条快照；之后每次刷新会继续累积（最多保留 300 条/账号），即可看到变化趋势。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                val tail = points.takeLast(14)
                val min = tail.minOf { it.second }
                val max = tail.maxOf { it.second }
                val values = tail.map { (_, v, _) ->
                    if (max > min) 0.2f + 0.8f * ((v - min).toFloat() / (max - min).toFloat()) else 0.6f
                }
                MiniBarChart(values, tail.map { formatTimeShort(it.first).take(2).ifBlank { "·" } })
                Text(
                    "区间 ${min.stripTrailingZeros().toPlainString()} ~ ${max.stripTrailingZeros().toPlainString()} ${points.last().third} · 共 ${points.size} 次刷新快照",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(2.dp))
                HorizontalDivider(color = MiuixTheme.colorScheme.dividerLine)
                points.takeLast(5).reversed().forEach { (ts, amount, unit) ->
                    Row {
                        Text(formatDateTime(ts), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(1f))
                        val valText = when {
                            unit == "¥" || unit == "$" -> "$unit${formatCount(amount, 4)}"
                            unit == "%" -> "${formatCount(amount, 1)}%"
                            else -> "${formatCount(amount, 2)} $unit"
                        }
                        Text(valText, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
fun MiniBarChart(values: List<Float>, labels: List<String>) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(132.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        values.forEachIndexed { index, raw ->
            val v = raw.coerceIn(0f, 1f)
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.72f)
                        .height((6f + v * 92f).dp)
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(
                            if (v > 0f) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.primaryContainer,
                        ),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    labels.getOrElse(index) { "" },
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
