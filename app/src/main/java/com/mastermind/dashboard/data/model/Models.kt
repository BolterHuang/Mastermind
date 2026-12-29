package com.mastermind.dashboard.data.model

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.math.RoundingMode

@Serializable
enum class ProviderKind(
    val displayName: String,
    val shortLabel: String,
    val credentialHint: String,
) {
    DEEPSEEK("DeepSeek", "DS", "API Key（sk-…）；可选网页登录获取用量令牌"),
    MIMO("小米 MiMo", "MiMo", "按量 Key（sk-…）；Token Plan 另需专属 Key（tp-…）"),
    WORKBUDDY("WorkBuddy", "WB", "网页登录 Cookie（在 App 内登录后自动抓取）"),
    TRAE("Trae（个人版）", "Trae", "网页 OAuth 登录授权（自动换 Token，绑定设备号）"),
    QODER("Qoder", "Qoder", "官方 Personal Access Token（PAT）"),
    KIMI("Kimi", "Kimi", "API Key 查余额 / 网页登录查按日与模型明细 / Kimi Code Key 查套餐"),
    RELAY_NEWAPI("中转站 · New API / One API", "NewAPI", "系统访问令牌 + 用户 ID，或 sk- 令牌"),
    RELAY_SUB2API("中转站 · Sub2API", "Sub2", "API Key（sk-…）；可选网页登录以查看账户余额与签到"),
    RELAY_CUSTOM("中转站 · 自定义", "自定义", "自定义 URL、请求头与 JSON 字段路径"),
}

@Serializable
enum class Region(val displayName: String) {
    CN("国内版"),
    GLOBAL("国际版"),
}

@Serializable
data class HeaderPair(val name: String, val value: String)

@Serializable
data class AccountConfig(
    /** 中转站 / 自定义站点根地址（强制 https；局域网自用 http 需 allowInsecureHttp） */
    val baseUrl: String = "",
    /** MiMo Token Plan 域名（默认国内） */
    val tokenPlanBaseUrl: String = "https://token-plan-cn.xiaomimimo.com",
    /** New API / One API：quota ÷ 该除数 = 金额（默认 1 元 = 500000 quota） */
    val quotaDivisor: String = "500000",
    val currencySymbol: String = "",
    /** New API 的 New-Api-User 头 */
    val userId: String = "",
    val httpMethod: String = "GET",
    val requestBody: String = "",
    val primaryPath: String = "",
    val usedPath: String = "",
    val divisor: String = "1",
    val multiplier: String = "1",
    val decimalPlaces: Int = 2,
    val customHeaders: List<HeaderPair> = emptyList(),
    /** 卡片/详情里「打开官网」地址 */
    val webUrl: String = "",
    /** Trae 客户端版本号 / Qoder UA 版本 */
    val clientVersion: String = "",
    val clientId: String = "",
    /** Trae 固定数字设备号（12~20 位纯数字） */
    val deviceId: String = "",
    val machineId: String = "",
    /** Kimi 开放平台组织 ID（可选；留空自动取网页登录态下第一个组织） */
    val organizationId: String = "",
    val allowInsecureHttp: Boolean = false,
    /** 持久化在 config_json 中的自动签到标记（与 QuotaAccount.autoCheckin 同步） */
    val autoCheckin: Boolean = false,
)

@Serializable
data class QuotaAccount(
    val id: String,
    val kind: ProviderKind,
    val label: String,
    val region: Region = Region.CN,
    val enabled: Boolean = true,
    val sortOrder: Int = 0,
    /** 预警阈值（按各平台主指标单位，如 10 表示 ¥10 / 10 积分 / $10） */
    val warnThreshold: String? = null,
    /** 按账号单独控制的自动签到开关（在卡片编辑页开启，默认关闭） */
    val autoCheckin: Boolean = false,
    val config: AccountConfig = AccountConfig(),
)

@Serializable
data class StoredCredentials(
    /** DeepSeek: sk- API Key；MiMo: 按量 Key；Sub2API: sk- Key；New API: 令牌 */
    val apiKey: String = "",
    /** MiMo Token Plan 专属 Key（tp-…） */
    val planApiKey: String = "",
    /** DeepSeek 网页用量 Token（localStorage.userToken） */
    val webToken: String = "",
    /** WorkBuddy 网页 Cookie */
    val cookie: String = "",
    /** 抓取 Cookie/Token 时的 WebView User-Agent */
    val userAgent: String = "",
    /** New API 系统访问令牌 / Sub2API auth_token / Trae accessToken / 自定义模板占位符 */
    val accessToken: String = "",
    /** Sub2API refresh_token / Trae RefreshToken */
    val refreshToken: String = "",
    val expiresAt: Long = 0L,
    /** Qoder Personal Access Token */
    val pat: String = "",
    /** Qoder 短期 jobToken */
    val jobToken: String = "",
    val jobTokenExpiresAt: Long = 0L,
    /** Trae 设备号等（与 config 保持同步） */
    val deviceId: String = "",
    /** Trae 授权用户 ID（用于无签名刷新接口 UserID） */
    val userId: String = "",
    /** Trae 刷新网关 host（个人版默认 api.trae.cn，企业版取回调 host） */
    val tokenHost: String = "",
    /** Trae OAuth clientId（默认 ono9krqynydwx5） */
    val clientId: String = "",
    /** Trae PKCE 换 Token 流程使用的设备私钥（PKCS#8 PEM，Keystore 加密保存） */
    val devicePrivateKey: String = "",
    /** Trae DeviceInfo JSON（与 devicePrivateKey 配对，用于 DeviceProof 签名刷新） */
    val deviceInfoJson: String = "",
    /** 自定义中转站的额外 Header 值 */
    val customHeaders: List<HeaderPair> = emptyList(),
) {
    fun isBlank(): Boolean =
        apiKey.isBlank() && planApiKey.isBlank() && webToken.isBlank() && cookie.isBlank() &&
            accessToken.isBlank() && refreshToken.isBlank() && pat.isBlank() && jobToken.isBlank() &&
            customHeaders.all { it.value.isBlank() }

    fun masked(): String = buildString {
        fun add(name: String, value: String) {
            if (value.isBlank()) return
            if (isNotEmpty()) append(" · ")
            append(name).append(" ").append(maskSecret(value))
        }
        add("Key", apiKey)
        add("套餐Key", planApiKey)
        add("网页Token", webToken)
        add("Cookie", cookie)
        add("访问令牌", accessToken)
        add("刷新令牌", refreshToken)
        add("PAT", pat)
        add("JobToken", jobToken)
    }
}

