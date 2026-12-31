package com.example.carwithin.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF286FD0),
    onPrimary = Color.White,
    tertiary = Color(0xFF238293),
    secondaryContainer = Color(0xFFE6EFFE),
    onSecondaryContainer = Color(0xFF2057A7),
    primaryContainer = Color(0xFFE6F0FC),
    onPrimaryContainer = Color(0xFF134577),
    background = Color(0xFFF4F6FA),
    surface = Color.White,
    surfaceVariant = Color(0xFFF0F3F8),
    onSurface = Color(0xFF18181B),
    onSurfaceVariant = Color(0xFF616168),
    outlineVariant = Color(0xFFE2E2E8),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF8EC5FF),
    onPrimary = Color(0xFF052F60),
    tertiary = Color(0xFF79D4DD),
    secondaryContainer = Color(0xFF203958),
    onSecondaryContainer = Color(0xFFB6D5FF),
    primaryContainer = Color(0xFF163453),
    onPrimaryContainer = Color(0xFFD3E8FF),
    background = Color(0xFF101218),
    surface = Color(0xFF1B1E27),
    surfaceVariant = Color(0xFF262B36),
    onSurface = Color(0xFFF1F3FA),
    onSurfaceVariant = Color(0xFFBAC2D4),
    outlineVariant = Color(0xFF303745),
)

@Composable
fun CarWithinTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        typography = Typography,
        content = content,
    )
}
