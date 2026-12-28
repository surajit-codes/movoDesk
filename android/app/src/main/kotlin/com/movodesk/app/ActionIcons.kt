package com.movodesk.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Crisp 24x24 Lucide-style vector icons for Settings action cards & hero buttons
 * (zero extra APK bloat).
 */
object ActionIcons {
    private fun strokeIcon(name: String, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = block
            )
        }.build()

    val QrScan: ImageVector by lazy {
        strokeIcon("QrScan") {
            moveTo(3f, 7f); lineTo(3f, 5f); quadTo(3f, 3f, 5f, 3f); lineTo(7f, 3f)
            moveTo(17f, 3f); lineTo(19f, 3f); quadTo(21f, 3f, 21f, 5f); lineTo(21f, 7f)
            moveTo(21f, 17f); lineTo(21f, 19f); quadTo(21f, 21f, 19f, 21f); lineTo(17f, 21f)
            moveTo(7f, 21f); lineTo(5f, 21f); quadTo(3f, 21f, 3f, 19f); lineTo(3f, 17f)
            moveTo(7f, 12f); lineTo(17f, 12f)
        }
    }

    val Reconnect: ImageVector by lazy {
        strokeIcon("Reconnect") {
            moveTo(21f, 12f); arcTo(9f, 9f, 0f, false, false, 6f, 5.3f); lineTo(3f, 8f)
            moveTo(3f, 3f); lineTo(3f, 8f); lineTo(8f, 8f)
            moveTo(3f, 12f); arcTo(9f, 9f, 0f, false, false, 18f, 18.7f); lineTo(21f, 16f)
            moveTo(16f, 16f); lineTo(21f, 16f); lineTo(21f, 21f)
        }
    }

    val Media: ImageVector by lazy {
        strokeIcon("Media") {
            moveTo(5f, 3f); lineTo(19f, 3f); quadTo(21f, 3f, 21f, 5f); lineTo(21f, 19f)
            quadTo(21f, 21f, 19f, 21f); lineTo(5f, 21f); quadTo(3f, 21f, 3f, 19f)
            lineTo(3f, 5f); quadTo(3f, 3f, 5f, 3f); close()
            moveTo(8.5f, 10f); arcTo(1.5f, 1.5f, 0f, true, false, 8.5f, 7f)
            arcTo(1.5f, 1.5f, 0f, true, false, 8.5f, 10f)
            moveTo(21f, 15f); lineTo(16f, 10f); lineTo(5f, 21f)
        }
    }

    val Folder: ImageVector by lazy {
        strokeIcon("Folder") {
            moveTo(22f, 19f); quadTo(22f, 21f, 20f, 21f); lineTo(4f, 21f)
            quadTo(2f, 21f, 2f, 19f); lineTo(2f, 5f); quadTo(2f, 3f, 4f, 3f)
            lineTo(9f, 3f); lineTo(11f, 6f); lineTo(20f, 6f); quadTo(22f, 6f, 22f, 8f); close()
        }
    }

    val PcMirror: ImageVector by lazy {
        strokeIcon("PcMirror") {
            moveTo(4f, 3f); lineTo(20f, 3f); quadTo(22f, 3f, 22f, 5f); lineTo(22f, 15f)
            quadTo(22f, 17f, 20f, 17f); lineTo(4f, 17f); quadTo(2f, 17f, 2f, 15f)
            lineTo(2f, 5f); quadTo(2f, 3f, 4f, 3f); close()
            moveTo(8f, 21f); lineTo(16f, 21f)
            moveTo(12f, 17f); lineTo(12f, 21f)
        }
    }

    val PhoneMirror: ImageVector by lazy {
        strokeIcon("PhoneMirror") {
            moveTo(7f, 2f); lineTo(17f, 2f); quadTo(19f, 2f, 19f, 4f); lineTo(19f, 20f)
            quadTo(19f, 22f, 17f, 22f); lineTo(7f, 22f); quadTo(5f, 22f, 5f, 20f)
            lineTo(5f, 4f); quadTo(5f, 2f, 7f, 2f); close()
            moveTo(12f, 18f); lineTo(12.01f, 18f)
        }
    }

    val Mic: ImageVector by lazy {
        strokeIcon("Mic") {
            moveTo(12f, 2f); quadTo(15f, 2f, 15f, 5f); lineTo(15f, 11f)
            quadTo(15f, 14f, 12f, 14f); quadTo(9f, 14f, 9f, 11f)
            lineTo(9f, 5f); quadTo(9f, 2f, 12f, 2f); close()
            moveTo(19f, 10f); lineTo(19f, 12f); arcTo(7f, 7f, 0f, false, true, 5f, 12f); lineTo(5f, 10f)
            moveTo(12f, 19f); lineTo(12f, 22f)
            moveTo(8f, 22f); lineTo(16f, 22f)
        }
    }

    val Clipboard: ImageVector by lazy {
        strokeIcon("Clipboard") {
            moveTo(16f, 4f); lineTo(18f, 4f); quadTo(20f, 4f, 20f, 6f); lineTo(20f, 20f)
            quadTo(20f, 22f, 18f, 22f); lineTo(6f, 22f); quadTo(4f, 22f, 4f, 20f)
            lineTo(4f, 6f); quadTo(4f, 4f, 6f, 4f); lineTo(8f, 4f)
            moveTo(9f, 2f); lineTo(15f, 2f); lineTo(15f, 6f); lineTo(9f, 6f); close()
        }
    }

    val CursorSystem: ImageVector by lazy {
        strokeIcon("CursorSystem") {
            moveTo(6f, 3f); lineTo(6f, 19f); lineTo(10.5f, 14.8f); lineTo(16.5f, 14.8f); close()
        }
    }

    val CursorAero: ImageVector by lazy {
        strokeIcon("CursorAero") {
            moveTo(5f, 3f); lineTo(19f, 11f); lineTo(12f, 13f); lineTo(10f, 20f); close()
        }
    }

    val CursorCrosshair: ImageVector by lazy {
        strokeIcon("CursorCrosshair") {
            moveTo(12f, 19f); arcTo(7f, 7f, 0f, true, false, 12f, 5f); arcTo(7f, 7f, 0f, true, false, 12f, 19f)
            moveTo(12f, 2f); lineTo(12f, 6f)
            moveTo(12f, 18f); lineTo(12f, 22f)
            moveTo(2f, 12f); lineTo(6f, 12f)
            moveTo(18f, 12f); lineTo(22f, 12f)
        }
    }

    val CursorDot: ImageVector by lazy {
        strokeIcon("CursorDot") {
            moveTo(12f, 17f); arcTo(5f, 5f, 0f, true, false, 12f, 7f); arcTo(5f, 5f, 0f, true, false, 12f, 17f)
            moveTo(12f, 12.2f); arcTo(0.8f, 0.8f, 0f, true, false, 12f, 11.4f)
        }
    }

    val Shield: ImageVector by lazy {
        strokeIcon("Shield") {
            moveTo(12f, 22f); quadTo(20f, 18f, 20f, 12f); lineTo(20f, 5f)
            lineTo(12f, 2f); lineTo(4f, 5f); lineTo(4f, 12f); quadTo(4f, 18f, 12f, 22f); close()
        }
    }

    val Disconnect: ImageVector by lazy {
        strokeIcon("Disconnect") {
            moveTo(18.36f, 6.64f); arcTo(9f, 9f, 0f, true, true, 5.64f, 6.64f)
            moveTo(12f, 2f); lineTo(12f, 12f)
        }
    }
}
