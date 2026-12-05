package com.moni.pocketmed.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.moni.pocketmed.core.settings.ThemeMode

private val Teal = Color(0xFF0E7C66)
private val TealLight = Color(0xFF5BD6B8)

private val Light = lightColorScheme(
    primary = Teal, onPrimary = Color.White,
    primaryContainer = Color(0xFFB8F0E0), onPrimaryContainer = Color(0xFF00201A),
    secondary = Color(0xFF4A635C), secondaryContainer = Color(0xFFCCE8DF),
    tertiary = Color(0xFF41627A), tertiaryContainer = Color(0xFFC6E7FF),
    background = Color(0xFFF7FAF9), surface = Color(0xFFF7FAF9),
    surfaceContainer = Color(0xFFEBF0EE), surfaceContainerHigh = Color(0xFFE4EBE8),
    error = Color(0xFFBA1A1A), errorContainer = Color(0xFFFFDAD6),
)

private val Dark = darkColorScheme(
    primary = TealLight, onPrimary = Color(0xFF00382D),
    primaryContainer = Color(0xFF005142), onPrimaryContainer = Color(0xFFB8F0E0),
    secondary = Color(0xFFB0CCC3), secondaryContainer = Color(0xFF334B45),
    tertiary = Color(0xFFA9CBE4), tertiaryContainer = Color(0xFF284A61),
    background = Color(0xFF0F1413), surface = Color(0xFF0F1413),
    surfaceContainer = Color(0xFF1B211F), surfaceContainerHigh = Color(0xFF252B29),
)

private fun ColorScheme.amoled() = copy(
    background = Color.Black, surface = Color.Black,
    surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF080A0A),
    surfaceContainer = Color(0xFF0E1110), surfaceContainerHigh = Color(0xFF151918),
    surfaceContainerHighest = Color(0xFF1C2120),
)

@Composable
fun PocketMedTheme(mode: ThemeMode, fontScale: Float, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.AMOLED -> true
    }
    val ctx = LocalContext.current
    val dynamic = Build.VERSION.SDK_INT >= 31
    var scheme = when {
        dynamic && dark -> dynamicDarkColorScheme(ctx)
        dynamic -> dynamicLightColorScheme(ctx)
        dark -> Dark
        else -> Light
    }
    if (mode == ThemeMode.AMOLED) scheme = scheme.amoled()
    val base = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(base.density, base.fontScale * fontScale)) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
