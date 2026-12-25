package com.mastermind.dashboard.ui.theme

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.settings.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

object UiRefreshBus {
    val themeRevision = MutableStateFlow(0)
    fun bumpTheme() {
        themeRevision.value = themeRevision.value + 1
    }
}

/** 图标主色（星芒蓝 #2B96F3） */
val BrandBlue = Color(0xFF2B96F3)

object AppColors {
    val Good = Color(0xFF1FA971)
    val Warn = Color(0xFFE29A1F)
    val Danger = Color(0xFFE04B4B)
    val Muted = Color(0xFF8C8C99)
}

/**
 * 标准 Miuix 浅色系：灰底（#F4F5F7 surface）+ 白色卡片（surfaceContainer）+ 星芒蓝主色。
 * 修复 Monet MD3 映射下「白底灰卡」层级颠倒的问题。
 */
private val MiuixLightColors = lightColorScheme(
    primary = BrandBlue,
    primaryVariant = Color(0xFF1D84E8),
    onPrimaryVariant = Color(0xFFDCEFFF),
    primaryContainer = Color(0xFF4DA8FF),
    onPrimaryContainer = Color.White,
    tertiaryContainer = Color(0xFFE8F3FF),
    onTertiaryContainer = BrandBlue,
    background = Color(0xFFF4F5F7),
    surface = Color(0xFFF4F5F7),
    surfaceVariant = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEBEDF2),
    surfaceContainerHighest = Color(0xFFE4E7EE),
    secondaryContainer = Color(0xFFF0F2F6),
    onSecondaryContainer = Color(0xFF8C93A6),
    dividerLine = Color(0xFFEAECEF),
)

private val MiuixDarkColors = darkColorScheme(
    primary = Color(0xFF3B9EFF),
    primaryVariant = Color(0xFF277AF7),
    tertiaryContainer = Color(0xFF1D3148),
    onTertiaryContainer = Color(0xFF4DA8FF),
    background = Color(0xFF121316),
    surface = Color(0xFF121316),
    surfaceVariant = Color(0xFF1E2026),
    surfaceContainer = Color(0xFF1E2026),
    surfaceContainerHigh = Color(0xFF2A2D35),
    surfaceContainerHighest = Color(0xFF2F323C),
    secondaryContainer = Color(0xFF2A2D35),
    onSecondaryContainer = Color(0xFF9AA3B2),
    dividerLine = Color(0xFF2A2D35),
)

@Composable
fun MastermindTheme(content: @Composable () -> Unit) {
    val revision by UiRefreshBus.themeRevision.collectAsState()
    val settings = AppSettings(MastermindApp.instance)
    val ignored = revision
    val mode = when (settings.themeMode) {
        "Light" -> ColorSchemeMode.Light
        "Dark" -> ColorSchemeMode.Dark
        "MonetLight" -> ColorSchemeMode.MonetLight
        "MonetDark" -> ColorSchemeMode.MonetDark
        "MonetSystem" -> ColorSchemeMode.MonetSystem
        else -> ColorSchemeMode.System
    }
    val useMonet = mode == ColorSchemeMode.MonetSystem ||
        mode == ColorSchemeMode.MonetLight ||
        mode == ColorSchemeMode.MonetDark
    val keyColor = if (useMonet && settings.useKeyColor) BrandBlue else null
    val controller = remember(mode, keyColor) {
        ThemeController(
            colorSchemeMode = mode,
            lightColors = MiuixLightColors,
            darkColors = MiuixDarkColors,
            keyColor = keyColor,
        )
    }

    val isDark = when (mode) {
        ColorSchemeMode.Light, ColorSchemeMode.MonetLight -> false
        ColorSchemeMode.Dark, ColorSchemeMode.MonetDark -> true
        else -> isSystemInDarkTheme()
    }

    val view = LocalView.current
    SideEffect {
        (view.context as? Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !isDark
                isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    if (useMonet) {
        val raw = controller.currentColors()
        // 归一化 Monet 底/卡色阶：浅模式浅灰底白卡，深模式深灰底稍亮卡
        val normalized = if (isDark) {
            raw.copy(
                background = Color(0xFF12151B),
                surface = Color(0xFF12151B),
                surfaceContainer = Color(0xFF1D222C),
                secondaryContainer = Color(0xFF29303D),
                onSecondaryContainer = raw.onSurfaceVariantSummary,
            )
        } else {
            raw.copy(
                background = Color(0xFFF1F5FA),
                surface = Color(0xFFF1F5FA),
                surfaceContainer = Color.White,
                secondaryContainer = Color(0xFFEBF1F8),
                onSecondaryContainer = raw.onSurfaceVariantSummary,
            )
        }
        MiuixTheme(colors = normalized) {
            CompositionLocalProvider(LocalContentColor provides normalized.onSurface) {
                Box(Modifier.fillMaxSize().background(normalized.surface)) { content() }
            }
        }
    } else {
        MiuixTheme(controller = controller) {
            Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) { content() }
        }
    }
}
