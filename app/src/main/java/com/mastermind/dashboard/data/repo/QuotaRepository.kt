package com.mastermind.dashboard.data.repo

import android.content.Context
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.db.AppDatabase
import com.mastermind.dashboard.data.model.AccountConfig
import com.mastermind.dashboard.data.model.ActionResult
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuickActionId
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.RefreshOutcome
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.provider.ProviderRegistry
import com.mastermind.dashboard.data.remote.provider.SnapshotSupport
import com.mastermind.dashboard.data.remote.provider.TraeAdapter
import com.mastermind.dashboard.data.remote.provider.friendlyMessage
import com.mastermind.dashboard.data.settings.AppSettings
import com.mastermind.dashboard.data.secure.CredentialStore
import com.mastermind.dashboard.widget.MastermindWidgetProvider
import com.mastermind.dashboard.widget.WidgetDataStore
import com.mastermind.dashboard.widget.WidgetItem
import com.mastermind.dashboard.widget.WidgetItemState
import com.mastermind.dashboard.widget.WidgetSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class QuotaRepository(
    context: Context,
    val db: AppDatabase = AppDatabase(context),
    val credStore: CredentialStore = CredentialStore(context),
    val settings: AppSettings = AppSettings(context),
) {
    private val appContext = context.applicationContext
    private val mutexes = ConcurrentHashMap<String, Mutex>()
    private val loaded = AtomicBoolean(false)

    val accounts = MutableStateFlow<List<QuotaAccount>>(emptyList())
    val snapshots = MutableStateFlow<Map<String, QuotaSnapshot>>(emptyMap())
    val refreshingIds = MutableStateFlow<Set<String>>(emptySet())

    fun ensureLoaded() {
        if (loaded.compareAndSet(false, true)) {
            // 同步完成首次本地读取，避免冷启动直达编辑页时拿到空列表并缓存错误初始状态
            kotlinx.coroutines.runBlocking {
                reloadFromDb()
                migrateLegacyAutoCheckin()
            }
        }
    }

    suspend fun reloadFromDb() = withContext(Dispatchers.IO) {
        val list = db.getAccounts()
        val map = list.mapNotNull { a -> db.latestSnapshot(a.id)?.let { a.id to it } }.toMap()
        accounts.value = list
        snapshots.value = map
    }

    private suspend fun migrateLegacyAutoCheckin() {
        if (settings.autoCheckinMigratedPerAccount) return
        val wb = settings.autoCheckinWorkBuddy
        val trae = settings.autoCheckinTrae
        val sub2 = settings.autoCheckinSub2
        if (wb || trae || sub2) {
            withContext(Dispatchers.IO) {
                for (a in accounts.value) {
                    val hit = when (a.kind) {
                        ProviderKind.WORKBUDDY -> wb
                        ProviderKind.TRAE -> trae
                        ProviderKind.RELAY_SUB2API -> sub2
                        else -> false
                    }
                    if (hit && !a.autoCheckin) db.upsertAccount(a.copy(autoCheckin = true))
                }
            }
            settings.autoCheckinWorkBuddy = false
            settings.autoCheckinTrae = false
            settings.autoCheckinSub2 = false
            reloadFromDb()
        }
        settings.autoCheckinMigratedPerAccount = true
    }

    suspend fun saveAccount(account: QuotaAccount, credentials: StoredCredentials): QuotaAccount {
        val existing = accounts.value.firstOrNull { it.id == account.id }
        val order = existing?.sortOrder ?: ((accounts.value.maxOfOrNull { it.sortOrder } ?: -1) + 1)
        val toSave = account.copy(sortOrder = order)
        withContext(Dispatchers.IO) {
            db.upsertAccount(toSave)
            credStore.put(toSave.id, credentials)
        }
        reloadFromDb()
        updateWidgets()
        com.mastermind.dashboard.work.WorkScheduler.reschedule(appContext)
        // 保存账号（含修改阈值）时立即按最新快照检查一次，确保调大阈值后马上能看到预警
        withContext(Dispatchers.IO) { db.latestSnapshot(toSave.id) }?.let { latest ->
            evaluateAlerts(toSave, latest, forceNotify = true)
        }
        return toSave
    }

    /** 保存账号并把测试连接得到的快照一并落库（用于「测试连接并保存」）。 */
    suspend fun saveAccountWithSnapshot(account: QuotaAccount, credentials: StoredCredentials, snapshot: QuotaSnapshot): QuotaAccount {
        val saved = saveAccount(account, credentials)
        val normalized = snapshot.copy(accountId = saved.id, fetchedAt = snapshot.fetchedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
        withContext(Dispatchers.IO) { db.saveSnapshot(normalized) }
        snapshots.value = snapshots.value + (saved.id to normalized)
        updateWidgets()
        evaluateAlerts(saved, normalized, forceNotify = true)
        return saved
    }

    suspend fun deleteAccount(accountId: String) {
        withContext(Dispatchers.IO) {
            db.deleteAccount(accountId)
            credStore.remove(accountId)
        }
        snapshots.value = snapshots.value - accountId
        reloadFromDb()
        updateWidgets()
        com.mastermind.dashboard.work.WorkScheduler.reschedule(appContext)
    }

    suspend fun reorderAccounts(orderedIds: List<String>) {
        withContext(Dispatchers.IO) { db.updateSortOrders(orderedIds) }
        reloadFromDb()
        // 2×4 小组件按首页顺序取前 6 个，排序变化后同步刷新桌面卡片
        updateWidgets()
    }

    fun loadCredentials(accountId: String): StoredCredentials = credStore.get(accountId)

    /** 测试连接（不落库）；返回快照及可能刷新过的凭据。 */
    suspend fun testAccount(account: QuotaAccount, credentials: StoredCredentials): RefreshOutcome {
        val adapter = ProviderRegistry.adapter(account.kind)
        val validation = adapter.validate(account, credentials)
        if (validation != null) {
            return RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, validation))
        }
        return try {
            withContext(Dispatchers.IO) {
                withTimeoutOrNull(22_000) { adapter.refresh(account, credentials) }
                    ?: RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.NETWORK_ERROR, "连接超时（22 秒）"))
            }
        } catch (e: Exception) {
            RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.NETWORK_ERROR, e.friendlyMessage()))
        }
    }

    suspend fun refreshAccount(accountId: String, force: Boolean = false): QuotaSnapshot? =
        refreshAccountInternal(accountId, force, updateWidget = true)

    private suspend fun refreshAccountInternal(
        accountId: String,
        force: Boolean,
        updateWidget: Boolean,
    ): QuotaSnapshot? {
        val mutex = mutexes.getOrPut(accountId) { Mutex() }
        return mutex.withLock {
            var account = accounts.value.firstOrNull { it.id == accountId } ?: reloadFromDb().let {
                accounts.value.firstOrNull { it.id == accountId }
            } ?: return@withLock null
            val now = System.currentTimeMillis()
            val existing = snapshots.value[accountId] ?: withContext(Dispatchers.IO) { db.latestSnapshot(accountId) }
            if (!force && existing != null && now - existing.fetchedAt in 0..CACHE_TTL_MS &&
                (existing.status == SnapshotStatus.OK || existing.status == SnapshotStatus.PARTIAL)
            ) {
                evaluateAlerts(account, existing, forceNotify = false)
                return@withLock existing
            }
            refreshingIds.value = refreshingIds.value + accountId
            try {
                var creds = credStore.get(accountId)
                // Trae：确保设备号为 12~20 位纯数字并持久化
                if (account.kind == ProviderKind.TRAE) {
                    val deviceId = account.config.deviceId.ifBlank { creds.deviceId }
                    if (!TraeParserDevice.isValid(deviceId)) {
                        val generated = TraeAdapter.generateDeviceId()
                        account = account.copy(config = account.config.copy(deviceId = generated))
                        withContext(Dispatchers.IO) { db.upsertAccount(account) }
                        creds = creds.copy(deviceId = generated)
                        credStore.put(accountId, creds)
                        accounts.value = accounts.value.map { if (it.id == accountId) account else it }
                    }
                }
                val outcome = try {
                    withContext(Dispatchers.IO) {
                        withTimeoutOrNull(25_000) {
                            ProviderRegistry.adapter(account.kind).refresh(account, creds)
                        }
                    } ?: RefreshOutcome(
                        SnapshotSupport.error(account, SnapshotStatus.NETWORK_ERROR, "刷新超时（25 秒）"),
                    )
                } catch (e: Exception) {
                    RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.NETWORK_ERROR, e.friendlyMessage()))
                }

                if (outcome.updatedCredentials != null && outcome.updatedCredentials != creds) {
                    credStore.put(accountId, outcome.updatedCredentials)
                }

                val baseAt = maxOf(outcome.snapshot.lastSuccessAt, existing?.lastSuccessAt ?: 0L)
                var snap = outcome.snapshot.copy(lastSuccessAt = baseAt)
                if (snap.primary == null && existing?.primary != null && snap.status != SnapshotStatus.OK) {
                    snap = existing.copy(
                        status = snap.status,
                        staleNote = "显示上次缓存（${formatTime(existing.lastSuccessAt)}）" +
                            (snap.staleNote?.let { "；$it" } ?: ""),
                        fetchedAt = now,
                        lastSuccessAt = existing.lastSuccessAt,
                        availableActions = if (snap.status == SnapshotStatus.AUTH_EXPIRED) emptyList() else existing.availableActions,
                    )
                }
                // 省电关键：1 分钟高频刷新时若数值/状态/流水均未变化，不重复写 SQLite、不刷新小组件、不触发 UI 重排；
                // 未变化的数据最多每 15 分钟落一次库，保证历史趋势仍有时间锚点且 300 条快照能覆盖数天而非仅 5 小时。
                val unchanged = existing != null && snap.contentEquals(existing)
                val shouldPersist = existing == null || !unchanged ||
                    (now - existing.fetchedAt) >= UNCHANGED_PERSIST_INTERVAL_MS
                if (shouldPersist) {
                    withContext(Dispatchers.IO) { db.saveSnapshot(snap) }
                    snapshots.value = snapshots.value + (accountId to snap)
                    if (updateWidget) updateWidgets()
                }
                // 阈值判断不依赖是否落库：每次真实刷新后都检查，避免数值未变但阈值刚改时漏报
                evaluateAlerts(account, snap, forceNotify = false)
                if (!shouldPersist) existing else snap
            } finally {
                refreshingIds.value = refreshingIds.value - accountId
            }
        }
    }

    private fun QuotaSnapshot.contentEquals(other: QuotaSnapshot): Boolean =
        this.copy(fetchedAt = 0L, lastSuccessAt = 0L, staleNote = null) ==
            other.copy(fetchedAt = 0L, lastSuccessAt = 0L, staleNote = null)

    /** 并发刷新所有启用账号（最多 3 个并发限制瞬时射频峰值）；小组件统一在末尾批量更新一次。 */
    suspend fun refreshAll(
        force: Boolean = false,
        onlyIds: Set<String>? = null,
        forceWidgetUpdate: Boolean = false,
    ): List<QuotaSnapshot> = supervisorScope {
        ensureLoaded()
        if (accounts.value.isEmpty()) reloadFromDb()
        val targets = accounts.value.filter { it.enabled && (onlyIds == null || it.id in onlyIds) }
        val semaphore = kotlinx.coroutines.sync.Semaphore(MAX_CONCURRENT_REFRESH)
        val results = targets.map { account ->
            async(Dispatchers.IO) {
                runCatching {
                    semaphore.withPermit {
                        refreshAccountInternal(account.id, force, updateWidget = false)
                    }
                }.getOrNull()
            }
        }.awaitAll().filterNotNull()
        updateWidgets(forceRender = forceWidgetUpdate)
        results
    }

    suspend fun runAction(accountId: String, action: QuickActionId): ActionResult {
        val account = accounts.value.firstOrNull { it.id == accountId }
            ?: return ActionResult(false, "账号不存在")
        val creds = credStore.get(accountId)
        val result = try {
            withContext(Dispatchers.IO) {
                withTimeoutOrNull(20_000) {
                    ProviderRegistry.adapter(account.kind).runAction(account, creds, action)
                } ?: ActionResult(false, "操作超时")
            }
        } catch (e: Exception) {
            ActionResult(false, "操作失败：${e.friendlyMessage()}")
        }
        if (result.updatedCredentials != null && result.updatedCredentials != creds) {
            credStore.put(accountId, result.updatedCredentials)
        }
        if (result.success) {
            runCatching { refreshAccount(accountId, force = true) }
        }
        return result
    }

    suspend fun autoCheckin(
        onProgress: ((doneCount: Int, totalCount: Int, currentLabel: String?) -> Unit)? = null,
    ): List<Pair<String, ActionResult>> {
        val targets = accounts.value.filter { account ->
            account.enabled && account.autoCheckin && when (account.kind) {
                ProviderKind.WORKBUDDY, ProviderKind.TRAE, ProviderKind.RELAY_SUB2API -> true
                else -> false
            }
        }
        val results = mutableListOf<Pair<String, ActionResult>>()
        onProgress?.invoke(0, targets.size, null)
        targets.forEachIndexed { index, account ->
            onProgress?.invoke(index, targets.size, account.title())
            val r = runAction(account.id, QuickActionId.CHECKIN)
            results += account.title() to r
        }
        onProgress?.invoke(targets.size, targets.size, null)
        return results
    }

    /** 一键开启/关闭所有账号的自动签到（供通知「暂停自动签到」操作使用）。 */
    suspend fun setAllAutoCheckin(enabled: Boolean) {
        val targets = accounts.value.filter { it.autoCheckin != enabled }
        if (targets.isEmpty()) return
        withContext(Dispatchers.IO) {
            targets.forEach { db.upsertAccount(it.copy(autoCheckin = enabled)) }
        }
        reloadFromDb()
        com.mastermind.dashboard.work.WorkScheduler.reschedule(appContext)
    }

    suspend fun clearAllCredentials() {
        withContext(Dispatchers.IO) { credStore.clearAll() }
        // 清空凭据后把各账号快照标为需重新授权
        for (a in accounts.value) {
            val snap = snapshots.value[a.id] ?: continue
            val updated = snap.copy(status = SnapshotStatus.AUTH_EXPIRED, primary = null, staleNote = "凭据已清除，请重新填写或授权")
            withContext(Dispatchers.IO) { db.saveSnapshot(updated) }
            snapshots.value = snapshots.value + (a.id to updated)
        }
        updateWidgets()
    }

    suspend fun history(accountId: String, limit: Int = 300): List<QuotaSnapshot> =
        withContext(Dispatchers.IO) { db.snapshotHistory(accountId, limit) }

    /** 导出不含凭据的非敏感配置备份 JSON。 */
    fun exportConfigJson(): String {
        val arr = kotlinx.serialization.json.buildJsonArray {
            for (a in accounts.value) {
                add(
                    kotlinx.serialization.json.buildJsonObject {
                        put("id", kotlinx.serialization.json.JsonPrimitive(a.id))
                        put("kind", kotlinx.serialization.json.JsonPrimitive(a.kind.name))
                        put("label", kotlinx.serialization.json.JsonPrimitive(a.label))
                        put("region", kotlinx.serialization.json.JsonPrimitive(a.region.name))
                        put("enabled", kotlinx.serialization.json.JsonPrimitive(a.enabled))
                        a.warnThreshold?.let { put("warnThreshold", kotlinx.serialization.json.JsonPrimitive(it)) }
                        put("baseUrl", kotlinx.serialization.json.JsonPrimitive(a.config.baseUrl))
                        put("quotaDivisor", kotlinx.serialization.json.JsonPrimitive(a.config.quotaDivisor))
                        put("webUrl", kotlinx.serialization.json.JsonPrimitive(a.config.webUrl))
                    },
                )
            }
        }
        return arr.toString()
    }

    private val widgetLock = Any()

    fun updateWidgets(forceRender: Boolean = false) {
        synchronized(widgetLock) {
            runCatching {
                val widgetItems = accounts.value.filter { it.enabled }.map { account ->
                    val snap = snapshots.value[account.id]
                    if (snap != null) WidgetBuilder.item(account, snap)
                    else WidgetItem(
                        accountId = account.id,
                        providerKind = account.kind.name,
                        label = account.label.ifBlank { account.kind.displayName },
                        shortLabel = account.kind.shortLabel,
                        primaryText = "--",
                        unitText = "",
                        primaryLabel = "等待刷新",
                        progressFraction = 0f,
                        state = WidgetItemState.STALE,
                    )
                }
                // 后台自动刷新内容没变就不重写 SharedPreferences/广播 RemoteViews（省电）；
                // 用户手动/小组件刷新（forceRender=true）必须更新时间戳与卡片，让用户明确看到已刷新。
                val stored = WidgetDataStore.read(appContext)
                if (!forceRender && stored != null && stored.items == widgetItems) return
                WidgetDataStore.write(
                    appContext,
                    WidgetSnapshot(updatedAt = System.currentTimeMillis(), items = widgetItems),
                )
                MastermindWidgetProvider.refreshAll(appContext)
            }
        }
    }

    private val lowAlertLock = Any()

    private fun evaluateAlerts(account: QuotaAccount, snap: QuotaSnapshot, forceNotify: Boolean = false) {
        val prefs = appContext.getSharedPreferences("mastermind_alerts", Context.MODE_PRIVATE)
        val lowKey = "low_v2_${account.id}"
        val descKey = "low_desc_v2_${account.id}"
        val alertAtKey = "low_alert_at_v2_${account.id}"
        val threshold = account.warnThreshold?.trim()?.replace(",", "")?.toBigDecimalOrNull()
            ?.takeIf { it > java.math.BigDecimal.ZERO }
        val amountStr = snap.primary?.amount?.replace(",", "")?.trim()
        val amount = amountStr?.toBigDecimalOrNull()
        val validReading = threshold != null && amount != null && snap.status != SnapshotStatus.AUTH_EXPIRED
        val isLow = settings.notificationsEnabled && validReading && amount!! < threshold!!
        val now = System.currentTimeMillis()

        synchronized(lowAlertLock) {
            val editor = prefs.edit()
            var changed = false
            var playSound = false
            val wasLow = prefs.getBoolean(lowKey, false)
            val oldDesc = prefs.getString(descKey, null)
            if (isLow) {
                val cleanAmount = amount!!.stripTrailingZeros().toPlainString()
                val cleanThreshold = threshold!!.stripTrailingZeros().toPlainString()
                val sep = "\u0001"
                val newDesc = listOf(account.title(), cleanAmount, cleanThreshold, snap.primary?.unit.orEmpty(), snap.primary?.label.orEmpty()).joinToString(sep)
                val lastAlertAt = prefs.getLong(alertAtKey, 0L)
                val cardStillActive = com.mastermind.dashboard.work.Notifications.isLowBalanceCardActive(appContext)
                when {
                    !wasLow || oldDesc != newDesc || forceNotify -> {
                        changed = true
                        playSound = true
                        editor.putLong(alertAtKey, now)
                    }
                    // 用户把预警通知划掉但数值仍低于阈值：冷却 10 分钟后再次提醒，不再永久静默
                    !cardStillActive && now - lastAlertAt >= LOW_RENOTIFY_COOLDOWN_MS -> {
                        changed = true
                        playSound = true
                        editor.putLong(alertAtKey, now)
                    }
                }
                editor.putBoolean(lowKey, true).putString(descKey, newDesc)
            } else if (wasLow || oldDesc != null) {
                if (validReading || threshold == null || !settings.notificationsEnabled) {
                    editor.remove(lowKey).remove(descKey).remove(alertAtKey)
                    changed = true
                }
            }
            editor.apply()

            // 汇总当前仍处于低阈值状态的全部账号，合并成一张预警卡片，避免多账号互刷
            val sep = "\u0001"
            val items = prefs.all.keys.asSequence()
                .filter { it.startsWith("low_desc_v2_") }
                .mapNotNull { key ->
                    val raw = prefs.getString(key, null) ?: return@mapNotNull null
                    val parts = raw.split(sep)
                    if (parts.size < 5) return@mapNotNull null
                    com.mastermind.dashboard.work.Notifications.LowBalanceItem(
                        accountId = key.removePrefix("low_desc_v2_"),
                        label = parts[0],
                        amount = parts[1],
                        threshold = parts[2],
                        unit = parts[3],
                        metricLabel = parts[4],
                    )
                }
                .toList()

            if (items.isEmpty()) {
                com.mastermind.dashboard.work.Notifications.postLowBalanceAlerts(appContext, emptyList())
            } else if (changed) {
                com.mastermind.dashboard.work.Notifications.postLowBalanceAlerts(appContext, items, playSound = playSound)
            }
        }

        if (!settings.notificationsEnabled) return
        if (snap.status == SnapshotStatus.AUTH_EXPIRED) {
            val today = java.time.LocalDate.now().toString()
            val key = "auth_${account.id}"
            if (prefs.getString(key, null) != today) {
                prefs.edit().putString(key, today).apply()
                com.mastermind.dashboard.work.Notifications.notify(
                    appContext,
                    ("auth_" + account.id).hashCode(),
                    "${account.label.ifBlank { account.kind.displayName }} 授权已过期",
                    "请打开 Mastermind 重新登录或更新凭据",
                )
            }
        }
    }

    private fun QuotaAccount.title(): String = label.ifBlank { kind.displayName }

    private fun formatTime(ts: Long): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))

    companion object {
        const val CACHE_TTL_MS = 60_000L
        const val UNCHANGED_PERSIST_INTERVAL_MS = 15 * 60_000L
        const val MAX_CONCURRENT_REFRESH = 3
        const val LOW_RENOTIFY_COOLDOWN_MS = 10 * 60_000L
        fun newAccountId(): String = UUID.randomUUID().toString()
    }
}

