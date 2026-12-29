package com.mastermind.dashboard.shortcut

/**
 * 桌面快捷方式（App Shortcuts）契约。
 * 纯 Kotlin 解析逻辑，不依赖 android.net.Uri，便于 JVM 单元测试直接覆盖。
 */
object ShortcutContract {
    const val SHORTCUT_ID_CHECKIN = "checkin"
    const val SHORTCUT_ID_STATS = "stats"

    const val ACTION_CHECKIN = "checkin"
    const val ACTION_STATS = "stats"

    const val EXTRA_SHORTCUT_ACTION = "shortcut_action"

    private const val SCHEME_PREFIX = "mastermind://shortcut/"

    /** 解析静态 shortcuts.xml 的 data URI 或显式 Intent extra，返回 checkin / stats / null。 */
    fun resolveAction(dataString: String?, extraAction: String?): String? {
        normalize(extraAction)?.let { return it }
        val raw = dataString?.trim().orEmpty()
        if (raw.startsWith(SCHEME_PREFIX, ignoreCase = true)) {
            val tail = raw.substring(SCHEME_PREFIX.length)
            val segment = tail.substringBefore('?').substringBefore('#').trim('/').lowercase()
            return normalize(segment)
        }
        return null
    }

    private fun normalize(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        SHORTCUT_ID_CHECKIN -> ACTION_CHECKIN
        SHORTCUT_ID_STATS, "detail", "details" -> ACTION_STATS
        else -> null
    }
}
