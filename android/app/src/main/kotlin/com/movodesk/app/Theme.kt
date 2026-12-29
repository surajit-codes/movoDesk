package com.movodesk.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Glassmorphism #07BEB8 palette
val MovoGlassPrimary = Color(0xFF07BEB8)
val MovoGlassActive = Color(0xFF3DCCC7)
val MovoGlassSecondary = Color(0xFF68D8D6)
val MovoGlassBorder = Color(0xFF9CEAEF)
val MovoGlassCrisp = Color(0xFFC4FFF9)
val MovoGlassBase = Color(0xFF071314)
val MovoGlassSurface = Color(0xCC0D1F21) // translucent glass panel
val MovoGlassVariant = Color(0xB8132B2E)
val MovoDanger = Color(0xFFEF4444)

// Dynamic semantic aliases backed by the active MaterialTheme.colorScheme
val MovoBg: Color
    @Composable get() = MaterialTheme.colorScheme.background
val MovoPrimary: Color
    @Composable get() = MaterialTheme.colorScheme.primary
val MovoSecondary: Color
    @Composable get() = MaterialTheme.colorScheme.secondary
val MovoMuted: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val MovoText: Color
    @Composable get() = MaterialTheme.colorScheme.onBackground
val MovoSurface: Color
    @Composable get() = MaterialTheme.colorScheme.surface
val MovoSurfaceVariant: Color
    @Composable get() = MaterialTheme.colorScheme.surfaceVariant

val AvailableThemes = listOf("Glass Teal", "Glass Light", "Obsidian", "Coral Slate", "Volt Dark", "Paper Volt")

private val GlassTealColors = darkColorScheme(
    primary = MovoGlassPrimary,
    onPrimary = MovoGlassBase,
    primaryContainer = Color(0xFF0F3538),
    onPrimaryContainer = MovoGlassCrisp,
    secondary = MovoGlassSecondary,
    onSecondary = MovoGlassBase,
    background = MovoGlassBase,
    onBackground = MovoGlassCrisp,
    surface = MovoGlassSurface,
    onSurface = MovoGlassCrisp,
    surfaceVariant = MovoGlassVariant,
    onSurfaceVariant = MovoGlassBorder,
    outline = MovoGlassBorder.copy(alpha = 0.28f),
    error = MovoDanger,
    errorContainer = Color(0xFF3B1317),
    onErrorContainer = Color(0xFFFECACA)
)

private val GlassLightColors = lightColorScheme(
    primary = MovoGlassPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC4FFF9),
    onPrimaryContainer = MovoGlassBase,
    secondary = Color(0xFF0B8A86),
    onSecondary = Color.White,
    background = Color(0xFFEDFAF9),
    onBackground = MovoGlassBase,
    surface = Color(0xE8FFFFFF),
    onSurface = MovoGlassBase,
    surfaceVariant = Color(0xFFD7F3F2),
    onSurfaceVariant = Color(0xFF2B5658),
    outline = Color(0xFF68D8D6)
)

private val ObsidianColors = darkColorScheme(
    primary = MovoGlassActive,
    onPrimary = Color(0xFF0B0E11),
    primaryContainer = Color(0xFF1A282B),
    onPrimaryContainer = MovoGlassCrisp,
    secondary = MovoGlassSecondary,
    onSecondary = Color(0xFF0B0E11),
    background = Color(0xFF090B0E),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xCC12171D),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xB81C242D),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0x409CEAEF),
    error = MovoDanger
)

private val CoralSlateColors = darkColorScheme(
    primary = Color(0xFFFFA69E),
    onPrimary = Color(0xFF23262E),
    primaryContainer = Color(0xFF4A3538),
    onPrimaryContainer = Color(0xFFFAF3DD),
    secondary = Color(0xFFB8F2E6),
    onSecondary = Color(0xFF1F2A28),
    background = Color(0xFF23262E),
    onBackground = Color(0xFFFAF3DD),
    surface = Color(0xCC2E323C),
    onSurface = Color(0xFFFAF3DD),
    surfaceVariant = Color(0xB83C414E),
    onSurfaceVariant = Color(0xFFAED9E0),
    outline = Color(0x66AED9E0),
    error = MovoDanger
)

private val VoltDarkColors = darkColorScheme(
    primary = Color(0xFFBFFF00),
    onPrimary = Color(0xFF050505),
    primaryContainer = Color(0xFF233000),
    onPrimaryContainer = Color(0xFFE9FF99),
    secondary = Color(0xFF9EE600),
    onSecondary = Color(0xFF050505),
    background = Color(0xFF050505),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF111113),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF1B1B1F),
    onSurfaceVariant = Color(0xFFA1A1AA),
    outline = Color(0x33FFFFFF),
    error = MovoDanger
)

private val PaperVoltColors = lightColorScheme(
    primary = Color(0xFF4D7C0F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE5F2C9),
    onPrimaryContainer = Color(0xFF1A2E05),
    secondary = Color(0xFF65A30D),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF6F7F4),
    onBackground = Color(0xFF0A0A0B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0A0A0B),
    surfaceVariant = Color(0xFFE9EBE5),
    onSurfaceVariant = Color(0xFF52525B),
    outline = Color(0x280A0A0B),
    error = MovoDanger
)

@Composable
fun MovoDeskTheme(
    themeName: String = "Volt Dark",
    content: @Composable () -> Unit
) {
    val scheme = when (themeName) {
        "Glass Light" -> GlassLightColors
        "Obsidian" -> ObsidianColors
        "Glass Teal" -> GlassTealColors
        "Coral Slate" -> CoralSlateColors
        "Paper Volt" -> PaperVoltColors
        else -> VoltDarkColors
    }
    MaterialTheme(
        colorScheme = scheme,
        content = content
    )
}