fun maskSecret(value: String): String {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.length <= 8) return "••••"
    return trimmed.take(4) + "…" + trimmed.takeLast(4)
}

@Serializable
enum class MetricTone { NORMAL, GOOD, WARN, DANGER, MUTED }

@Serializable
data class MetricValue(
    val amount: String?,
    val unit: String,
    val label: String,
) {
    fun decimal(): BigDecimal? = amount?.toBigDecimalOrNull()
}

@Serializable
data class MetricItem(
    val label: String,
    val value: String,
    val tone: MetricTone = MetricTone.NORMAL,
)

/**
 * 通用进度条。
 * [progress] 为「已消耗比例」0f..1f（进度条填充量，1 表示耗尽）。
 */
@Serializable
data class QuotaBar(
    val label: String,
    val progress: Float,
    val text: String,
    val caption: String? = null,
    val tone: MetricTone = MetricTone.NORMAL,
)

@Serializable
data class ExpiryInfo(
    val label: String,
    val timestampMs: Long? = null,
    val daysLeft: Int? = null,
    val note: String? = null,
)

@Serializable
data class UsageSummary(
    val todayCost: MetricValue? = null,
    val monthCost: MetricValue? = null,
    val todayTokens: Long? = null,
    val monthTokens: Long? = null,
    val note: String? = null,
)

@Serializable
enum class QuickActionId { CHECKIN }

@Serializable
enum class SnapshotStatus { OK, PARTIAL, AUTH_EXPIRED, NETWORK_ERROR, WAF_BLOCKED, PARSE_ERROR }

@Serializable
data class PackInfo(
    val name: String,
    val amount: String,
    val unit: String = "积分",
    val expireAtMs: Long? = null,
    val note: String? = null,
)

@Serializable
data class DailyPoint(
    val day: String,
    val cost: String = "0",
    val original: String? = null,
    val gift: String? = null,
    val tokens: Long? = null,
    val calls: Long? = null,
)

@Serializable
data class ModelUsage(
    val name: String,
    val cost: String = "0",
    val tokens: Long? = null,
    val calls: Long? = null,
)

/**
 * 逐笔积分收支流水。[isIncome] 为 true 表示收入（发放/退款/正向入账），false 表示支出（模型消耗/扣费）。
 */
@Serializable
data class LedgerEntry(
    val title: String,
    val amount: String,
    val isIncome: Boolean,
    val timestampMs: Long? = null,
    val subtitle: String? = null,
    val unit: String = "积分",
)

@Serializable
data class QuotaSnapshot(
    val accountId: String,
    val title: String,
    val subtitle: String? = null,
    val primary: MetricValue? = null,
    val breakdown: List<MetricItem> = emptyList(),
    val bars: List<QuotaBar> = emptyList(),
    val nearestExpiry: ExpiryInfo? = null,
    val usage: UsageSummary? = null,
    val availableActions: List<QuickActionId> = emptyList(),
    val status: SnapshotStatus = SnapshotStatus.OK,
    val staleNote: String? = null,
    val fetchedAt: Long,
    val lastSuccessAt: Long,
    val daily: List<DailyPoint> = emptyList(),
    val modelUsage: List<ModelUsage> = emptyList(),
    val packs: List<PackInfo> = emptyList(),
    val ledger: List<LedgerEntry> = emptyList(),
    val detailNote: String? = null,
) {
    val isError: Boolean
        get() = status == SnapshotStatus.NETWORK_ERROR || status == SnapshotStatus.PARSE_ERROR ||
            status == SnapshotStatus.WAF_BLOCKED
}

data class RefreshOutcome(
    val snapshot: QuotaSnapshot,
    val updatedCredentials: StoredCredentials? = null,
)

data class ActionResult(
    val success: Boolean,
    val message: String,
    val updatedCredentials: StoredCredentials? = null,
)

fun BigDecimal.toMoneyString(decimals: Int = 2): String =
    setScale(decimals, RoundingMode.HALF_UP).toPlainString()

fun String.toBigDecimalSafe(): BigDecimal? = trim().toBigDecimalOrNull()

/** 按时间戳过滤流水：[startMs, endMs] 闭区间；无时间戳的记录在限定时间段时不混入。 */
fun filterLedgerByRange(entries: List<LedgerEntry>, startMs: Long, endMs: Long): List<LedgerEntry> =
    entries.filter { e -> e.timestampMs != null && e.timestampMs in startMs..endMs }
