package com.zager.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.zager.app.data.AccentPreset

@Composable
fun ZagerTheme(
    darkTheme: Boolean = true,
    accentPreset: AccentPreset = AccentPreset.CYAN,
    content: @Composable () -> Unit
) {
    val accent = Color(accentPreset.colorHex)

    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = accent,
            onPrimary = Color(0xFF071014),
            primaryContainer = accent.copy(alpha = 0.16f),
            onPrimaryContainer = accent,
            secondary = accent.copy(alpha = 0.85f),
            onSecondary = Color(0xFF071014),
            background = Color(0xFF0B0D10),
            onBackground = Color(0xFFF3F5F8),
            surface = Color(0xFF12161C),
            onSurface = Color(0xFFF3F5F8),
            surfaceVariant = Color(0xFF1A2029),
            onSurfaceVariant = Color(0xFF94A0B2),
            outline = Color(0xFF262E3B),
            error = Color(0xFFF87171),
            onError = Color(0xFF1F0909)
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = Color(0xFF071014),
            primaryContainer = accent.copy(alpha = 0.18f),
            onPrimaryContainer = Color(0xFF0F172A),
            secondary = accent,
            onSecondary = Color(0xFF071014),
            background = Color(0xFFF7F8FA),
            onBackground = Color(0xFF0F172A),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF0F172A),
            surfaceVariant = Color(0xFFEDF1F5),
            onSurfaceVariant = Color(0xFF526072),
            outline = Color(0xFFD7DFE9),
            error = Color(0xFFDC2626),
            onError = Color.White
        )
    }

    MaterialTheme(colorScheme = colorScheme, content = content)
}
