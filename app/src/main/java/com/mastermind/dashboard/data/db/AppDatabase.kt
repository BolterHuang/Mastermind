package com.mastermind.dashboard.data.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.Region
import com.mastermind.dashboard.data.model.AccountConfig
import com.mastermind.dashboard.data.remote.AppJson

/**
 * 纯 Android SQLite 持久化（不依赖注解处理器）。
 * accounts 表只存非敏感配置；snapshots 表只存业务数值快照，凭据一律存 Keystore 加密存储。
 */
class AppDatabase(context: Context) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE accounts (
                id TEXT PRIMARY KEY NOT NULL,
                kind TEXT NOT NULL,
                label TEXT NOT NULL,
                region TEXT NOT NULL,
                enabled INTEGER NOT NULL,
                sort_order INTEGER NOT NULL,
                warn_threshold TEXT,
                config_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE snapshots (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_id TEXT NOT NULL,
                fetched_at INTEGER NOT NULL,
                status TEXT NOT NULL,
                snapshot_json TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_snapshots_account ON snapshots(account_id, fetched_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching { db.execSQL("ALTER TABLE accounts ADD COLUMN sort_order INTEGER NOT NULL DEFAULT 0") }
        }
    }

    fun getAccounts(): List<QuotaAccount> {
        val out = mutableListOf<QuotaAccount>()
        readableDatabase.rawQuery("SELECT id, kind, label, region, enabled, sort_order, warn_threshold, config_json FROM accounts ORDER BY sort_order ASC, label ASC", null).use { c ->
            while (c.moveToNext()) {
                out += runCatching {
                    val cfg = AppJson.decodeFromString(AccountConfig.serializer(), c.getString(7))
                    QuotaAccount(
                        id = c.getString(0),
                        kind = ProviderKind.valueOf(c.getString(1)),
                        label = c.getString(2),
                        region = runCatching { Region.valueOf(c.getString(3)) }.getOrDefault(Region.CN),
                        enabled = c.getInt(4) != 0,
                        sortOrder = c.getInt(5),
                        warnThreshold = if (c.isNull(6)) null else c.getString(6),
                        autoCheckin = cfg.autoCheckin,
                        config = cfg,
                    )
                }.getOrNull() ?: continue
            }
        }
        return out
    }

    fun upsertAccount(account: QuotaAccount) {
        val values = ContentValues().apply {
            put("id", account.id)
            put("kind", account.kind.name)
            put("label", account.label)
            put("region", account.region.name)
            put("enabled", if (account.enabled) 1 else 0)
            put("sort_order", account.sortOrder)
            put("warn_threshold", account.warnThreshold)
            put("config_json", AppJson.encodeToString(AccountConfig.serializer(), account.config.copy(autoCheckin = account.autoCheckin)))
        }
        writableDatabase.insertWithOnConflict("accounts", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteAccount(id: String) {
        writableDatabase.delete("accounts", "id = ?", arrayOf(id))
        writableDatabase.delete("snapshots", "account_id = ?", arrayOf(id))
    }

    fun updateSortOrders(orderedIds: List<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            orderedIds.forEachIndexed { index, id ->
                val values = ContentValues().apply { put("sort_order", index) }
                db.update("accounts", values, "id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun saveSnapshot(snapshot: QuotaSnapshot) {
        val values = ContentValues().apply {
            put("account_id", snapshot.accountId)
            put("fetched_at", snapshot.fetchedAt)
            put("status", snapshot.status.name)
            put("snapshot_json", AppJson.encodeToString(QuotaSnapshot.serializer(), snapshot))
        }
        writableDatabase.insert("snapshots", null, values)
        // 1 分钟高频刷新时不必每次 INSERT 都跑一次 DELETE 裁剪子查询，每账号约每 20 次批量裁剪一次即可
        val count = saveCounter.getOrPut(snapshot.accountId) { java.util.concurrent.atomic.AtomicInteger(0) }
        if (count.incrementAndGet() % PRUNE_EVERY_N_SAVES == 1 || count.get() == 1) {
            pruneSnapshots(snapshot.accountId, KEEP_HISTORY_PER_ACCOUNT)
        }
    }

    fun latestSnapshot(accountId: String): QuotaSnapshot? {
        readableDatabase.rawQuery(
            "SELECT snapshot_json FROM snapshots WHERE account_id = ? ORDER BY fetched_at DESC, id DESC LIMIT 1",
            arrayOf(accountId),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return runCatching { AppJson.decodeFromString(QuotaSnapshot.serializer(), c.getString(0)) }.getOrNull()
        }
    }

    fun snapshotHistory(accountId: String, limit: Int = 300): List<QuotaSnapshot> {
        val out = mutableListOf<QuotaSnapshot>()
        readableDatabase.rawQuery(
            "SELECT snapshot_json FROM snapshots WHERE account_id = ? ORDER BY fetched_at DESC, id DESC LIMIT ?",
            arrayOf(accountId, limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                runCatching { AppJson.decodeFromString(QuotaSnapshot.serializer(), c.getString(0)) }.getOrNull()?.let { out += it }
            }
        }
        return out
    }

    fun clearSnapshots() {
        writableDatabase.delete("snapshots", null, null)
    }

    private fun pruneSnapshots(accountId: String, keep: Int) {
        val db = writableDatabase
        runCatching {
            db.execSQL(
                "DELETE FROM snapshots WHERE account_id = ? AND id NOT IN (SELECT id FROM snapshots WHERE account_id = ? ORDER BY fetched_at DESC, id DESC LIMIT ?)",
                arrayOf<Any>(accountId, accountId, keep),
            )
        }
    }

    companion object {
        private const val DB_NAME = "mastermind.db"
        private const val DB_VERSION = 1
        private const val KEEP_HISTORY_PER_ACCOUNT = 300
        private const val PRUNE_EVERY_N_SAVES = 20
        private val saveCounter = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
    }
}
