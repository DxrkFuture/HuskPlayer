package com.dxrkfuture.usbhuskplayer.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFC4B5FD),
    onPrimary = Color(0xFF281B52),
    primaryContainer = Color(0xFF3E316A),
    onPrimaryContainer = Color(0xFFE7DEFF),
    secondary = Color(0xFFBDC2D6),
    onSecondary = Color(0xFF272C3D),
    secondaryContainer = Color(0xFF34394B),
    onSecondaryContainer = Color(0xFFDDE2F6),
    tertiary = HiResAmberDark,
    onTertiary = Color(0xFF422C00),
    background = HuskDarkBg,
    onBackground = Color(0xFFE6E6EC),
    surface = HuskDarkBg,
    onSurface = Color(0xFFE6E6EC),
    surfaceVariant = HuskDarkContainerHigh,
    onSurfaceVariant = Color(0xFFA0A3B1),
    surfaceDim = HuskDarkSurfaceDim,
    surfaceBright = HuskDarkContainerHighest,
    surfaceContainerLowest = HuskDarkSurfaceDim,
    surfaceContainerLow = HuskDarkCard,
    surfaceContainer = HuskDarkContainer,
    surfaceContainerHigh = HuskDarkContainerHigh,
    surfaceContainerHighest = HuskDarkContainerHighest,
    outline = HuskDarkOutline,
    outlineVariant = HuskDarkOutlineVariant
)

private val LightColorScheme = lightColorScheme(
    primary = Purple40,
    secondary = PurpleGrey40,
    tertiary = Pink40
)

@Composable
fun AlsaPlayerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) {
                // Keep Material You accents, enforce layered tinted dark surfaces
                dynamicDarkColorScheme(context).copy(
                    background = HuskDarkBg,
                    surface = HuskDarkBg,
                    surfaceDim = HuskDarkSurfaceDim,
                    surfaceBright = HuskDarkContainerHighest,
                    surfaceContainerLowest = HuskDarkSurfaceDim,
                    surfaceContainerLow = HuskDarkCard,
                    surfaceContainer = HuskDarkContainer,
                    surfaceContainerHigh = HuskDarkContainerHigh,
                    surfaceContainerHighest = HuskDarkContainerHighest,
                    outlineVariant = HuskDarkOutlineVariant
                )
            } else {
                dynamicLightColorScheme(context)
            }
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}