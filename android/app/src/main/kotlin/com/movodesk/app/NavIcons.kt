package com.movodesk.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Crisp 24x24 vector icons for MovoDesk bottom navigation (zero extra APK bloat).
 */
object NavIcons {
    val Remote: ImageVector by lazy {
        ImageVector.Builder("Remote", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(7f, 3f); lineTo(17f, 3f); quadTo(19f, 3f, 19f, 5f)
                lineTo(19f, 19f); quadTo(19f, 21f, 17f, 21f); lineTo(7f, 21f)
                quadTo(5f, 21f, 5f, 19f); lineTo(5f, 5f); quadTo(5f, 3f, 7f, 3f); close()
                moveTo(12f, 8f); lineTo(12f, 12f)
                moveTo(10f, 10f); lineTo(14f, 10f)
                moveTo(9f, 16f); lineTo(15f, 16f)
            }
        }.build()
    }

    val Trackpad: ImageVector by lazy {
        ImageVector.Builder("Trackpad", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 5f); lineTo(20f, 5f); quadTo(21f, 5f, 21f, 6f)
                lineTo(21f, 18f); quadTo(21f, 19f, 20f, 19f); lineTo(4f, 19f)
                quadTo(3f, 19f, 3f, 18f); lineTo(3f, 6f); quadTo(3f, 5f, 4f, 5f); close()
                moveTo(3f, 14f); lineTo(21f, 14f)
                moveTo(12f, 14f); lineTo(12f, 19f)
            }
        }.build()
    }

    val AirMouse: ImageVector by lazy {
        ImageVector.Builder("AirMouse", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6f, 9f); quadTo(12f, 3f, 18f, 9f)
                moveTo(8.5f, 11.5f); quadTo(12f, 8f, 15.5f, 11.5f)
                moveTo(12f, 12f); lineTo(17f, 20f); lineTo(12.5f, 18f); lineTo(9f, 21f); close()
            }
        }.build()
    }

    val Keyboard: ImageVector by lazy {
        ImageVector.Builder("Keyboard", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3f, 7f); lineTo(21f, 7f); lineTo(21f, 17f); lineTo(3f, 17f); close()
                moveTo(6f, 10f); lineTo(7f, 10f)
                moveTo(10f, 10f); lineTo(11f, 10f)
                moveTo(14f, 10f); lineTo(15f, 10f)
                moveTo(17f, 10f); lineTo(18f, 10f)
                moveTo(7f, 14f); lineTo(17f, 14f)
            }
        }.build()
    }

    val Gamepad: ImageVector by lazy {
        ImageVector.Builder("Gamepad", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6f, 7f); lineTo(18f, 7f); quadTo(21f, 7f, 21f, 11f)
                lineTo(21f, 15f); quadTo(21f, 18f, 18f, 18f); lineTo(16f, 18f)
                lineTo(14f, 15f); lineTo(10f, 15f); lineTo(8f, 18f); lineTo(6f, 18f)
                quadTo(3f, 18f, 3f, 15f); lineTo(3f, 11f); quadTo(3f, 7f, 6f, 7f); close()
                moveTo(7f, 11f); lineTo(9f, 11f)
                moveTo(8f, 10f); lineTo(8f, 12f)
                moveTo(16f, 11f); lineTo(16.1f, 11f)
            }
        }.build()
    }

    val Settings: ImageVector by lazy {
        ImageVector.Builder("Settings", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 7f); lineTo(20f, 7f)
                moveTo(4f, 12f); lineTo(20f, 12f)
                moveTo(4f, 17f); lineTo(20f, 17f)
                moveTo(9f, 5f); lineTo(9f, 9f)
                moveTo(15f, 10f); lineTo(15f, 14f)
                moveTo(10f, 15f); lineTo(10f, 19f)
            }
        }.build()
    }
}
