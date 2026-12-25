package com.mastermind.dashboard

import android.app.Application
import com.mastermind.dashboard.data.repo.QuotaRepository
import com.mastermind.dashboard.work.Notifications
import com.mastermind.dashboard.work.WorkScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class MastermindApp : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        repository = QuotaRepository(this)
        // 本地数据库懒加载：前台 MainActivity / 后台 Worker 会各自调用 ensureLoaded()，
        // 避免小组件点击或后台任务拉起进程时在主线程做同步 SQLite 读取。
        Notifications.ensureChannels(this)
        // 冷启动（含小组件点击拉起）不在主进程创建时读写 WorkManager 数据库，保持冷启动轻量省电。
        // 周期刷新由 MainActivity 打开时、设置变更时与开机/更新广播负责调度。
    }

    companion object {
        lateinit var instance: MastermindApp
            private set
        lateinit var appScope: CoroutineScope
            private set
        lateinit var repository: QuotaRepository
            private set
    }
}
