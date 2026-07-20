package com.smartcodex.watch.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material.Colors
import androidx.wear.compose.material.MaterialTheme

val CodexGreen = Color(0xFF4ADE80)
val SurfaceDark = Color(0xFF1C1C22)
val SurfaceDarker = Color(0xFF121216)
val TextSecondary = Color(0xFF9CA3AF)

private val WatchColors = Colors(
    primary = CodexGreen,
    primaryVariant = Color(0xFF22C55E),
    secondary = Color(0xFF60A5FA),
    background = Color.Black,
    surface = SurfaceDark,
    onPrimary = Color.Black,
    onSecondary = Color.Black,
    onBackground = Color(0xFFE5E7EB),
    onSurface = Color(0xFFE5E7EB),
    onSurfaceVariant = TextSecondary,
    error = Color(0xFFF87171),
)

@Composable
fun CodexTheme(content: @Composable () -> Unit) {
    MaterialTheme(colors = WatchColors, content = content)
}

fun relativeTime(epochSeconds: Long): String {
    if (epochSeconds <= 0) return ""
    val delta = System.currentTimeMillis() / 1000 - epochSeconds
    return when {
        delta < 60 -> "just now"
        delta < 3600 -> "${delta / 60} min ago"
        delta < 86400 -> "${delta / 3600} h ago"
        delta < 86400 * 30 -> "${delta / 86400} d ago"
        else -> "${delta / (86400 * 30)} mo ago"
    }
}
