package com.mastermind.dashboard.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.mastermind.dashboard.MastermindApp
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack

@Serializable
sealed interface Route : NavKey {
    @Serializable
    data object Onboarding : Route

    @Serializable
    data object Main : Route

    @Serializable
    data class EditAccount(val accountId: String? = null, val presetKindName: String? = null) : Route

    @Serializable
    data class AuthWebView(val kindName: String, val accountId: String) : Route
}

@Composable
fun AppRoot(
    deepLinkAccountId: String? = null,
    requestedTab: Int? = null,
    requestedCheckin: Int = 0,
    onDeepLinkHandled: () -> Unit = {},
    onTabHandled: () -> Unit = {},
) {
    val settings = MastermindApp.repository.settings
    // 首次安装（未完成引导）且不是从小组件深链进入时，先展示权限引导页
    val startWithOnboarding = remember { !settings.onboardingDone && deepLinkAccountId == null }
    val backStack = rememberNavBackStack<Route>(if (startWithOnboarding) Route.Onboarding else Route.Main)
    // 小组件点击：打开 App 并直达对应账号编辑/详情页（含 App 已在运行时 onNewIntent 场景）
    LaunchedEffect(deepLinkAccountId) {
        val id = deepLinkAccountId ?: return@LaunchedEffect
        while (backStack.size > 1 && backStack.lastOrNull() is Route.EditAccount) {
            backStack.removeAt(backStack.lastIndex)
        }
        backStack.add(Route.EditAccount(id, null))
        onDeepLinkHandled()
    }
    // 快捷方式 / 通知切 Tab 时若正停留在二级编辑页，先退回主页面，保证目标 Tab 可见
    LaunchedEffect(requestedTab, requestedCheckin) {
        if (requestedTab == null && requestedCheckin <= 0) return@LaunchedEffect
        while (backStack.size > 1 && (backStack.lastOrNull() is Route.EditAccount || backStack.lastOrNull() is Route.AuthWebView)) {
            backStack.removeAt(backStack.lastIndex)
        }
    }
    NavDisplay(
        backStack = backStack,
        onBack = { backStack.removeLastOrNull() },
    ) {
        entry<Route.Onboarding> { _ ->
            OnboardingScreen(
                onDone = {
                    settings.onboardingDone = true
                    if (backStack.size > 1) {
                        backStack.removeAt(backStack.lastIndex)
                    } else {
                        backStack.clear()
                        backStack.add(Route.Main)
                    }
                },
            )
        }
        entry<Route.Main> { _ ->
            MainScreen(
                onAddAccount = { backStack.add(Route.EditAccount(null, null)) },
                onEditAccount = { id -> backStack.add(Route.EditAccount(id, null)) },
                onOpenAuth = { kind, id -> backStack.add(Route.AuthWebView(kind.name, id)) },
                requestedTab = requestedTab,
                onTabHandled = onTabHandled,
                requestedCheckin = requestedCheckin,
                onOpenOnboarding = { backStack.add(Route.Onboarding) },
            )
        }
        entry<Route.EditAccount> { route ->
            EditAccountScreen(
                accountId = route.accountId,
                onBack = { backStack.removeLastOrNull() },
                onOpenAuth = { kind, id -> backStack.add(Route.AuthWebView(kind.name, id)) },
            )
        }
        entry<Route.AuthWebView> { route ->
            AuthWebViewScreen(
                kindName = route.kindName,
                accountId = route.accountId,
                onBack = { backStack.removeLastOrNull() },
            )
        }
    }
}
