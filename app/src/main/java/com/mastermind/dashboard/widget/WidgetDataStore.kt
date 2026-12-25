package com.mastermind.dashboard.widget

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class WidgetItemState { NORMAL, WARNING, AUTH_EXPIRED, STALE }

/**
 * 小组件稳定数据契约：与视觉布局解耦，App 每次刷新成功后写入，小组件只读这里。
 */
@Serializable
data class WidgetSnapshot(
    val updatedAt: Long,
    val items: List<WidgetItem>,
)

@Serializable
data class WidgetItem(
    val accountId: String,
    val providerKind: String,
    val label: String,
    val shortLabel: String,
    val primaryText: String,
    val unitText: String,
    val primaryLabel: String,
    val progressFraction: Float? = null,
    val secondaryText: String? = null,
    val expiryDaysLeft: Int? = null,
    @SerialName("state") val state: WidgetItemState,
)

object WidgetDataStore {
    private const val PREFS = "widget_store"
    private const val KEY = "widget_snapshot_json"
    private const val SEL_PREFIX = "sel_"
    private val json = Json { ignoreUnknownKeys = true }

    fun write(context: Context, snapshot: WidgetSnapshot) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, json.encodeToString(WidgetSnapshot.serializer(), snapshot))
            .apply()
    }

    fun read(context: Context): WidgetSnapshot? {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return null
        return runCatching { json.decodeFromString(WidgetSnapshot.serializer(), raw) }.getOrNull()
    }

    /** 每个小组件实例选中的账号（添加时通过 WidgetConfigActivity 配置，1~6 个）。 */
    fun writeSelection(context: Context, appWidgetId: Int, accountIds: List<String>) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(SEL_PREFIX + appWidgetId, json.encodeToString(ListSerializer(String.serializer()), accountIds))
            .apply()
    }

    fun readSelection(context: Context, appWidgetId: Int): List<String>? {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(SEL_PREFIX + appWidgetId, null) ?: return null
        return runCatching { json.decodeFromString(ListSerializer(String.serializer()), raw) }.getOrNull()
    }

    fun deleteSelection(context: Context, appWidgetId: Int) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(SEL_PREFIX + appWidgetId)
            .apply()
    }

    fun formatTime(ts: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
}
