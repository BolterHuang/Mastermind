package com.mastermind.dashboard.ui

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.SnapshotStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Add
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.math.BigDecimal

@Composable
fun DashboardTab(
    onAddAccount: () -> Unit,
    onEditAccount: (String) -> Unit,
    showMessage: (String) -> Unit,
    bottomPadding: Dp = 0.dp,
) {
    val repo = MastermindApp.repository
    val accounts by repo.accounts.collectAsState()
    val snapshots by repo.snapshots.collectAsState()
    val refreshingIds by repo.refreshingIds.collectAsState()
    val scope = rememberCoroutineScope()
    val scrollBehavior = MiuixScrollBehavior()
    val listState = rememberLazyListState()
    var localRefreshing by remember { mutableStateOf(false) }
    val pullState = rememberPullToRefreshState()
    val isRefreshing = localRefreshing

    val enabledAccounts = accounts.filter { it.enabled }
    // 拖动排序会话中的临时顺序（松手落库后清空，回到数据库顺序）
    var dragOrder by remember { mutableStateOf<List<String>?>(null) }
    val orderedAccounts = remember(enabledAccounts, dragOrder) {
        val order = dragOrder
        if (order == null) {
            enabledAccounts
        } else {
            val byId = enabledAccounts.associateBy { it.id }
            order.mapNotNull { byId[it] } + enabledAccounts.filter { it.id !in order }
        }
    }
    val dragState = rememberDragReorderState(
        listState = listState,
        onMove = { fromKey, toKey ->
            val fromId = fromKey as? String
            val toId = toKey as? String
            if (fromId == null || toId == null) {
                false
            } else {
                val cur = orderedAccounts.map { it.id }.toMutableList()
                val from = cur.indexOf(fromId)
                val to = cur.indexOf(toId)
                if (from >= 0 && to >= 0 && from != to) {
                    cur.removeAt(from)
                    cur.add(to, fromId)
                    dragOrder = cur
                    true
                } else {
                    false
                }
            }
        },
        onDrop = {
            val order = dragOrder
            if (order != null) {
                scope.launch {
                    val fullOrder = order + accounts.filter { !it.enabled }.map { it.id }
                    repo.reorderAccounts(fullOrder)
                    dragOrder = null
                }
            }
        },
    )

    fun refreshNow() {
        if (localRefreshing) return
        localRefreshing = true
        scope.launch {
            val startedAt = System.currentTimeMillis()
            try {
                val results = repo.refreshAll(force = true)
                val failed = results.count { it.status == SnapshotStatus.NETWORK_ERROR || it.status == SnapshotStatus.PARSE_ERROR }
                showMessage(
                    if (results.isEmpty()) "还没有添加账号" else if (failed > 0) "刷新完成，其中 $failed 个失败（详见卡片）" else "已刷新 ${results.size} 个账号",
                )
            } finally {
                // 网络很快返回时也保证刷新指示器完整展开并停留一小段时间，动画不会一闪而过
                val elapsed = System.currentTimeMillis() - startedAt
                if (elapsed < MIN_REFRESH_ANIM_MS) delay(MIN_REFRESH_ANIM_MS - elapsed)
                localRefreshing = false
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = "额度看板",
                largeTitle = "额度看板",
                actions = {
                    IconButton(onClick = { refreshNow() }) {
                        Icon(MiuixIcons.Refresh, contentDescription = "全部刷新")
                    }
                    IconButton(onClick = onAddAccount) {
                        Icon(MiuixIcons.Add, contentDescription = "添加账号")
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize()) {
            PullToRefresh(
                isRefreshing = isRefreshing,
                onRefresh = { refreshNow() },
                pullToRefreshState = pullState,
                topAppBarScrollBehavior = scrollBehavior,
                // 让刷新指示器从 TopAppBar 下沿展开，而不是被大标题栏盖住（此前必须一直拉长指示器才能露出来）
                contentPadding = PaddingValues(top = padding.calculateTopPadding()),
                refreshTexts = listOf("下拉刷新", "松手刷新", "正在刷新…", "刷新完成"),
                refreshTextStyle = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = bottomPadding + 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (orderedAccounts.isEmpty()) {
                        item(key = "empty") {
                            EmptyDashboardCard(onAddAccount)
                        }
                    } else {
                        item(key = "summary") {
                            SummaryCard(orderedAccounts, snapshots)
                        }
                        items(orderedAccounts, key = { it.id }) { account ->
                            val itemModifier = dragReorderItem(
                                key = account.id,
                                state = dragState,
                                cornerRadius = CardDefaults.CornerRadius,
                            )
                            AccountCard(
                                account = account,
                                snapshot = snapshots[account.id],
                                isLoading = account.id in refreshingIds,
                                modifier = itemModifier,
                                onClick = { onEditAccount(account.id) },
                                onAction = { action ->
                                    scope.launch {
                                        showMessage("正在执行操作…")
                                        val result = repo.runAction(account.id, action)
                                        showMessage(result.message)
                                    }
                                },
                            )
                        }
                        item(key = "tip") {
                            Text(
                                "长按卡片可拖动调整顺序 · 下拉刷新 · 点击卡片可编辑或重新授权 · 数据仅保存在本机",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val MIN_REFRESH_ANIM_MS = 650L

@Composable
private fun EmptyDashboardCard(onAddAccount: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("欢迎使用 Mastermind", style = MiuixTheme.textStyles.title2, color = MiuixTheme.colorScheme.onSurface)
            Text(
                "一个页面汇总查看 DeepSeek、小米 MiMo、WorkBuddy、Trae、Qoder、Kimi 以及各类中转站的余额、积分、用量与到期时间。所有凭据仅加密保存在本机。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(2.dp))
            Button(
                onClick = onAddAccount,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text("添加第一个平台账号", style = MiuixTheme.textStyles.button)
            }
        }
    }
}

@Composable
private fun SummaryCard(accounts: List<QuotaAccount>, snapshots: Map<String, QuotaSnapshot>) {
    val totals = remember(accounts, snapshots) {
        val map = mutableMapOf<String, BigDecimal>()
        var count = 0
        for (a in accounts) {
            val snap = snapshots[a.id] ?: continue
            val p = snap.primary ?: continue
            if (p.unit != "¥" && p.unit != "$") continue
            val amount = p.amount?.toBigDecimalOrNull() ?: continue
            if (snap.status == SnapshotStatus.AUTH_EXPIRED) continue
            map[p.unit] = (map[p.unit] ?: BigDecimal.ZERO) + amount
            count++
        }
        map to count
    }
    val (map, count) = totals
    if (count == 0) return
    Card(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "钱包余额合计",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                map.forEach { (unit, sum) ->
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(unit, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Spacer(Modifier.width(1.dp))
                        Text(
                            sum.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(),
                            style = MiuixTheme.textStyles.title3,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
        Text(
            "仅合计 ¥ / $ 钱包余额，积分与 Credits 不折算混加（共 $count 个账号）",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}
