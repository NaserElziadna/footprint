package io.github.naserelziadna.footprint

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
import io.github.naserelziadna.footprint.core.CheckStatus

private val light = lightColorScheme(
    primary = Color(0xFF3B5BDB), onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE3FF), onPrimaryContainer = Color(0xFF0B1F66),
    secondaryContainer = Color(0xFFE1E5F7), onSecondaryContainer = Color(0xFF1B2340),
    background = Color(0xFFFBFBFD), surface = Color(0xFFFBFBFD),
)
private val dark = darkColorScheme(
    primary = Color(0xFFAEBDFF), onPrimary = Color(0xFF14276F),
    primaryContainer = Color(0xFF2C41A0), onPrimaryContainer = Color(0xFFDDE3FF),
    secondaryContainer = Color(0xFF343B57), onSecondaryContainer = Color(0xFFE1E5F7),
    background = Color(0xFF121318), surface = Color(0xFF121318),
)

@Composable
fun FootprintTheme(content: @Composable () -> Unit) {
    val isDark = isSystemInDarkTheme()
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            LocalContext.current.let { if (isDark) dynamicDarkColorScheme(it) else dynamicLightColorScheme(it) }
        isDark -> dark
        else -> light
    }
    MaterialTheme(colorScheme = colors, content = content)
}

/** Text colour for a verdict, readable on the current theme's surfaces. */
@Composable
fun statusColor(status: CheckStatus): Color {
    val isDark = isSystemInDarkTheme()
    return when (status) {
        CheckStatus.Found -> if (isDark) Color(0xFF69DB7C) else Color(0xFF23753A)
        CheckStatus.Unknown -> if (isDark) Color(0xFFFFC078) else Color(0xFF9A5200)
        CheckStatus.Error -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

val CheckStatus.label: String
    get() = when (this) {
        CheckStatus.Found -> "Found"
        CheckStatus.Unknown -> "Unclear"
        CheckStatus.NotFound -> "Not found"
        CheckStatus.Invalid -> "Not valid here"
        CheckStatus.Error -> "Error"
    }
