package io.github.naserelziadna.footprint

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import io.github.naserelziadna.footprint.core.CheckStatus

private val light = lightColorScheme(
    primary = Color(0xFF4A3AFF), onPrimary = Color.White,
    primaryContainer = Color(0xFFE4E1FF), onPrimaryContainer = Color(0xFF170A8C),
    secondary = Color(0xFF5A5B78), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6E5F8), onSecondaryContainer = Color(0xFF22223D),
    background = Color(0xFFF7F7FC), onBackground = Color(0xFF16161F),
    surface = Color(0xFFF7F7FC), onSurface = Color(0xFF16161F),
    surfaceVariant = Color(0xFFE6E6F0), onSurfaceVariant = Color(0xFF565768),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color(0xFFEFEFF7),
    surfaceContainerHigh = Color(0xFFE9E9F3), surfaceContainerHighest = Color(0xFFE2E2EE),
    outline = Color(0xFF85869A), outlineVariant = Color(0xFFD5D5E2),
)
private val dark = darkColorScheme(
    primary = Color(0xFFABA5FF), onPrimary = Color(0xFF1C0F85),
    primaryContainer = Color(0xFF3528B8), onPrimaryContainer = Color(0xFFE4E1FF),
    secondary = Color(0xFFC3C3DE), onSecondary = Color(0xFF2B2C44),
    secondaryContainer = Color(0xFF34355A), onSecondaryContainer = Color(0xFFE4E3FA),
    background = Color(0xFF0E0E16), onBackground = Color(0xFFE7E7F1),
    surface = Color(0xFF0E0E16), onSurface = Color(0xFFE7E7F1),
    surfaceVariant = Color(0xFF2A2A38), onSurfaceVariant = Color(0xFFA9AABF),
    surfaceContainerLowest = Color(0xFF09090F), surfaceContainerLow = Color(0xFF181823), surfaceContainer = Color(0xFF15151F),
    surfaceContainerHigh = Color(0xFF21212E), surfaceContainerHighest = Color(0xFF2B2B3A),
    outline = Color(0xFF777890), outlineVariant = Color(0xFF33334A),
)

@Composable
fun FootprintTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)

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
