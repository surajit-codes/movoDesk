package com.movodesk.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Crisp, bold, modern 24x24 duotone-style vector icons for MovoDesk bottom navigation.
 */
object NavIcons {
    private fun icon(
        name: String,
        fillAlpha: Float = 0.14f,
        block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit
    ): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = SolidColor(Color.Black.copy(alpha = fillAlpha)),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = block
            )
        }.build()

    // Modern rounded D-Pad remote ring
    val Remote: ImageVector by lazy {
        icon("Remote", 0.15f) {
            moveTo(12f, 21f); arcTo(9f, 9f, 0f, true, false, 12f, 3f); arcTo(9f, 9f, 0f, true, false, 12f, 21f)
            moveTo(12f, 15f); arcTo(3f, 3f, 0f, true, false, 12f, 9f); arcTo(3f, 3f, 0f, true, false, 12f, 15f)
            moveTo(12f, 5.5f); lineTo(12f, 7f)
            moveTo(12f, 17f); lineTo(12f, 18.5f)
            moveTo(5.5f, 12f); lineTo(7f, 12f)
            moveTo(17f, 12f); lineTo(18.5f, 12f)
        }
    }

    // Modern duotone trackpad with split bottom buttons
    val Trackpad: ImageVector by lazy {
        icon("Trackpad", 0.15f) {
            moveTo(5f, 4f); lineTo(19f, 4f); quadTo(21.5f, 4f, 21.5f, 6.5f)
            lineTo(21.5f, 17.5f); quadTo(21.5f, 20f, 19f, 20f); lineTo(5f, 20f)
            quadTo(2.5f, 20f, 2.5f, 17.5f); lineTo(2.5f, 6.5f); quadTo(2.5f, 4f, 5f, 4f); close()
            moveTo(2.5f, 14.2f); lineTo(21.5f, 14.2f)
            moveTo(12f, 14.2f); lineTo(12f, 20f)
        }
    }

    // Bold magic air-mouse pointer with live signal wave
    val AirMouse: ImageVector by lazy {
        icon("AirMouse", 0.2f) {
            moveTo(5f, 4f); lineTo(12.2f, 20f); lineTo(14.8f, 13.8f); lineTo(21f, 11.2f); close()
            moveTo(15.5f, 3.8f); quadTo(19f, 4.3f, 20.2f, 8f)
        }
    }

    // Clean modern keyboard with keycap pills
    val Keyboard: ImageVector by lazy {
        icon("Keyboard", 0.14f) {
            moveTo(4.5f, 5.5f); lineTo(19.5f, 5.5f); quadTo(22f, 5.5f, 22f, 8f)
            lineTo(22f, 16f); quadTo(22f, 18.5f, 19.5f, 18.5f); lineTo(4.5f, 18.5f)
            quadTo(2f, 18.5f, 2f, 16f); lineTo(2f, 8f); quadTo(2f, 5.5f, 4.5f, 5.5f); close()
            moveTo(6.2f, 10f); lineTo(6.8f, 10f)
            moveTo(10.2f, 10f); lineTo(10.8f, 10f)
            moveTo(14.2f, 10f); lineTo(14.8f, 10f)
            moveTo(17.8f, 10f); lineTo(18.2f, 10f)
            moveTo(7f, 14.2f); lineTo(17f, 14.2f)
        }
    }

    // Bold ergonomic gamepad silhouette
    val Gamepad: ImageVector by lazy {
        icon("Gamepad", 0.18f) {
            moveTo(6.5f, 6.8f); lineTo(17.5f, 6.8f); quadTo(21.5f, 6.8f, 21.5f, 11.5f)
            lineTo(20.5f, 16.5f); quadTo(19.8f, 19f, 17.5f, 18f); lineTo(14.8f, 15.6f)
            lineTo(9.2f, 15.6f); lineTo(6.5f, 18f); quadTo(4.2f, 19f, 3.5f, 16.5f)
            lineTo(2.5f, 11.5f); quadTo(2.5f, 6.8f, 6.5f, 6.8f); close()
            moveTo(6.2f, 11.2f); lineTo(9.6f, 11.2f)
            moveTo(7.9f, 9.5f); lineTo(7.9f, 12.9f)
            moveTo(15.6f, 10.4f); lineTo(15.7f, 10.4f)
            moveTo(17.6f, 12.2f); lineTo(17.7f, 12.2f)
        }
    }

    // Crisp duotone gear settings icon
    val Settings: ImageVector by lazy {
        icon("Settings", 0.16f) {
            moveTo(12f, 15.2f); arcTo(3.2f, 3.2f, 0f, true, false, 12f, 8.8f); arcTo(3.2f, 3.2f, 0f, true, false, 12f, 15.2f)
            moveTo(12f, 2.5f); lineTo(14.3f, 5.2f); lineTo(17.8f, 5.2f); lineTo(19f, 8.7f)
            lineTo(21.5f, 12f); lineTo(19f, 15.3f); lineTo(17.8f, 18.8f); lineTo(14.3f, 18.8f)
            lineTo(12f, 21.5f); lineTo(9.7f, 18.8f); lineTo(6.2f, 18.8f); lineTo(5f, 15.3f)
            lineTo(2.5f, 12f); lineTo(5f, 8.7f); lineTo(6.2f, 5.2f); lineTo(9.7f, 5.2f); close()
        }
    }
}
