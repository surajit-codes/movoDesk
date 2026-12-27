package com.movodesk.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColors = darkColorScheme(
    primary = Color(0xFF93C5FD),
    primaryContainer = Color(0xFF1E3A8A),
    surface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFF1E293B)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF1D4ED8),
    primaryContainer = Color(0xFFDBEAFE),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFF1F5F9)
)

@Composable
fun MovoDeskTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
