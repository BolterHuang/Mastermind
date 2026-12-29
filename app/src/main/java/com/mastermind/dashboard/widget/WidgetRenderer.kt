package com.mastermind.dashboard.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.mastermind.dashboard.R
import com.mastermind.dashboard.data.model.ProviderKind
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.roundToInt

/**
 * 按更新后的 `widget-design-preview.html` 渲染 RemoteViews：
 * - 2×2 / 4×2 固定顶栏：左侧徽标+平台名（1 个）或星标+「N 个账号」（多个），右侧时间与「↻ 更新」胶囊按钮
 * - 2×2：最多 4 个（1 = 大数字 solo；2~3 = 纵向堆叠行；4 = 2×2 网格）
 * - 4×2：最多 6 个（1 = 全宽 solo；2~3 = 带分隔线的等分列；4 = 2×2 网格；5~6 = 3×2 网格）
 * - 2×4：固定 6 条等分条目 + 顶部「额度总览 + 时间 + 更新」+ 底部按币种合计条
 * - 交互：点「更新」按钮只触发刷新；点卡片其他任意区域打开该实例的卡片设置页
 */
object WidgetRenderer {

    enum class Shape { SQUARE, WIDE, TALL }

    fun shapeFor(minWidthDp: Int, minHeightDp: Int): Shape = when {
        minHeightDp >= 240 && minWidthDp < 230 -> Shape.TALL
        minWidthDp >= 230 -> Shape.WIDE
        else -> Shape.SQUARE
    }

    fun maxAccounts(shape: Shape): Int = when (shape) {
        Shape.SQUARE -> 4
        Shape.WIDE -> 6
        Shape.TALL -> 6
    }