object TraeParserDevice {
    fun isValid(deviceId: String): Boolean = deviceId.matches(Regex("^\\d{12,20}$"))
}

/** 小组件数据构建辅助（与 WidgetDataStore 的 @Serializable 契约解耦，便于以后替换 UI）。 */
object WidgetBuilder {
    fun item(account: QuotaAccount, snap: QuotaSnapshot): WidgetItem {
        val primary = snap.primary
        val threshold = account.warnThreshold?.toBigDecimalOrNull()
        val amount = primary?.amount?.toBigDecimalOrNull()
        val low = threshold != null && threshold > java.math.BigDecimal.ZERO && amount != null && amount < threshold
        val state = when {
            snap.status == SnapshotStatus.AUTH_EXPIRED -> WidgetItemState.AUTH_EXPIRED
            snap.isError || snap.status == SnapshotStatus.PARTIAL -> WidgetItemState.STALE
            low -> WidgetItemState.WARNING
            else -> WidgetItemState.NORMAL
        }
        val secondary = snap.breakdown.take(2).joinToString(" · ") { "${it.label} ${it.value}" }.ifBlank { null }
        return WidgetItem(
            accountId = account.id,
            providerKind = account.kind.name,
            label = account.label.ifBlank { account.kind.displayName },
            shortLabel = account.kind.shortLabel,
            primaryText = primary?.amount?.let { formatAmount(it, primary.unit == "¥" || primary.unit == "$") } ?: "--",
            unitText = (primary?.unit ?: "").takeIf { it == "¥" || it == "$" } ?: "",
            primaryLabel = primary?.label ?: snap.subtitle ?: "",
            progressFraction = snap.bars.firstOrNull()?.progress,
            secondaryText = secondary,
            expiryDaysLeft = snap.nearestExpiry?.daysLeft,
            state = state,
        )
    }

    private fun formatAmount(raw: String, currency: Boolean): String {
        val d = raw.toBigDecimalOrNull() ?: return raw
        if (currency) return d.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
        val nf = java.text.NumberFormat.getInstance(java.util.Locale.US)
        nf.minimumFractionDigits = 0
        nf.maximumFractionDigits = 2
        nf.isGroupingUsed = true
        return nf.format(d)
    }
}

