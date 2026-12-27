package com.movodesk.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Crisp 24x24 vector icons for the FPS & Console Gamepad (zero emojis).
 */
object GamepadIcons {
    private fun strokeIcon(name: String, draw: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = draw
            )
        }.build()

    val Crosshair: ImageVector by lazy {
        strokeIcon("Crosshair") {
            moveTo(12f, 5f); curveTo(15.9f, 5f, 19f, 8.1f, 19f, 12f)
            curveTo(19f, 15.9f, 15.9f, 19f, 12f, 19f)
            curveTo(8.1f, 19f, 5f, 15.9f, 5f, 12f)
            curveTo(5f, 8.1f, 8.1f, 5f, 12f, 5f)
            moveTo(12f, 2f); lineTo(12f, 7f)
            moveTo(12f, 17f); lineTo(12f, 22f)
            moveTo(2f, 12f); lineTo(7f, 12f)
            moveTo(17f, 12f); lineTo(22f, 12f)
        }
    }

    val Scope: ImageVector by lazy {
        strokeIcon("Scope") {
            moveTo(12f, 4f); curveTo(16.4f, 4f, 20f, 7.6f, 20f, 12f)
            curveTo(20f, 16.4f, 16.4f, 20f, 12f, 20f)
            curveTo(7.6f, 20f, 4f, 16.4f, 4f, 12f)
            curveTo(4f, 7.6f, 7.6f, 4f, 12f, 4f)
            moveTo(12f, 8f); curveTo(14.2f, 8f, 16f, 9.8f, 16f, 12f)
            curveTo(16f, 14.2f, 14.2f, 16f, 12f, 16f)
            curveTo(9.8f, 16f, 8f, 14.2f, 8f, 12f)
            curveTo(8f, 9.8f, 9.8f, 8f, 12f, 8f)
        }
    }

    val Reload: ImageVector by lazy {
        strokeIcon("Reload") {
            moveTo(20f, 12f); curveTo(20f, 16.4f, 16.4f, 20f, 12f, 20f)
            curveTo(7.6f, 20f, 4f, 16.4f, 4f, 12f)
            curveTo(4f, 7.6f, 7.6f, 4f, 12f, 4f)
            curveTo(14.6f, 4f, 16.9f, 5.2f, 18.4f, 7.1f)
            moveTo(19f, 3f); lineTo(19f, 7.5f); lineTo(14.5f, 7.5f)
        }
    }

    val Jump: ImageVector by lazy {
        strokeIcon("Jump") {
            moveTo(12f, 19f); lineTo(12f, 5f)
            moveTo(6f, 11f); lineTo(12f, 5f); lineTo(18f, 11f)
            moveTo(6f, 19f); lineTo(18f, 19f)
        }
    }

    val Crouch: ImageVector by lazy {
        strokeIcon("Crouch") {
            moveTo(12f, 5f); lineTo(12f, 17f)
            moveTo(6f, 11f); lineTo(12f, 17f); lineTo(18f, 11f)
            moveTo(6f, 20f); lineTo(18f, 20f)
        }
    }

    val Sprint: ImageVector by lazy {
        strokeIcon("Sprint") {
            moveTo(5f, 12f); lineTo(15f, 12f)
            moveTo(11f, 7f); lineTo(16f, 12f); lineTo(11f, 17f)
            moveTo(16f, 7f); lineTo(20f, 12f); lineTo(16f, 17f)
        }
    }

    val Interact: ImageVector by lazy {
        strokeIcon("Interact") {
            moveTo(9f, 11f); lineTo(9f, 6f); quadTo(9f, 4f, 11f, 4f); quadTo(13f, 4f, 13f, 6f); lineTo(13f, 11f)
            moveTo(6f, 11f); lineTo(18f, 11f); lineTo(18f, 18f); quadTo(18f, 20f, 16f, 20f); lineTo(8f, 20f); quadTo(6f, 20f, 6f, 18f); close()
        }
    }

    val Grenade: ImageVector by lazy {
        strokeIcon("Grenade") {
            moveTo(12f, 8f); curveTo(15.3f, 8f, 18f, 10.7f, 18f, 14f)
            curveTo(18f, 17.3f, 15.3f, 20f, 12f, 20f)
            curveTo(8.7f, 20f, 6f, 17.3f, 6f, 14f)
            curveTo(6f, 10.7f, 8.7f, 8f, 12f, 8f)
            moveTo(10f, 5f); lineTo(14f, 5f); lineTo(14f, 8f); lineTo(10f, 8f); close()
            moveTo(14f, 5f); lineTo(17f, 3f)
        }
    }

    val Pause: ImageVector by lazy {
        strokeIcon("Pause") {
            moveTo(9f, 5f); lineTo(9f, 19f)
            moveTo(15f, 5f); lineTo(15f, 19f)
        }
    }

    val Map: ImageVector by lazy {
        strokeIcon("Map") {
            moveTo(3f, 6f); lineTo(9f, 4f); lineTo(15f, 6f); lineTo(21f, 4f)
            lineTo(21f, 18f); lineTo(15f, 20f); lineTo(9f, 18f); lineTo(3f, 20f); close()
            moveTo(9f, 4f); lineTo(9f, 18f)
            moveTo(15f, 6f); lineTo(15f, 20f)
        }
    }

    val Sliders: ImageVector by lazy {
        strokeIcon("Sliders") {
            moveTo(4f, 7f); lineTo(20f, 7f)
            moveTo(4f, 12f); lineTo(20f, 12f)
            moveTo(4f, 17f); lineTo(20f, 17f)
            moveTo(9f, 5f); lineTo(9f, 9f)
            moveTo(15f, 10f); lineTo(15f, 14f)
            moveTo(10f, 15f); lineTo(10f, 19f)
        }
    }
}
