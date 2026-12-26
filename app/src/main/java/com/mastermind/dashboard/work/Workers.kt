package com.mastermind.dashboard.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.settings.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class RefreshWorker(private val context: Context, params: androidx.work.WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val isChainStep = inputData.getBoolean("chain_step", false)
        val chainSlot = inputData.getInt("chain_slot", 0)
        // 先把下一次链式任务排好再执行刷新：
        // 1) 即使本次刷新过程中进程被系统回收，刷新链也不会断掉；
        // 2) 下一次时间按"本次发起时刻对齐到固定间隔网格"计算，网络慢/超时不会把后续刷新越推越晚。
        if (isChainStep) {
            runCatching { WorkScheduler.scheduleNextChainLink(applicationContext, chainSlot) }
        }
        try {
            // 省电模式开启时后台自动刷新让路，等下次调度再试，不额外耗电
            if (!isPowerSaveActive(context)) {
                // 后台唤醒瞬间网络可能尚未就绪（刚退出 Doze / 切换网络）：
                // 先等系统网络可用；等不到就安静跳过本次，不把「还没联网」写成账号的网络错误。
                if (NetworkAvailability.awaitInternet(applicationContext, 12_000)) {
                    val repo = MastermindApp.repository
                    repo.ensureLoaded()
                    // 后台周期刷新 force=false：若刚手动刷新过（60 秒缓存内）直接复用，不重复发起网络请求
                    repo.refreshAll(force = false, background = true)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 失败不 retry，避免失败重试风暴耗电
        }
        return Result.success()
    }
}

class AutoCheckinWorker(private val context: Context, params: androidx.work.WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            val repo = MastermindApp.repository
            repo.ensureLoaded()
            NetworkAvailability.awaitInternet(applicationContext, 8_000)
            val results = repo.autoCheckin { done, total, label ->
                Notifications.postCheckinProgress(context, total, done, label)
            }
            repo.refreshAll(force = false, background = true)
            if (results.isNotEmpty()) {
                val ui = results.map { (name, r) ->
                    val account = repo.accounts.value.firstOrNull { it.label.ifBlank { it.kind.displayName } == name }
                    val primary = account?.let { repo.snapshots.value[it.id]?.primary }
                    CheckinResultUi(
                        accountName = name,
                        success = r.success,
                        message = r.message,
                        balanceText = primary?.let { p ->
                            "${p.label} ${p.amount.orEmpty()} ${p.unit}".replace(Regex("\\s+"), " ").trim()
                        },
                    )
                }
                Notifications.postCheckinNotifications(context, ui, AppSettings(context).autoCheckinTimeText())
            } else {
                Notifications.cancelCheckinLive(context)
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.success()
        }
    }
}

object WorkScheduler {
    const val PERIODIC_REFRESH_WORK = "mastermind_periodic_refresh"
    const val DAILY_CHECKIN_WORK = "mastermind_daily_checkin"

    // <15 分钟的自定义间隔使用交替双链一次性任务，由 JobScheduler 统一批量调度并遵守 Doze 休眠
    private const val CHAIN_WORK_0 = "mastermind_lowpower_chain_0"
    private const val CHAIN_WORK_1 = "mastermind_lowpower_chain_1"

    // 历史版本残留任务名（旧链、旧闹钟标记的手动任务），升级时清理一次
    private val LEGACY_WORK_NAMES = listOf(
        "mastermind_fast_refresh_chain_0",
        "mastermind_fast_refresh_chain_1",
        "mastermind_manual_refresh",
    )

    private const val PREFS_NAME = "mastermind_work_scheduler"
    // v4：链式任务改为"执行前先排下一次 + 固定网格对齐"，并修复周期/签到任务变更后沿用旧配置的问题
    private const val KEY_SIGNATURE = "work_schedule_signature_v4"

    private val rescheduleMutex = Mutex()

    @Volatile
    private var checkedInThisProcess = false

    /**
     * 注意：不要给非 wifiOnly 任务加 NetworkType.CONNECTED 约束！
     * CONNECTED 在 WorkManager 中等同于要求系统网络 VALIDATED，热点/VPN/未验证网络下会让任务永久卡在 ENQUEUED。
     * 直接不约束网络类型，Worker 内部用 NetworkAvailability.awaitInternet 等待网络就绪并跳过未联网的瞬间。
     */
    private fun networkConstraints(context: Context): Constraints {
        val wifiOnly = AppSettings(context).wifiOnly
        return if (wifiOnly) {
            Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()
        } else {
            Constraints.Builder().build()
        }
    }

    private fun chainName(slot: Int): String = if (slot % 2 == 0) CHAIN_WORK_0 else CHAIN_WORK_1

    private fun buildChainRequest(context: Context, slot: Int, delayMs: Long) =
        OneTimeWorkRequestBuilder<RefreshWorker>()
            .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .setConstraints(networkConstraints(context))
            .setInputData(workDataOf("force" to false, "chain_step" to true, "chain_slot" to slot))
            .build()

