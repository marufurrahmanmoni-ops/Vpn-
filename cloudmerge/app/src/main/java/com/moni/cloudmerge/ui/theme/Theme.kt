package com.moni.cloudmerge.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.moni.cloudmerge.data.settings.ThemeMode

private val Brand = Color(0xFF2457D6)

private val Light = lightColorScheme(
    primary = Brand, onPrimary = Color.White, primaryContainer = Color(0xFFDCE4FF), onPrimaryContainer = Color(0xFF0A1F5C),
    secondary = Color(0xFF00897B), secondaryContainer = Color(0xFFCDEFEA), tertiary = Color(0xFF7C4DFF),
    background = Color(0xFFF8F9FC), surface = Color(0xFFF8F9FC), surfaceContainer = Color(0xFFEFF1F7),
    error = Color(0xFFBA1A1A),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFB4C5FF), onPrimary = Color(0xFF0A2A80), primaryContainer = Color(0xFF1F3F9E), onPrimaryContainer = Color(0xFFDCE4FF),
    secondary = Color(0xFF7FD8CB), secondaryContainer = Color(0xFF00504A), tertiary = Color(0xFFCDBDFF),
    background = Color(0xFF101317), surface = Color(0xFF101317), surfaceContainer = Color(0xFF1C2026),
)

private fun ColorScheme.amoled() = copy(
    background = Color.Black, surface = Color.Black, surfaceContainer = Color(0xFF0C0C0C),
    surfaceContainerLow = Color(0xFF070707), surfaceContainerHigh = Color(0xFF121212), surfaceContainerHighest = Color(0xFF1A1A1A),
    surfaceContainerLowest = Color.Black,
)

private val AppTypography = Typography().let { t ->
    t.copy(
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp),
    )
}

@Composable
fun CloudMergeTheme(mode: ThemeMode, dynamic: Boolean, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }
    val ctx = LocalContext.current
    val base = when {
        dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light
    }
    val scheme = if (mode == ThemeMode.AMOLED) base.amoled() else base
    MaterialTheme(colorScheme = scheme, typography = AppTypography, content = content)
}
