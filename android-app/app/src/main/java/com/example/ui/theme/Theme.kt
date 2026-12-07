package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import com.example.model.JarvisThemeId

val LocalJarvisThemeId = staticCompositionLocalOf { JarvisThemeId.EMERALD }

@Composable
fun JarvisTheme(
    themeId: JarvisThemeId = JarvisThemeId.EMERALD,
    content: @Composable () -> Unit
) {
    val colorScheme = darkColorScheme(
        primary = themeId.accent,
        onPrimary = themeId.onAccent,
        primaryContainer = themeId.edge,
        onPrimaryContainer = themeId.replyText,
        secondary = themeId.altAccent,
        onSecondary = ObsidianBg,
        secondaryContainer = CarbonElevated,
        onSecondaryContainer = InkPrimary,
        tertiary = themeId.gradStart,
        background = ObsidianBg,
        onBackground = InkPrimary,
        surface = CarbonSurface,
        onSurface = InkPrimary,
        surfaceVariant = CarbonElevated,
        onSurfaceVariant = InkSecondary,
        surfaceContainerHigh = CarbonHighest,
        outline = themeId.edge,
        outlineVariant = ColorOutlineSubtle,
        error = AlertCrimson,
        onError = InkPrimary
    )

    CompositionLocalProvider(LocalJarvisThemeId provides themeId) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = JarvisTypography,
            content = content
        )
    }
}

private val ColorOutlineSubtle = androidx.compose.ui.graphics.Color(0xFF232B30)