    private fun configPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
        val intent = Intent(context, WidgetConfigActivity::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            putExtra("appWidgetId", appWidgetId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            appWidgetId * 31 + 7,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun build(
        context: Context,
        shape: Shape,
        appWidgetId: Int,
        providerClass: Class<*>,
        items: List<WidgetItem>,
        updatedAt: Long,
    ): RemoteViews {
        val pkg = context.packageName
        val root = RemoteViews(
            pkg,
            when (shape) {
                Shape.SQUARE -> R.layout.widget_layout_2x2
                Shape.WIDE -> R.layout.widget_layout_4x2
                Shape.TALL -> R.layout.widget_layout_2x4
            },
        )
        root.setImageViewBitmap(R.id.widget_bg, WidgetCardBackground.create(context, shape))

        val configPi = configPendingIntent(context, appWidgetId)
        root.setOnClickPendingIntent(R.id.widget_root, configPi)
        root.setOnClickPendingIntent(
            R.id.widget_refresh,
            PendingIntent.getBroadcast(
                context, appWidgetId,
                Intent(context, providerClass)
                .setAction(MastermindWidgetProvider.ACTION_REFRESH)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )

        root.setTextViewText(R.id.widget_updated, WidgetDataStore.formatTime(updatedAt))
        val list = items.take(maxAccounts(shape))
        if (shape != Shape.TALL) {
            if (list.isEmpty()) {
                bindBarBadge(root, null)
                root.setTextViewText(R.id.widget_bar_name, "Mastermind")
            } else if (list.size == 1) {
                bindBarBadge(root, list.first())
                root.setTextViewText(R.id.widget_bar_name, list.first().label)
            } else {
                bindBarBadge(root, null)
                root.setTextViewText(R.id.widget_bar_name, "${list.size} 个账号")
            }
        }
        if (list.isEmpty()) {
            root.setViewVisibility(R.id.widget_empty, View.VISIBLE)
            root.setViewVisibility(R.id.widget_container, View.INVISIBLE)
            if (shape == Shape.TALL) root.setViewVisibility(R.id.widget_summary, View.GONE)
            return root
        }
        root.setViewVisibility(R.id.widget_empty, View.GONE)
        root.setViewVisibility(R.id.widget_container, View.VISIBLE)
        val container = R.id.widget_container
        // 宿主在相同 layoutId 下可能复用已 inflate 的根 View 并再次执行 AddViewAction；
        // 先清空容器可避免多次刷新后子项不断叠加。
        root.removeAllViews(container)

        when (shape) {
            Shape.SQUARE -> when (list.size) {
                1 -> root.addView(container, solo(context, list[0], wide = false, configPi = configPi))
                in 2..3 -> {
                    root.addView(container, RemoteViews(pkg, R.layout.widget_space_5))
                    list.forEach { item ->
                        root.addView(container, row(context, item, configPi))
                    }
                    root.addView(container, RemoteViews(pkg, R.layout.widget_space_5))
                }
                else -> fillGrid(context, root, container, list.take(4), rows = 2, cols = 2, wideCells = false, configPi = configPi)
            }

            Shape.WIDE -> when (list.size) {
                1 -> root.addView(container, solo(context, list[0], wide = true, configPi = configPi))
                in 2..3 -> {
                    val holder = RemoteViews(pkg, R.layout.widget_row_holder)
                    list.forEachIndexed { index, item ->
                        holder.addView(R.id.widget_row, col(context, item, n3 = list.size == 3, showDivider = index > 0, configPi = configPi))
                    }
                    root.addView(container, holder)
                }
                4 -> fillGrid(context, root, container, list, rows = 2, cols = 2, wideCells = true, configPi = configPi)
                else -> fillGrid(context, root, container, list, rows = 2, cols = 3, wideCells = true, configPi = configPi)
            }

            Shape.TALL -> {
                list.take(6).forEach { root.addView(container, tallItem(context, it, configPi)) }
                val warns = list.count { it.state == WidgetItemState.WARNING }
                val expired = list.count { it.state == WidgetItemState.AUTH_EXPIRED }
                root.setViewVisibility(R.id.widget_summary, View.VISIBLE)
                root.setTextViewText(
                    R.id.widget_summary_left,
                    "${list.size} 个账号" +
                        (if (warns > 0) " · $warns 预警" else "") +
                        (if (expired > 0) " · $expired 需重登" else ""),
                )
                val sums = sumByCurrency(list)
                root.setTextViewText(R.id.widget_summary_right, sums.ifBlank { "—" })
            }
        }
        return root
    }

    // ---------- 网格 ----------

    private fun fillGrid(
        context: Context,
        root: RemoteViews,
        container: Int,
        items: List<WidgetItem>,
        rows: Int,
        cols: Int,
        wideCells: Boolean,
        configPi: PendingIntent,
    ) {
        val pkg = context.packageName
        root.addView(container, RemoteViews(pkg, R.layout.widget_space_5))
        var index = 0
        for (r in 0 until rows) {
            val holder = RemoteViews(pkg, R.layout.widget_row_holder)
            for (c in 0 until cols) {
                val item = items.getOrNull(index)
                index++
                val res = if (wideCells) R.layout.widget_item_cell_wide else R.layout.widget_item_cell
                val cell = RemoteViews(pkg, res)
                if (item != null) bindCell(context, cell, item, configPi) else cell.setViewVisibility(R.id.widget_item, View.INVISIBLE)
                holder.addView(R.id.widget_row, cell)
            }
            root.addView(container, holder)
        }
        root.addView(container, RemoteViews(pkg, R.layout.widget_space_5))
    }

    // ---------- 各模板绑定 ----------

    private fun solo(context: Context, item: WidgetItem, wide: Boolean, configPi: PendingIntent): RemoteViews {
        val v = RemoteViews(
            context.packageName,
            if (wide) R.layout.widget_item_solo_wide else R.layout.widget_item_solo,
        )
        v.setTextViewText(R.id.widget_label, item.primaryLabel.ifBlank { "可用余额" })
        bindMetric(context, v, item)
        bindBars(v, item)
        bindSoloFootInfo(context, v, item)
        if (wide) {
            v.setTextViewText(R.id.widget_mid_secondary, secondaryOrFallback(item))
        }
        v.setOnClickPendingIntent(R.id.widget_item, configPi)
        return v
    }

    private fun col(context: Context, item: WidgetItem, n3: Boolean, showDivider: Boolean, configPi: PendingIntent): RemoteViews {
        val v = RemoteViews(context.packageName, if (n3) R.layout.widget_item_col3 else R.layout.widget_item_col)
        v.setViewVisibility(R.id.widget_col_divider, if (showDivider) View.VISIBLE else View.GONE)
        bindBadge(v, item)
        v.setTextViewText(R.id.widget_name, item.label)
        v.setImageViewResource(R.id.widget_dot, dotRes(item.state))
        v.setTextViewText(R.id.widget_label, item.primaryLabel.ifBlank { "可用余额" })
        bindMetric(context, v, item)
        bindBars(v, item)
        bindFootInfo(context, v, item)
        v.setOnClickPendingIntent(R.id.widget_item, configPi)
        return v
    }

    private fun row(context: Context, item: WidgetItem, configPi: PendingIntent): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_item_row)
        bindItemBackground(v, item.state)
        bindBadge(v, item)
        v.setTextViewText(R.id.widget_name, item.label)
        bindMetric(context, v, item)
        bindBars(v, item)
        v.setOnClickPendingIntent(R.id.widget_item, configPi)
        return v
    }

    private fun bindCell(context: Context, v: RemoteViews, item: WidgetItem, configPi: PendingIntent) {
        bindItemBackground(v, item.state)
        bindBadge(v, item)
        v.setTextViewText(R.id.widget_name, item.label)
        bindMetric(context, v, item)
        bindBars(v, item)
        v.setOnClickPendingIntent(R.id.widget_item, configPi)
    }

    private fun tallItem(context: Context, item: WidgetItem, configPi: PendingIntent): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget_item_tall)
        bindItemBackground(v, item.state)
        bindBadge(v, item)
        v.setTextViewText(R.id.widget_name, item.label)
        if (item.state == WidgetItemState.AUTH_EXPIRED) {
            v.setViewVisibility(R.id.widget_pill, View.VISIBLE)
            v.setTextViewText(R.id.widget_pill, "需重登")
            v.setViewVisibility(R.id.widget_unit, View.GONE)
            v.setViewVisibility(R.id.widget_value, View.GONE)
        } else {
            v.setViewVisibility(R.id.widget_pill, View.GONE)
            bindMetric(context, v, item)
        }
        bindBars(v, item)
        v.setOnClickPendingIntent(R.id.widget_item, configPi)
        return v
    }

    // ---------- 通用小组件 ----------

    private fun providerBadgeRes(kind: ProviderKind?): Int = when (kind) {
        ProviderKind.DEEPSEEK -> R.drawable.widget_badge_star
        ProviderKind.MIMO -> R.drawable.widget_badge_mimo
        ProviderKind.WORKBUDDY -> R.drawable.widget_badge_wb
        ProviderKind.TRAE -> R.drawable.widget_badge_trae
        ProviderKind.QODER -> R.drawable.widget_badge_qoder
        ProviderKind.KIMI -> R.drawable.widget_badge_wb
        else -> R.drawable.widget_badge_relay
    }

    private fun letterOf(kind: ProviderKind?, label: String): String = when (kind) {
        ProviderKind.MIMO -> "M"
        ProviderKind.WORKBUDDY -> "W"
        ProviderKind.TRAE -> "T"
        ProviderKind.QODER -> "Q"
        ProviderKind.KIMI -> "K"
        ProviderKind.RELAY_NEWAPI -> firstAsciiLetter(label) ?: "N"
        ProviderKind.RELAY_SUB2API -> firstAsciiLetter(label) ?: "S"
        else -> firstAsciiLetter(label) ?: "R"
    }

    /** 顶栏左侧徽标：item 为 null 时显示星标（多账号汇总态），否则显示该平台徽标。 */
    private fun bindBarBadge(v: RemoteViews, item: WidgetItem?) {
        val kind = item?.let { runCatching { ProviderKind.valueOf(it.providerKind) }.getOrNull() }
        v.setInt(R.id.widget_bar_badge_bg, "setBackgroundResource", if (item == null) R.drawable.widget_badge_star else providerBadgeRes(kind))
        if (item == null || kind == ProviderKind.DEEPSEEK) {
            v.setViewVisibility(R.id.widget_bar_badge, View.GONE)
            v.setViewVisibility(R.id.widget_bar_badge_icon, View.VISIBLE)
        } else {
            v.setViewVisibility(R.id.widget_bar_badge, View.VISIBLE)
            v.setViewVisibility(R.id.widget_bar_badge_icon, View.GONE)
            v.setTextViewText(R.id.widget_bar_badge, letterOf(kind, item.label))
        }
    }

    private fun bindBadge(v: RemoteViews, item: WidgetItem) {
        val kind = runCatching { ProviderKind.valueOf(item.providerKind) }.getOrNull()
        v.setInt(R.id.widget_badge_bg, "setBackgroundResource", providerBadgeRes(kind))
        if (kind == ProviderKind.DEEPSEEK) {
            v.setViewVisibility(R.id.widget_badge, View.GONE)
            v.setViewVisibility(R.id.widget_badge_icon, View.VISIBLE)
        } else {
            v.setViewVisibility(R.id.widget_badge, View.VISIBLE)
            v.setViewVisibility(R.id.widget_badge_icon, View.GONE)
            v.setTextViewText(R.id.widget_badge, letterOf(kind, item.label))
        }
    }

    private fun firstAsciiLetter(s: String): String? =
        s.firstOrNull { (it in 'A'..'Z') || (it in 'a'..'z') }?.uppercaseChar()?.toString()

    private fun bindMetric(context: Context, v: RemoteViews, item: WidgetItem) {
        val expired = item.state == WidgetItemState.AUTH_EXPIRED
        val unit = item.unitText.takeIf { !expired && it.isNotEmpty() && it.length <= 2 } ?: ""
        v.setTextViewText(R.id.widget_unit, unit)
        v.setViewVisibility(R.id.widget_unit, if (unit.isEmpty()) View.GONE else View.VISIBLE)
        v.setTextViewText(R.id.widget_value, if (expired) "需重登" else item.primaryText.ifBlank { "--" })
        v.setTextColor(R.id.widget_value, valueColor(context, item.state))
    }

    private fun valueColor(context: Context, state: WidgetItemState): Int = when (state) {
        WidgetItemState.WARNING -> context.getColor(R.color.widget_warn_value)
        WidgetItemState.AUTH_EXPIRED -> context.getColor(R.color.widget_danger_value)
        WidgetItemState.STALE -> context.getColor(R.color.widget_text_sub)
        else -> context.getColor(R.color.widget_text)
    }

    private fun bindTopPill(context: Context, v: RemoteViews, item: WidgetItem) {
        when (item.state) {
            WidgetItemState.WARNING -> {
                v.setViewVisibility(R.id.widget_pill, View.VISIBLE)
                v.setTextViewText(R.id.widget_pill, "低于阈值")
                v.setInt(R.id.widget_pill, "setBackgroundResource", R.drawable.widget_pill_warn)
                v.setTextColor(R.id.widget_pill, context.getColor(R.color.widget_warn_text))
            }
            WidgetItemState.AUTH_EXPIRED -> {
                v.setViewVisibility(R.id.widget_pill, View.VISIBLE)
                v.setTextViewText(R.id.widget_pill, "需重登")
                v.setInt(R.id.widget_pill, "setBackgroundResource", R.drawable.widget_pill_danger)
                v.setTextColor(R.id.widget_pill, context.getColor(R.color.widget_danger_text))
            }
            WidgetItemState.STALE -> {
                v.setViewVisibility(R.id.widget_pill, View.VISIBLE)
                v.setTextViewText(R.id.widget_pill, "离线缓存")
                v.setInt(R.id.widget_pill, "setBackgroundResource", R.drawable.widget_pill_stale)
                v.setTextColor(R.id.widget_pill, context.getColor(R.color.widget_text_sub))
            }
            else -> v.setViewVisibility(R.id.widget_pill, View.GONE)
        }
    }

    private fun bindSoloFootInfo(context: Context, v: RemoteViews, item: WidgetItem) {
        if (item.state != WidgetItemState.NORMAL) {
            v.setViewVisibility(R.id.widget_foot_pill, View.VISIBLE)
            when (item.state) {
                WidgetItemState.WARNING -> {
                    v.setTextViewText(R.id.widget_foot_pill, "低于阈值")
                    v.setInt(R.id.widget_foot_pill, "setBackgroundResource", R.drawable.widget_pill_warn)
                    v.setTextColor(R.id.widget_foot_pill, context.getColor(R.color.widget_warn_text))
                }
                WidgetItemState.AUTH_EXPIRED -> {
                    v.setTextViewText(R.id.widget_foot_pill, "需重登")
                    v.setInt(R.id.widget_foot_pill, "setBackgroundResource", R.drawable.widget_pill_danger)
                    v.setTextColor(R.id.widget_foot_pill, context.getColor(R.color.widget_danger_text))
                }
                else -> {
                    v.setTextViewText(R.id.widget_foot_pill, "离线缓存")
                    v.setInt(R.id.widget_foot_pill, "setBackgroundResource", R.drawable.widget_pill_stale)
                    v.setTextColor(R.id.widget_foot_pill, context.getColor(R.color.widget_text_sub))
                }
            }
            v.setViewVisibility(R.id.widget_secondary, View.GONE)
        } else {
            v.setViewVisibility(R.id.widget_foot_pill, View.GONE)
            v.setViewVisibility(R.id.widget_secondary, View.VISIBLE)
            v.setTextViewText(R.id.widget_secondary, secondaryOrFallback(item))
        }
    }

    private fun bindFootInfo(context: Context, v: RemoteViews, item: WidgetItem) {
        if (item.state != WidgetItemState.NORMAL) {
            bindTopPill(context, v, item)
            v.setViewVisibility(R.id.widget_secondary, View.GONE)
        } else {
            v.setViewVisibility(R.id.widget_pill, View.GONE)
            v.setViewVisibility(R.id.widget_secondary, View.VISIBLE)
            v.setTextViewText(R.id.widget_secondary, secondaryOrFallback(item))
        }
    }

    private fun secondaryOrFallback(item: WidgetItem): String {
        val sec = item.secondaryText?.trim()
        if (!sec.isNullOrBlank()) return sec
        item.expiryDaysLeft?.let { if (it >= 0) return "$it 天后到期" }
        if (item.state == WidgetItemState.AUTH_EXPIRED) return "点击重新授权"
        return item.unitText.ifBlank { "" }
    }

    private fun bindItemBackground(v: RemoteViews, state: WidgetItemState) {
        val res = when (state) {
            WidgetItemState.WARNING -> R.drawable.widget_item_bg_warn
            WidgetItemState.AUTH_EXPIRED -> R.drawable.widget_item_bg_danger
            else -> R.drawable.widget_item_bg_normal
        }
        v.setInt(R.id.widget_item, "setBackgroundResource", res)
    }

    private fun bindBars(v: RemoteViews, item: WidgetItem) {
        val progress = ((item.progressFraction ?: 0f).coerceIn(0f, 1f) * 100f).roundToInt()
        val activeId = when (item.state) {
            WidgetItemState.WARNING -> R.id.widget_bar_w
            WidgetItemState.AUTH_EXPIRED -> R.id.widget_bar_d
            else -> R.id.widget_bar_n
        }
        v.setViewVisibility(R.id.widget_bar_n, if (activeId == R.id.widget_bar_n) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.widget_bar_w, if (activeId == R.id.widget_bar_w) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.widget_bar_d, if (activeId == R.id.widget_bar_d) View.VISIBLE else View.GONE)
        v.setProgressBar(activeId, 100, progress, false)
    }

    private fun dotRes(state: WidgetItemState): Int = when (state) {
        WidgetItemState.WARNING -> R.drawable.widget_dot_warn
        WidgetItemState.AUTH_EXPIRED -> R.drawable.widget_dot_danger
        WidgetItemState.STALE -> R.drawable.widget_dot_stale
        else -> R.drawable.widget_dot_ok
    }

    private fun sumByCurrency(items: List<WidgetItem>): String {
        val totals = linkedMapOf<String, BigDecimal>()
        for (it in items) {
            if (it.state == WidgetItemState.AUTH_EXPIRED) continue
            if (it.unitText != "¥" && it.unitText != "$") continue
            val amount = it.primaryText.replace(",", "").toBigDecimalOrNull() ?: continue
            totals[it.unitText] = (totals[it.unitText] ?: BigDecimal.ZERO) + amount
        }
        if (totals.isEmpty()) return ""
        return totals.entries.joinToString(" ") {
            "${it.key} ${it.value.setScale(2, RoundingMode.HALF_UP).toPlainString()}"
        }
    }
}
