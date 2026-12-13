package org.mohtech.app.core.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import org.mohtech.app.core.haptics.LocalRaqeemHaptics
import org.mohtech.app.core.haptics.rememberRaqeemHaptics

private val DarkColorScheme = darkColorScheme(
    primary = RaqeemColors.EmeraldGreen,
    onPrimary = RaqeemColors.BackgroundSlate,
    secondary = RaqeemColors.ElectricCyan,
    onSecondary = RaqeemColors.BackgroundSlate,
    background = RaqeemColors.BackgroundSlate,
    onBackground = RaqeemColors.TextPrimary,
    surface = RaqeemColors.SurfaceCard,
    onSurface = RaqeemColors.TextPrimary,
    surfaceVariant = RaqeemColors.SurfaceElevated,
    onSurfaceVariant = RaqeemColors.TextSecondary,
    outline = RaqeemColors.SurfaceBorder,
    error = RaqeemColors.CoralRose,
    onError = RaqeemColors.TextPrimary
)

val LocalReduceMotion = staticCompositionLocalOf { false }

@Composable
fun RaqeemTheme(
    darkTheme: Boolean = true, // Default to Fintech Slate Dark
    reduceMotion: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = DarkColorScheme
    val cairoFont = getCairoFontFamily()
    val typography = remember(cairoFont) { createRaqeemTypography(cairoFont) }

    val haptics = rememberRaqeemHaptics()

    // Enforce Arabic RTL globally and provide RaqeemHaptics & ReduceMotion
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalRaqeemHaptics provides haptics,
        LocalReduceMotion provides reduceMotion
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content
        )
    }
}
