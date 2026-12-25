package com.mastermind.dashboard.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.ui.BrandBadge
import com.mastermind.dashboard.ui.dragReorderItem
import com.mastermind.dashboard.ui.rememberDragReorderState
import com.mastermind.dashboard.ui.theme.MastermindTheme
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Sort
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 小组件添加/重配置页（Miuix 界面）：
 * - 2×2 最多 4 个账号，4×2 最多 6 个账号；列表顺序即卡片内排列顺序，长按拖动可调整顺序（带拾起/让位/回弹动画）
 * - 2×4 固定展示按 App 首页排序的前 6 个账号；长按拖动会同步调整 App 首页顺序
 */
class WidgetConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: intent?.extras?.getInt("appWidgetId", AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val cancelResult = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        setResult(RESULT_CANCELED, cancelResult)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        MastermindApp.repository.ensureLoaded()
        setContent {
            MastermindTheme {
                WidgetConfigScreen(
                    appWidgetId = appWidgetId,
                    onFinish = { finish() },
                )
            }
        }
    }
}

private fun shapeOf(context: Context, appWidgetId: Int): WidgetRenderer.Shape {
    val manager = AppWidgetManager.getInstance(context) ?: return WidgetRenderer.Shape.SQUARE
    val clsName = manager.getAppWidgetInfo(appWidgetId)?.provider?.className.orEmpty()
    return when {
        clsName.endsWith("MastermindWidgetProviderWide") -> WidgetRenderer.Shape.WIDE
        clsName.endsWith("MastermindWidgetProviderTall") -> WidgetRenderer.Shape.TALL
        else -> WidgetRenderer.Shape.SQUARE
    }
}

private fun renderThisWidget(context: Context, appWidgetId: Int) {
    val manager = AppWidgetManager.getInstance(context) ?: return
    val info = manager.getAppWidgetInfo(appWidgetId) ?: return
    val cls = runCatching { Class.forName(info.provider.className) }.getOrNull() ?: return
    MastermindWidgetProvider.renderWidget(context, manager, appWidgetId, cls)
}

