package com.mastermind.dashboard.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.model.ProviderKind
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.Months
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun MainScreen(
    onAddAccount: () -> Unit,
    onEditAccount: (String) -> Unit,
    onOpenAuth: (ProviderKind, String) -> Unit,
    requestedTab: Int? = null,
    onTabHandled: () -> Unit = {},
    requestedCheckin: Int = 0,
    onOpenOnboarding: () -> Unit = {},
) {
    val repo = MastermindApp.repository
    val manualCheckinResult by repo.manualCheckinResult.collectAsState()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val showMessage: (String) -> Unit = { msg ->
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    LaunchedEffect(Unit) {
        repo.ensureLoaded()
        repo.refreshAll(force = false)
    }

    // 通知/实时动态卡片点击「查看积分明细」等入口：切换到指定 Tab
    LaunchedEffect(requestedTab) {
        val tab = requestedTab ?: return@LaunchedEffect
        if (tab in 0..2) selectedTab = tab
        onTabHandled()
    }

    // 桌面「签到」快捷方式：切回看板并立即触发所有可签到账号的手动签到（结果经 StateFlow 回调 Snackbar）
    LaunchedEffect(requestedCheckin) {
        if (requestedCheckin <= 0) return@LaunchedEffect
        selectedTab = 0
        showMessage("正在对可签到的账号执行签到…")
        repo.triggerManualCheckin()
    }

    LaunchedEffect(manualCheckinResult) {
        val msg = manualCheckinResult ?: return@LaunchedEffect
        repo.consumeManualCheckinResult()
        showMessage(msg)
    }

    val labels = listOf("看板", "明细", "设置")
    val icons = listOf(MiuixIcons.Home, MiuixIcons.Months, MiuixIcons.Settings)

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(state = snackbarHostState) },
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            HyperOsGlassBottomBar(
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it },
                labels = labels,
                icons = icons,
            )
        },
    ) { padding ->
        val bottom = padding.calculateBottomPadding()
        Box(modifier = Modifier.fillMaxSize()) {
            when (selectedTab) {
                0 -> DashboardTab(
                    onAddAccount = onAddAccount,
                    onEditAccount = onEditAccount,
                    showMessage = showMessage,
                    bottomPadding = bottom,
                )
                1 -> StatsTab(showMessage = showMessage, bottomPadding = bottom)
                else -> SettingsTab(showMessage = showMessage, bottomPadding = bottom, onOpenOnboarding = onOpenOnboarding)
            }
            // 自动更新：新版 APK 下载完成后在 MainScreen 的 Scaffold 内弹出安装确认
            UpdateInstallPrompt()
        }
    }
}

/**
 * 澎湃 OS 4 风格紧凑悬浮底栏（Miuix Surface / 色阶）：
 * - 选中背景是一整块带阴影的独立胶囊滑块：支持手指按住横向拖动、1:1 跟手移动，拖动中只更新高亮样式不切换页面，
 *   松手时才按滑块中心所在项打开对应页面并弹性吸附；
 * - 直接点击某一项时，松手后切换页面，滑块以弹簧动画从当前位置滑过去；
 * - 左侧磨砂胶囊图标在上文字在下，右侧独立圆形快捷刷新按钮。
 */
