package com.dxrkfuture.usbhuskplayer.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val DarkColorScheme = darkColorScheme(
    primary = HuskAccentDark,
    onPrimary = HuskOnAccentDark,
    primaryContainer = Color(0xFF252833),
    onPrimaryContainer = Color(0xFFF4F5F8),
    secondary = Color(0xFFB4B7C5),
    onSecondary = Color(0xFF181A20),
    secondaryContainer = Color(0xFF20222A),
    onSecondaryContainer = Color(0xFFE2E4EC),
    tertiary = HiResAmberDark,
    onTertiary = Color(0xFF3A2600),
    background = HuskDarkBg,
    onBackground = HuskSoftWhite,
    surface = HuskDarkBg,
    onSurface = HuskSoftWhite,
    surfaceVariant = HuskDarkContainerHigh,
    onSurfaceVariant = HuskMutedText,
    surfaceDim = HuskDarkSurfaceDim,
    surfaceBright = HuskDarkContainerHighest,
    surfaceContainerLowest = HuskDarkSurfaceDim,
    surfaceContainerLow = HuskDarkCard,
    surfaceContainer = HuskDarkContainer,
    surfaceContainerHigh = HuskDarkContainerHigh,
    surfaceContainerHighest = HuskDarkContainerHighest,
    outline = HuskDarkOutline,
    outlineVariant = HuskDarkOutlineVariant,
    error = Color(0xFFFF5C6C),
    onError = Color(0xFF2B0007),
    errorContainer = Color(0xFF3D141B),
    onErrorContainer = Color(0xFFFFD9DD)
)

private val LightColorScheme = lightColorScheme(
    primary = HuskAccentLight,
    onPrimary = HuskOnAccentLight,
    primaryContainer = Color(0xFFE6E8EF),
    onPrimaryContainer = Color(0xFF14151A),
    secondary = Color(0xFF5A5E6B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFECEEF4),
    onSecondaryContainer = Color(0xFF1A1C23),
    tertiary = HiResAmberLight,
    onTertiary = Color.White,
    background = HuskLightBg,
    onBackground = Color(0xFF111216),
    surface = HuskLightBg,
    onSurface = Color(0xFF111216),
    surfaceVariant = HuskLightContainerHigh,
    onSurfaceVariant = Color(0xFF686C7A),
    surfaceDim = HuskLightSurfaceDim,
    surfaceBright = HuskLightCard,
    surfaceContainerLowest = HuskLightCard,
    surfaceContainerLow = HuskLightContainer,
    surfaceContainer = HuskLightContainer,
    surfaceContainerHigh = HuskLightContainerHigh,
    surfaceContainerHighest = HuskLightContainerHighest,
    outline = HuskLightOutline,
    outlineVariant = HuskLightOutlineVariant,
    error = Color(0xFFD92D43),
    onError = Color.White,
    errorContainer = Color(0xFFFFE5E8),
    onErrorContainer = Color(0xFF4F0511)
)

@Composable
fun AlsaPlayerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