    fun scheduleNextChainLink(context: Context, currentSlot: Int) {
        val appContext = context.applicationContext
        val interval = AppSettings(appContext).refreshIntervalMinutes
        if (interval >= AppSettings.PERIODIC_WORK_MIN_MINUTES) return
        val nextSlot = if (currentSlot == 0) 1 else 0
        val intervalMs = interval * 60_000L
        val now = System.currentTimeMillis()
        // 对齐到固定间隔网格（例如 5 分钟周期固定在 :00/:05/:10…），延迟/耗时不会累积成时间漂移
        val nextAt = (now / intervalMs + 1) * intervalMs
        val delay = (nextAt - now).coerceAtLeast(1_000L)
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            chainName(nextSlot),
            ExistingWorkPolicy.REPLACE,
            buildChainRequest(appContext, nextSlot, delay),
        )
    }

    suspend fun rescheduleNow(appContext: Context) {
        val ctx = appContext.applicationContext
        rescheduleMutex.withLock {
            runCatching { rescheduleLocked(ctx) }
        }
    }

    fun reschedule(context: Context) {
        val appContext = context.applicationContext
        MastermindApp.appScope.launch(Dispatchers.IO) {
            rescheduleMutex.withLock {
                runCatching { rescheduleLocked(appContext) }
            }
        }
    }

    private suspend fun rescheduleLocked(appContext: Context) {
        val settings = AppSettings(appContext)
        val interval = settings.refreshIntervalMinutes
        val repo = MastermindApp.repository
        repo.ensureLoaded()
        val anyAuto = repo.accounts.value.any { it.enabled && it.autoCheckin }
        val signature = "lowpower_v4|$interval|${settings.wifiOnly}|${settings.autoCheckinHour}|${settings.autoCheckinMinute}|$anyAuto"
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cm = WorkManager.getInstance(appContext)
        val storedSignature = prefs.getString(KEY_SIGNATURE, null)

        if (storedSignature == signature && checkedInThisProcess) return

        val chainAlive = cm.getWorkInfosForUniqueWork(CHAIN_WORK_0).get(5, TimeUnit.SECONDS)
            .any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING } ||
            cm.getWorkInfosForUniqueWork(CHAIN_WORK_1).get(5, TimeUnit.SECONDS)
                .any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        val periodicAlive = cm.getWorkInfosForUniqueWork(PERIODIC_REFRESH_WORK).get(5, TimeUnit.SECONDS)
            .any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

        if (storedSignature == signature && (if (interval < AppSettings.PERIODIC_WORK_MIN_MINUTES) chainAlive else periodicAlive)) {
            checkedInThisProcess = true
            return
        }

        // 清理旧版残留任务（首次进程调度或签名变化时）
        LEGACY_WORK_NAMES.forEach { runCatching { cm.cancelUniqueWork(it) } }
        cm.cancelUniqueWork(CHAIN_WORK_0)
        cm.cancelUniqueWork(CHAIN_WORK_1)

        if (interval < AppSettings.PERIODIC_WORK_MIN_MINUTES) {
            cm.cancelUniqueWork(PERIODIC_REFRESH_WORK)
            // 若距离上次成功刷新已超过一个周期，尽快补一次；否则等到下一个周期点再唤醒，避免刚打开 App 就额外耗电
            val lastSuccess = repo.snapshots.value.values.maxOfOrNull { it.lastSuccessAt } ?: 0L
            val now = System.currentTimeMillis()
            val intervalMs = interval * 60_000L
            val delayMs = when {
                lastSuccess <= 0L -> 0L
                now - lastSuccess >= intervalMs -> 0L
                else -> {
                    // 与链式网格保持一致：等待到下一个固定周期点（距上次成功满一个周期）
                    val nextAt = ((lastSuccess / intervalMs) + 1) * intervalMs
                    if (nextAt > now) (nextAt - now).coerceAtLeast(1_000L) else 0L
                }
            }
            cm.enqueueUniqueWork(
                chainName(0),
                ExistingWorkPolicy.REPLACE,
                buildChainRequest(appContext, 0, delayMs),
            )
        } else {
            val periodic = PeriodicWorkRequestBuilder<RefreshWorker>(interval.toLong(), TimeUnit.MINUTES)
                .setConstraints(networkConstraints(appContext))
                .setInputData(workDataOf("force" to false, "chain_step" to false))
                .build()
            // 周期值变化时必须按新周期重建任务（此前用 KEEP 会沿用旧周期的任务，导致改了刷新间隔却仍按旧时间刷新）；
            // 周期未变化时上面已提前返回，不会重置倒计时。
            cm.enqueueUniquePeriodicWork(
                PERIODIC_REFRESH_WORK,
                ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
                periodic,
            )
        }

        if (anyAuto) {
            val now = ZonedDateTime.now()
            var next = now
                .withHour(settings.autoCheckinHour)
                .withMinute(settings.autoCheckinMinute)
                .withSecond(0)
                .withNano(0)
            if (!next.isAfter(now)) next = next.plusDays(1)
            val delayMs = Duration.between(now, next).toMillis().coerceAtLeast(0L)
            val daily = PeriodicWorkRequestBuilder<AutoCheckinWorker>(24, TimeUnit.HOURS)
                .setConstraints(networkConstraints(appContext))
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .build()
            // 同上：签到时间改了要按新时间重建，KEEP 会沿用旧的每日触发时间
            cm.enqueueUniquePeriodicWork(
                DAILY_CHECKIN_WORK,
                ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
                daily,
            )
        } else {
            cm.cancelUniqueWork(DAILY_CHECKIN_WORK)
        }

        prefs.edit().putString(KEY_SIGNATURE, signature).apply()
        checkedInThisProcess = true
    }
}
