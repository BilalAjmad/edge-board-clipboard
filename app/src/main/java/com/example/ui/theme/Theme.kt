package com.example.ui.theme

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
import com.example.AppThemeMode

private val AppLightColorScheme = lightColorScheme(
    primary = EmeraldPrimaryLight,
    onPrimary = EmeraldOnPrimaryLight,
    primaryContainer = EmeraldContainerLight,
    onPrimaryContainer = EmeraldOnContainerLight,
    secondary = TealSecondaryLight,
    onSecondary = TealOnSecondaryLight,
    secondaryContainer = TealContainerLight,
    onSecondaryContainer = TealOnContainerLight,
    tertiary = AmberTertiaryLight,
    tertiaryContainer = AmberContainerLight,
    onTertiaryContainer = AmberOnContainerLight,
    background = SurfaceLight,
    onBackground = OnSurfaceLight,
    surface = SurfaceCardLight,
    onSurface = OnSurfaceLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    surfaceContainerHigh = Color(0xFFE4E4E7),
    outline = OutlineLight,
    outlineVariant = OutlineVariantLight,
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF991B1B)
)

private val AppBlackColorScheme = darkColorScheme(
    primary = EmeraldPrimaryBlack,
    onPrimary = EmeraldOnPrimaryBlack,
    primaryContainer = EmeraldContainerBlack,
    onPrimaryContainer = EmeraldOnContainerBlack,
    secondary = TealSecondaryBlack,
    onSecondary = TealOnSecondaryBlack,
    secondaryContainer = TealContainerBlack,
    onSecondaryContainer = TealOnContainerBlack,
    tertiary = AmberTertiaryBlack,
    tertiaryContainer = AmberContainerBlack,
    onTertiaryContainer = AmberOnContainerBlack,
    background = SurfaceBlack,
    onBackground = OnSurfaceBlack,
    surface = SurfaceCardBlack,
    onSurface = OnSurfaceBlack,
    surfaceVariant = SurfaceVariantBlack,
    onSurfaceVariant = OnSurfaceVariantBlack,
    surfaceContainerHigh = Color(0xFF1A1F26),
    outline = OutlineBlack,
    outlineVariant = OutlineVariantBlack,
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2)
)

@Composable
fun isDarkAppearance(themeMode: AppThemeMode): Boolean = when (themeMode) {
    AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    AppThemeMode.LIGHT -> false
    AppThemeMode.BLACK -> true
}

@Composable
fun MyApplicationTheme(
    themeMode: AppThemeMode = AppThemeMode.LIGHT,
    darkTheme: Boolean = isDarkAppearance(themeMode),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> AppBlackColorScheme
        else -> AppLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
