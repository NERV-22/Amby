package com.patrick.underlay.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Fixed black-and-gold theme (always dark, ignores wallpaper/dynamic colour). */
private val Gold = Color(0xFFC2A878)
private val GoldBright = Color(0xFFC2A878)
private val GoldSoft = Color(0xFFC2A878)
private val Cream = Color(0xFFEDE6D0)
private val CreamMuted = Color(0xFFCFC6AD)

private val AmbyColors = darkColorScheme(
    primary = Gold,
    onPrimary = Color(0xFF1A1400),
    primaryContainer = Color(0xFF4A3B00),
    onPrimaryContainer = GoldBright,
    secondary = GoldSoft,
    onSecondary = Color(0xFF1A1400),
    secondaryContainer = Color(0xFF3A3320),
    onSecondaryContainer = Color(0xFFF0E2B0),
    tertiary = Gold,
    onTertiary = Color(0xFF1A1400),
    background = Color(0xFF000000),
    onBackground = Cream,
    surface = Color(0xFF121212),
    onSurface = Cream,
    surfaceVariant = Color(0xFF1E1B14),
    onSurfaceVariant = CreamMuted,
    outline = Color(0xFF7A6E3F),
    error = Color(0xFFFFB4A9),
    onError = Color(0xFF000000),
)

@Composable
fun AmbyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AmbyColors, content = content)
}
