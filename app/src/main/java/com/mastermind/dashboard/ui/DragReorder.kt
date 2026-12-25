package com.mastermind.dashboard.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 仿 MIUI / 澎湃 OS 长按拖动排序控制器（LazyColumn 版）：
 * - 长按拾起：触感反馈、卡片轻微放大（1.035x）+ 投影浮起；
 * - 拖动中：卡片 1:1 跟手，被跨越的卡片通过 LazyColumn 的 placement 弹簧动画让位；
 * - 每跨越一项触发一次轻触感反馈；
 * - 靠近列表上下边缘时自动滚动；
 * - 松手后以弹簧动画归位（残余位移平滑收回到槽位）。
 *
 * 关键点：被拖动项用「拖动起点在列表坐标系中的锚点 − 当前布局偏移」计算 translationY，
 * 因此列表顺序变化（重排）或自动滚动时视觉位置不会跳动。
 */
@Stable
class DragReorderState internal constructor(
    val listState: LazyListState,
    private val scope: CoroutineScope,
    private val haptic: HapticFeedback,
    private val density: Density,
    private val onMove: (fromKey: Any, toKey: Any) -> Boolean,
    private val onDrop: () -> Unit,
) {
    var draggingKey by mutableStateOf<Any?>(null)
        private set
    var settlingKey by mutableStateOf<Any?>(null)
        private set

    private var startOffset by mutableIntStateOf(0)
    private var dragDelta by mutableFloatStateOf(0f)
    private var lastHoverKey: Any? = null
    private val settle = Animatable(0f)
    private var autoScrollJob: Job? = null

    /** 开始长按拖动；找不到该项布局信息时返回 false。 */
    fun begin(key: Any): Boolean {
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return false
        draggingKey = key
        startOffset = info.offset
        dragDelta = 0f
        lastHoverKey = null
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        startAutoScroll()
        return true
    }

    fun drag(deltaY: Float) {
        if (draggingKey == null) return
        dragDelta += deltaY
        swapIfNeeded()
    }

    fun end() {
        val key = draggingKey ?: return
        autoScrollJob?.cancel()
        autoScrollJob = null
        val curOffset = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset
        val residual = if (curOffset != null) startOffset + dragDelta - curOffset else 0f
        draggingKey = null
        lastHoverKey = null
        onDrop()
        if (abs(residual) < 0.5f) return
        settlingKey = key
        scope.launch {
            settle.snapTo(residual)
            settle.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 520f))
            if (settlingKey == key) settlingKey = null
        }
    }

    internal fun translationYFor(key: Any): Float {
        return when {
            draggingKey == key -> {
                val cur = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.offset ?: startOffset
                startOffset + dragDelta - cur
            }
            settlingKey == key -> settle.value
            else -> 0f
        }
    }

    private fun swapIfNeeded() {
        val key = draggingKey ?: return
        val visible = listState.layoutInfo.visibleItemsInfo
        val dragged = visible.firstOrNull { it.key == key } ?: return
        val visualTop = startOffset + dragDelta
        val visualBottom = visualTop + dragged.size
        val target = visible.firstOrNull { other ->
            if (other.key == key || other.key == settlingKey) return@firstOrNull false
            val middle = other.offset + other.size / 2f
            middle in visualTop..visualBottom
        } ?: return
        val moved = onMove(key, target.key)
        if (moved && target.key != lastHoverKey) {
            lastHoverKey = target.key
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    private fun startAutoScroll() {
        autoScrollJob?.cancel()
        val edgePx = with(density) { 88.dp.toPx() }
        val maxSpeedPx = with(density) { 16.dp.toPx() }
        autoScrollJob = scope.launch {
            var lastFrame = 0L
            while (isActive && draggingKey != null) {
                val key = draggingKey ?: break
                val info = listState.layoutInfo
                val size = info.visibleItemsInfo.firstOrNull { it.key == key }?.size ?: 0
                val top = startOffset + dragDelta
                val bottom = top + size
                val viewportTop = info.viewportStartOffset
                val viewportBottom = info.viewportEndOffset
                // 先判断是否在边缘：不在边缘时不注册逐帧回调（withFrameNanos），改为低频轻量检查，避免长按不动时空转 CPU
                val nearBottom = bottom > viewportBottom - edgePx && dragDelta > 0f && listState.canScrollForward
                val nearTop = top < viewportTop + edgePx && dragDelta < 0f && listState.canScrollBackward
                if (!nearBottom && !nearTop) {
                    lastFrame = 0L
                    delay(48)
                    continue
                }
                val frameTime = withFrameNanos { it }
                val dt = if (lastFrame == 0L) 16f else ((frameTime - lastFrame) / 1_000_000f).coerceIn(4f, 32f)
                lastFrame = frameTime
                val maxStep = maxSpeedPx * dt / 16f
                val dy = when {
                    nearBottom -> {
                        val over = ((bottom - (viewportBottom - edgePx)) / edgePx).coerceIn(0f, 1f)
                        maxStep * over
                    }
                    else -> {
                        val over = (((viewportTop + edgePx) - top) / edgePx).coerceIn(0f, 1f)
                        -maxStep * over
                    }
                }
                if (dy != 0f) {
                    val consumed = listState.scrollBy(dy)
                    if (consumed != 0f) swapIfNeeded()
                }
            }
        }
    }
}

@Composable
fun rememberDragReorderState(
    listState: LazyListState,
    onMove: (fromKey: Any, toKey: Any) -> Boolean,
    onDrop: () -> Unit = {},
): DragReorderState {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnDrop by rememberUpdatedState(onDrop)
    return remember(listState, scope, haptic, density) {
        DragReorderState(
            listState = listState,
            scope = scope,
            haptic = haptic,
            density = density,
            onMove = { from, to -> currentOnMove(from, to) },
            onDrop = { currentOnDrop() },
        )
    }
}

/**
 * 给 LazyColumn 的某一项加上「长按拖动排序」能力。
 * - 长按：拾起并放大、浮起投影；移动超过 touchSlop 前不拦截，正常滚动/点击不受影响；
 * - 拖动中：消费事件，避免触发列表滚动和下拉刷新；
 * - 非拖动项使用 animateItem() 在重排时弹性让位；被拖动项跳过 animateItem 以免与跟手位移打架。
 */
@Composable
fun LazyItemScope.dragReorderItem(
    key: Any,
    state: DragReorderState,
    cornerRadius: Dp = 16.dp,
): Modifier {
    val isDragging = state.draggingKey == key
    val isLifted = isDragging || state.settlingKey == key
    val scale by animateFloatAsState(
        targetValue = if (isDragging) 1.035f else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 520f),
        label = "reorderScale",
    )
    val elevation by animateDpAsState(
        targetValue = if (isLifted) 18.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 500f),
        label = "reorderElevation",
    )
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val currentState by rememberUpdatedState(state)

    return Modifier
        .pointerInput(key) {
            coroutineScope {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var dragging = false
                    var totalMove = 0f
                    val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                    val touchSlop = viewConfiguration.touchSlop
                    val holdJob = launch {
                        // 比系统长按判定略早一点拾起（约 60ms），避免手指刚好在长按阈值处开始移动时被判定为滚动
                        delay((longPressTimeout - 60L).coerceAtLeast(260L))
                        if (currentState.begin(key)) dragging = true
                    }
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (dragging) {
                                    change.consume()
                                    dragging = false
                                    currentState.end()
                                }
                                break
                            }
                            if (dragging) {
                                val deltaY = change.positionChange().y
                                change.consume()
                                currentState.drag(deltaY)
                            } else {
                                totalMove += change.positionChange().getDistance()
                                if (totalMove > touchSlop) holdJob.cancel()
                            }
                        }
                    } finally {
                        holdJob.cancel()
                        if (dragging) currentState.end()
                    }
                }
            }
        }
        .then(if (isDragging) Modifier else Modifier.animateItem())
        .graphicsLayer {
            translationY = currentState.translationYFor(key)
            scaleX = scale
            scaleY = scale
            shadowElevation = elevation.toPx()
            this.shape = shape
            clip = false
        }
}
