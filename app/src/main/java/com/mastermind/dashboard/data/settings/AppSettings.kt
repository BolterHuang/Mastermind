package com.mastermind.dashboard.data.settings

import android.content.Context

/**
 * 应用设置（SharedPreferences）：
 * 刷新周期、仅 Wi-Fi、主题模式与种子色、预警开关等（自动签到改为按账号在编辑页控制）。
 */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("mastermind_settings", Context.MODE_PRIVATE)

    init {
        // v1.0.2 起默认使用标准 Miuix 浅色/深色灰底白卡配色（避免 Monet 色阶反置）
        if (!prefs.getBoolean(KEY_THEME_MIGRATED_V102, false)) {
            prefs.edit()
                .putString(KEY_THEME_MODE, "System")
                .putBoolean(KEY_THEME_MIGRATED_V102, true)
                .apply()
        }
        // 清理已下线的积分守护开关与全局预警阈值残留配置
        if (prefs.contains("live_guard_enabled") || prefs.contains("global_warn_threshold")) {
            prefs.edit()
                .remove("live_guard_enabled")
                .remove("global_warn_threshold")
                .apply()
        }
    }

    /** 自动刷新周期（分钟）：最短 1 分钟（1~14 分钟走链式一次性任务，≥15 分钟走系统周期任务），最长 7 天 */
    var refreshIntervalMinutes: Int
        get() = prefs.getInt(KEY_INTERVAL, 30).coerceIn(MIN_REFRESH_MINUTES, MAX_REFRESH_MINUTES)
        set(value) = prefs.edit().putInt(KEY_INTERVAL, value.coerceIn(MIN_REFRESH_MINUTES, MAX_REFRESH_MINUTES)).apply()

    /** 每天自动签到的小时（0~23，本地时区） */
    var autoCheckinHour: Int
        get() = prefs.getInt(KEY_CHECKIN_HOUR, 8).coerceIn(0, 23)
        set(value) = prefs.edit().putInt(KEY_CHECKIN_HOUR, value.coerceIn(0, 23)).apply()

    /** 每天自动签到的分钟（0~59） */
    var autoCheckinMinute: Int
        get() = prefs.getInt(KEY_CHECKIN_MINUTE, 0).coerceIn(0, 59)
        set(value) = prefs.edit().putInt(KEY_CHECKIN_MINUTE, value.coerceIn(0, 59)).apply()

    /** 格式化每天自动签到时间为 HH:mm */
    fun autoCheckinTimeText(): String = "%02d:%02d".format(autoCheckinHour, autoCheckinMinute)

    /** 首次安装引导页是否已完成（完成或跳过都置 true） */
    var onboardingDone: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING_DONE, value).apply()

    var wifiOnly: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, false)
        set(value) = prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    var notificationsEnabled: Boolean
        get() = prefs.getBoolean(KEY_NOTIFY, true)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFY, value).apply()

    var autoCheckinWorkBuddy: Boolean
        get() = prefs.getBoolean(KEY_AUTO_WB, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_WB, value).apply()

    var autoCheckinTrae: Boolean
        get() = prefs.getBoolean(KEY_AUTO_TRAE, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_TRAE, value).apply()

    var autoCheckinSub2: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SUB2, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_SUB2, value).apply()

    /** 旧版全局自动签到开关迁移到账号级 autoCheckin 的一次性标记 */
    var autoCheckinMigratedPerAccount: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECKIN_MIGRATED, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CHECKIN_MIGRATED, value).apply()

    /** themeMode 取值：System / Light / Dark / MonetSystem / MonetLight / MonetDark */
    var themeMode: String
        get() = prefs.getString(KEY_THEME_MODE, "System") ?: "System"
        set(value) = prefs.edit().putString(KEY_THEME_MODE, value).apply()

    /** 是否启用图标蓝种子色（Monet 模式下覆盖壁纸取色） */
    var useKeyColor: Boolean
        get() = prefs.getBoolean(KEY_USE_KEY_COLOR, true)
        set(value) = prefs.edit().putBoolean(KEY_USE_KEY_COLOR, value).apply()

    companion object {
        const val KEY_INTERVAL = "refresh_interval_minutes"
        const val KEY_CHECKIN_HOUR = "auto_checkin_hour"
        const val KEY_CHECKIN_MINUTE = "auto_checkin_minute"
        const val KEY_ONBOARDING_DONE = "onboarding_done"
        const val MIN_REFRESH_MINUTES = 1
        const val MAX_REFRESH_MINUTES = 7 * 24 * 60
        const val PERIODIC_WORK_MIN_MINUTES = 15
        const val KEY_SCHEDULE_SIGNATURE = "work_schedule_signature"
        const val KEY_WIFI_ONLY = "wifi_only"
        const val KEY_NOTIFY = "notifications_enabled"
        const val KEY_AUTO_WB = "auto_checkin_workbuddy"
        const val KEY_AUTO_TRAE = "auto_checkin_trae"
        const val KEY_AUTO_SUB2 = "auto_checkin_sub2"
        const val KEY_THEME_MODE = "theme_mode"
        const val KEY_USE_KEY_COLOR = "use_key_color"
        const val KEY_THEME_MIGRATED_V102 = "theme_migrated_v102"
        const val KEY_AUTO_CHECKIN_MIGRATED = "auto_checkin_migrated_per_account"

        val THEME_MODES = listOf("System", "Light", "Dark", "MonetSystem", "MonetLight", "MonetDark")
        val THEME_MODE_LABELS = listOf(
            "跟随系统（Miuix 标准）", "浅色", "深色", "Monet 壁纸取色", "Monet 浅色", "Monet 深色",
        )
    }
}
