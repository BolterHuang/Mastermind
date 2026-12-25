package com.mastermind.dashboard.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.work.BackgroundRefreshRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 按 `widget-design-preview.html` 实现的桌面小组件：
 * 2×2 / 4×2 / 2×4 三个规格（同 Provider 不同 receiver 注册），通过
 * [WidgetConfigActivity] 配置显示账号（2×2 最多 4 个，4×2 最多 6 个，2×4 固定前 6 个）；
 * 渲染逻辑见 [WidgetRenderer]。
 */
open class MastermindWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            renderWidget(context, appWidgetManager, appWidgetId, this.javaClass)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle?,
    ) {
        renderWidget(context, appWidgetManager, appWidgetId, this.javaClass)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val clickedId = intent.getIntExtra(
                AppWidgetManager.EXTRA_APPWIDGET_ID,
                AppWidgetManager.INVALID_APPWIDGET_ID,
            )
            val targetIds = if (clickedId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                intArrayOf(clickedId)
            } else {
                manager.getAppWidgetIds(ComponentName(appContext, this.javaClass))
            }

            // 1. 点击瞬间给出视觉反馈：时间栏立即变为「刷新中」，证明按钮已响应
            for (id in targetIds) {
                runCatching { renderWidget(appContext, manager, id, this.javaClass, statusOverride = "刷新中…") }
            }

            // 2. 在广播 goAsync 保护期内现场执行网络刷新（不走 WorkManager 排队/网络验证/KEEP 去重），
            //    完成后由 repository 统一重刷小组件数据与最新时间，并结束广播允许进程回收。
            val pending = goAsync()
            MastermindApp.appScope.launch(Dispatchers.IO) {
                try {
                    BackgroundRefreshRunner.runNow(
                        context = appContext,
                        forceWidgetUpdate = true,
                        ignoreWifiOnly = true,
                        overallTimeoutMs = 24_000L,
                    )
                } catch (_: Exception) {
                } finally {
                    runCatching { MastermindApp.repository.updateWidgets(forceRender = true) }
                    pending.finish()
                }
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            WidgetDataStore.deleteSelection(context, id)
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.mastermind.dashboard.widget.REFRESH"

        fun renderWidget(
            context: Context,
            manager: AppWidgetManager,
            appWidgetId: Int,
            providerClass: Class<*>,
            statusOverride: String? = null,
        ) {
            val options = manager.getAppWidgetOptions(appWidgetId)
            val minW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110)
            val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
            val shape = when (providerClass) {
                MastermindWidgetProviderWide::class.java -> WidgetRenderer.Shape.WIDE
                MastermindWidgetProviderTall::class.java -> WidgetRenderer.Shape.TALL
                MastermindWidgetProvider::class.java -> WidgetRenderer.Shape.SQUARE
                else -> WidgetRenderer.shapeFor(minW, minH)
            }
            val snapshot = WidgetDataStore.read(context)
            val selection = WidgetDataStore.readSelection(context, appWidgetId)
            val all = snapshot?.items.orEmpty()
            // 2×4 固定按 App 首页顺序取前 6 个；2×2 最多 4 个；4×2 最多 6 个
            val items = when (shape) {
                WidgetRenderer.Shape.TALL -> all.take(6)
                else -> {
                    val limit = WidgetRenderer.maxAccounts(shape)
                    (if (selection != null) {
                        selection.mapNotNull { sel -> all.firstOrNull { it.accountId == sel } }
                    } else {
                        all
                    }).take(limit)
                }
            }
            val views = WidgetRenderer.build(
                context = context,
                shape = shape,
                appWidgetId = appWidgetId,
                providerClass = providerClass,
                items = items,
                updatedAt = snapshot?.updatedAt ?: System.currentTimeMillis(),
            )
            if (!statusOverride.isNullOrBlank()) {
                views.setTextViewText(com.mastermind.dashboard.R.id.widget_updated, statusOverride)
            }
            manager.updateAppWidget(appWidgetId, views)
        }

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val classes = listOf(
                MastermindWidgetProvider::class.java,
                MastermindWidgetProviderWide::class.java,
                MastermindWidgetProviderTall::class.java,
            )
            // 先查一次桌面实际放置的小组件 ID，未添加小组件时直接返回，不生成 Bitmap / RemoteViews
            val idsByClass = classes.map { cls ->
                cls to manager.getAppWidgetIds(ComponentName(context, cls))
            }
            for ((cls, ids) in idsByClass) {
                for (id in ids) {
                    renderWidget(context, manager, id, cls)
                }
            }
        }
    }
}

class MastermindWidgetProviderWide : MastermindWidgetProvider()

class MastermindWidgetProviderTall : MastermindWidgetProvider()
