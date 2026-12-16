package com.friday.assistant.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.friday.assistant.settings.ThemeMode

private val FridayDarkColorScheme = darkColorScheme(
    primary = FridayCyan,
    onPrimary = Color(0xFF001F2E),
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = FridayTeal,
    onSecondary = Color(0xFF00201C),
    secondaryContainer = Color(0xFF134E4A),
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = FridayAmber,
    background = ObsidianBg,
    onBackground = TextPrimaryDark,
    surface = ObsidianSurface,
    onSurface = TextPrimaryDark,
    surfaceVariant = ObsidianSurfaceVariant,
    onSurfaceVariant = TextSecondaryDark,
    outline = ObsidianOutline,
    error = FridayRed
)

private val FridayAmoledColorScheme = FridayDarkColorScheme.copy(
    background = AmoledBg,
    surface = AmoledSurface
)

private val FridayLightColorScheme = lightColorScheme(
    primary = FridayCyanDim,
    onPrimary = Color.White,
    secondary = Color(0xFF0F766E),
    background = Color(0xFFF8FAFC),
    surface = Color.White,
    onBackground = Color(0xFF0F172A),
    onSurface = Color(0xFF0F172A)
)

@Composable
fun FridayTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val colorScheme = when (themeMode) {
        ThemeMode.DARK -> FridayDarkColorScheme
        ThemeMode.AMOLED_DARK -> FridayAmoledColorScheme
        ThemeMode.SYSTEM -> if (isSystemInDarkTheme()) FridayDarkColorScheme else FridayLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = FridayTypography,
        content = content
    )
}