@Composable
private fun WidgetConfigScreen(appWidgetId: Int, onFinish: () -> Unit) {
    val context = LocalContext.current
    val act = context as? android.app.Activity
    val repo = MastermindApp.repository
    val scope = rememberCoroutineScope()
    val accounts by repo.accounts.collectAsState()
    val shape = remember(appWidgetId) { shapeOf(context, appWidgetId) }
    val limit = WidgetRenderer.maxAccounts(shape)
    val isTall = shape == WidgetRenderer.Shape.TALL
    val sizeTitle = when (shape) {
        WidgetRenderer.Shape.SQUARE -> "2×2 卡片设置"
        WidgetRenderer.Shape.WIDE -> "4×2 卡片设置"
        WidgetRenderer.Shape.TALL -> "2×4 卡片设置"
    }
    val listState = rememberLazyListState()
    var orderedIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<List<String>?>(null) }
    var showEmptyWarn by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        repo.reloadFromDb()
        if (orderedIds.isEmpty()) {
            val all = repo.accounts.value
            if (isTall) {
                orderedIds = (all.filter { it.enabled } + all.filter { !it.enabled }).map { it.id }
                selectedIds = emptyList()
            } else {
                val saved = WidgetDataStore.readSelection(context, appWidgetId)
                    ?.filter { id -> all.any { it.id == id } }
                    ?.take(limit)
                val initialSelected = saved ?: all.filter { it.enabled }.map { it.id }.take(limit)
                val rest = all.map { it.id }.filter { it !in initialSelected }
                orderedIds = initialSelected + rest
                selectedIds = initialSelected
            }
        }
    }

    val accountById = remember(accounts) { accounts.associateBy { it.id } }
    val displayAccounts = remember(accounts, orderedIds) {
        orderedIds.mapNotNull { accountById[it] } + accounts.filter { it.id !in orderedIds }
    }
    val tallTopIds = remember(accounts, orderedIds) {
        orderedIds.filter { accountById[it]?.enabled == true }.take(6).toSet()
    }

    val dragState = rememberDragReorderState(
        listState = listState,
        onMove = { fromKey, toKey ->
            val fromId = fromKey as? String
            val toId = toKey as? String
            if (fromId == null || toId == null) {
                false
            } else if (isTall && !(accountById[fromId]?.enabled == true && accountById[toId]?.enabled == true)) {
                false
            } else {
                val cur = orderedIds.toMutableList()
                val from = cur.indexOf(fromId)
                val to = cur.indexOf(toId)
                if (from >= 0 && to >= 0 && from != to) {
                    cur.removeAt(from)
                    cur.add(to, fromId)
                    orderedIds = cur
                    true
                } else {
                    false
                }
            }
        },
        onDrop = {
            if (isTall) {
                val order = orderedIds
                scope.launch {
                    repo.reorderAccounts(order)
                    renderThisWidget(context, appWidgetId)
                }
            }
        },
    )

    fun save() {
        val ids = orderedIds.filter { selectedIds?.contains(it) == true }
        if (ids.isEmpty()) {
            showEmptyWarn = true
            return
        }
        WidgetDataStore.writeSelection(context, appWidgetId, ids.take(limit))
        renderThisWidget(context, appWidgetId)
        act?.setResult(
            android.app.Activity.RESULT_OK,
            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
        )
        onFinish()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            SmallTopAppBar(
                title = sizeTitle,
                navigationIcon = {
                    IconButton(onClick = onFinish) {
                        Icon(MiuixIcons.Back, contentDescription = "返回")
                    }
                },
            )
        },
        bottomBar = {
            Surface(color = MiuixTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        if (isTall) "固定展示前 6 个账号 · 长按拖动调整顺序（与 App 首页同步）"
                        else "已选 ${selectedIds?.size ?: 0} / $limit 个 · 长按拖动调整卡片内顺序",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (!isTall) {
                            TextButton(
                                text = "取消",
                                onClick = onFinish,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Button(
                            onClick = {
                                if (isTall) {
                                    scope.launch {
                                        if (orderedIds.isNotEmpty()) repo.reorderAccounts(orderedIds)
                                        renderThisWidget(context, appWidgetId)
                                        act?.setResult(
                                            android.app.Activity.RESULT_OK,
                                            Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
                                        )
                                        onFinish()
                                    }
                                } else {
                                    save()
                                }
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) {
                            Text(if (isTall) "知道了" else "保存设置")
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = padding.calculateTopPadding() + 6.dp,
                    bottom = padding.calculateBottomPadding() + 16.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "intro") {
                    Card(insideMargin = PaddingValues(16.dp)) {
                        Text(
                            if (isTall) "此尺寸固定展示 App 首页前 6 个启用账号。长按任意账号拖动即可调整顺序，App 首页同步生效；需要换展示账号请在首页调整或停用账号。"
                            else "勾选这块卡片要显示的账号，最多 $limit 个；列表顺序就是卡片内的排列顺序，长按任意账号即可拖动调整。点桌面卡片可随时打开本页修改。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                if (accounts.isEmpty()) {
                    item(key = "empty") {
                        Card(insideMargin = PaddingValues(16.dp)) {
                            Text(
                                "还没有添加任何平台账号；可以先返回，去 App 添加账号后再配置小组件。",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                } else {
                    items(displayAccounts, key = { it.id }) { account ->
                        val draggable = !isTall || account.enabled
                        val rowModifier = if (draggable) {
                            dragReorderItem(
                                key = account.id,
                                state = dragState,
                                cornerRadius = CardDefaults.CornerRadius,
                            )
                        } else {
                            Modifier
                        }
                        val checked = if (isTall) {
                            account.enabled && account.id in tallTopIds
                        } else {
                            selectedIds?.contains(account.id) == true
                        }
                        AccountConfigRow(
                            account = account,
                            checked = checked,
                            switchEnabled = !isTall,
                            onCheckedChange = { wantChecked ->
                                val cur = selectedIds.orEmpty()
                                if (wantChecked) {
                                    if (cur.size >= limit) {
                                        Toast.makeText(context, "最多只能选 $limit 个账号", Toast.LENGTH_SHORT).show()
                                    } else if (!cur.contains(account.id)) {
                                        selectedIds = cur + account.id
                                    }
                                } else {
                                    selectedIds = cur - account.id
                                }
                            },
                            modifier = rowModifier,
                        )
                    }
                }
            }

            if (showEmptyWarn) {
                OverlayDialog(
                    show = true,
                    title = "至少选择一个账号",
                    summary = "请勾选 1~$limit 个账号后再保存。",
                    onDismissRequest = { showEmptyWarn = false },
                ) {
                    Button(
                        onClick = { showEmptyWarn = false },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text("知道了")
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountConfigRow(
    account: QuotaAccount,
    checked: Boolean,
    switchEnabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BrandBadge(account.kind, size = 32.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    account.label.ifBlank { account.kind.displayName },
                    style = MiuixTheme.textStyles.subtitle,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${account.kind.displayName} · ${account.kind.shortLabel}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = switchEnabled,
            )
            Spacer(Modifier.width(10.dp))
            Icon(
                imageVector = MiuixIcons.Sort,
                contentDescription = "长按拖动排序",
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
