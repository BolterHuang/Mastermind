package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.AccountConfig
import com.mastermind.dashboard.data.model.ProviderKind

object ProviderRegistry {
    private val adapters: Map<ProviderKind, ProviderAdapter> = listOf(
        DeepSeekAdapter(),
        MimoAdapter(),
        WorkBuddyAdapter(),
        TraeAdapter(),
        QoderAdapter(),
        KimiAdapter(),
        NewApiRelayAdapter(),
        Sub2ApiRelayAdapter(),
        CustomRelayAdapter(),
    ).associateBy { it.kind }

    fun adapter(kind: ProviderKind): ProviderAdapter =
        adapters[kind] ?: error("未注册的平台类型：$kind")

    fun all(): List<ProviderAdapter> = ProviderKind.entries.map { adapter(it) }

    fun defaultConfig(kind: ProviderKind): AccountConfig = when (kind) {
        ProviderKind.RELAY_SUB2API -> Sub2ApiRelayAdapter.defaultConfig()
        ProviderKind.RELAY_NEWAPI -> AccountConfig(quotaDivisor = "500000", currencySymbol = "¥")
        ProviderKind.RELAY_CUSTOM -> AccountConfig(quotaDivisor = "1", divisor = "1", multiplier = "1", decimalPlaces = 2)
        ProviderKind.MIMO -> AccountConfig(tokenPlanBaseUrl = "https://token-plan-cn.xiaomimimo.com")
        ProviderKind.DEEPSEEK -> AccountConfig(webUrl = "https://platform.deepseek.com/usage")
        ProviderKind.WORKBUDDY -> AccountConfig(webUrl = "https://www.workbuddy.cn/")
        ProviderKind.QODER -> AccountConfig(webUrl = "https://qoder.cn/account/integrations")
        ProviderKind.TRAE -> AccountConfig(webUrl = "https://www.trae.cn/", clientVersion = TraeAdapter.DEFAULT_VERSION)
        ProviderKind.KIMI -> AccountConfig(webUrl = KimiAdapter.openPlatformWebUrl(com.mastermind.dashboard.data.model.Region.CN))
    }

    fun defaultLabel(kind: ProviderKind): String = when (kind) {
        ProviderKind.DEEPSEEK -> "DeepSeek"
        ProviderKind.MIMO -> "小米 MiMo"
        ProviderKind.WORKBUDDY -> "WorkBuddy"
        ProviderKind.TRAE -> "Trae"
        ProviderKind.QODER -> "Qoder"
        ProviderKind.KIMI -> "Kimi"
        ProviderKind.RELAY_NEWAPI -> "New API 中转站"
        ProviderKind.RELAY_SUB2API -> "Sub2API 中转站"
        ProviderKind.RELAY_CUSTOM -> "自定义中转站"
    }

    /** 支持在 App 内通过 WebView 获取/更新凭据的平台 */
    fun supportsWebAuth(kind: ProviderKind): Boolean = when (kind) {
        ProviderKind.DEEPSEEK, ProviderKind.WORKBUDDY, ProviderKind.TRAE, ProviderKind.QODER,
        ProviderKind.RELAY_SUB2API, ProviderKind.KIMI -> true
        else -> false
    }
}