@Composable
private fun HyperOsGlassBottomBar(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    labels: List<String>,
    icons: List<ImageVector>,
) {
    val scope = rememberCoroutineScope()
    val repo = MastermindApp.repository
    var refreshing by remember { mutableStateOf(false) }

    val darkScheme = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val glassColor = if (darkScheme) {
        MiuixTheme.colorScheme.surfaceContainer.copy(alpha = 0.96f)
    } else {
        MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.90f)
    }
    val indicatorColor = if (darkScheme) MiuixTheme.colorScheme.surfaceContainerHigh else MiuixTheme.colorScheme.surface
    val borderStroke = BorderStroke(0.7.dp, MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.7f))

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(percent = 50),
            color = glassColor,
            contentColor = MiuixTheme.colorScheme.onSurface,
            border = borderStroke,
            shadowElevation = 10.dp,
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
            ) {
                val count = labels.size.coerceAtLeast(1)
                val itemWidth = maxWidth / count
                val itemWidthPx = with(LocalDensity.current) { itemWidth.toPx() }
                val maxOffsetPx = (itemWidthPx * (count - 1)).coerceAtLeast(0f)
                val itemHeight = 44.dp

                val pillOffset = remember { Animatable(0f) }
                val isDragging = remember { mutableStateOf(false) }
                // 合流跟随目标：手指每帧只写 StateFlow，由单一协程顺序消费，避免每帧 scope.launch 造成协程堆积
                val followTarget = remember { kotlinx.coroutines.flow.MutableStateFlow<Float?>(null) }
                var highlightTab by remember { mutableIntStateOf(selectedTab) }
                val currentSelected by rememberUpdatedState(selectedTab)
                val currentOnSelect by rememberUpdatedState(onSelectTab)

                LaunchedEffect(Unit) {
                    followTarget.collect { target ->
                        if (target != null) pillOffset.snapTo(target)
                    }
                }

                LaunchedEffect(selectedTab, itemWidthPx) {
                    if (!isDragging.value) {
                        highlightTab = selectedTab
                        pillOffset.animateTo(
                            targetValue = selectedTab.coerceIn(0, count - 1) * itemWidthPx,
                            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .pointerInput(count, itemWidthPx, maxOffsetPx) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                val startX = down.position.x
                                var lastX = startX
                                var dragStarted = false
                                val slop = viewConfiguration.touchSlop

                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    val change = event.changes.firstOrNull { it.id == down.id }
                                    if (change == null || !change.pressed) {
                                        // 松手：点击落在哪项就跳到那项；拖动后则吸附到滑块中心所在项
                                        val target = if (dragStarted) {
                                            (
                                                (pillOffset.value + itemWidthPx / 2f) / itemWidthPx
                                                ).toInt().coerceIn(0, count - 1)
                                        } else {
                                            (startX / itemWidthPx).toInt().coerceIn(0, count - 1)
                                        }
                                        // 松手才切换页面，高亮落到哪一项就打开哪一项
                                        isDragging.value = false
                                        followTarget.value = null
                                        highlightTab = target
                                        if (target != currentSelected) currentOnSelect(target)
                                        scope.launch {
                                            pillOffset.animateTo(
                                                targetValue = target * itemWidthPx,
                                                animationSpec = spring(dampingRatio = 0.72f, stiffness = 440f),
                                            )
                                        }
                                        break
                                    }
                                    val x = change.position.x
                                    val dx = x - lastX
                                    lastX = x
                                    if (!dragStarted && abs(x - startX) > slop) {
                                        dragStarted = true
                                        isDragging.value = true
                                        scope.launch { pillOffset.stop() }
                                    }
                                    if (dragStarted) {
                                        change.consume()
                                        // 手指拖动时滑块 1:1 跟手、只移动本地高亮，不切换页面
                                        val newPos = (pillOffset.value + dx).coerceIn(0f, maxOffsetPx)
                                        followTarget.value = newPos
                                        val hoverIndex = (
                                            (newPos + itemWidthPx / 2f) / itemWidthPx
                                            ).toInt().coerceIn(0, count - 1)
                                        if (hoverIndex != highlightTab) highlightTab = hoverIndex
                                    }
                                }
                            }
                        },
                ) {
                    // 单个跟手滑块
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(pillOffset.value.roundToInt(), 0) }
                            .width(itemWidth)
                            .height(itemHeight)
                            .shadow(elevation = 8.dp, shape = RoundedCornerShape(percent = 50))
                            .clip(RoundedCornerShape(percent = 50))
                            .background(indicatorColor),
                    )

                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        labels.forEachIndexed { index, label ->
                            val selected = highlightTab == index
                            val itemTint by animateColorAsState(
                                targetValue = if (selected) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                animationSpec = tween(durationMillis = 180),
                                label = "hyperOsTabTint",
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(itemHeight),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = icons[index],
                                    contentDescription = label,
                                    tint = itemTint,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.height(1.dp))
                                Text(
                                    text = label,
                                    style = MiuixTheme.textStyles.footnote2,
                                    fontSize = 10.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                                    color = itemTint,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        Surface(
            onClick = {
                if (refreshing) return@Surface
                refreshing = true
                scope.launch {
                    runCatching { repo.refreshAll(force = true) }
                    refreshing = false
                }
            },
            modifier = Modifier.size(50.dp),
            shape = CircleShape,
            color = glassColor,
            contentColor = MiuixTheme.colorScheme.onSurface,
            border = borderStroke,
            shadowElevation = 10.dp,
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = MiuixIcons.Refresh,
                    contentDescription = "刷新全部账号",
                    tint = if (refreshing) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.size(21.dp),
                )
            }
        }
    }
}
