package com.movodesk.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Crisp 24x24 rounded vector icons for the Remote UI (zero emoji, zero extra APK bloat).
 */
object RemoteIcons {
    private fun strokeIcon(name: String, block: androidx.compose.ui.graphics.vector.ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(block).build()

    val Power: ImageVector by lazy {
        strokeIcon("Power") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 3f); lineTo(12f, 11f)
                moveTo(7.5f, 6.5f); arcTo(7f, 7f, 0f, true, false, 16.5f, 6.5f)
            }
        }
    }

    val InputSource: ImageVector by lazy {
        strokeIcon("InputSource") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 6f); lineTo(20f, 6f); lineTo(20f, 18f); lineTo(4f, 18f); close()
                moveTo(4f, 12f); lineTo(13f, 12f)
                moveTo(10f, 9f); lineTo(13f, 12f); lineTo(10f, 15f)
            }
        }
    }

    val Back: ImageVector by lazy {
        strokeIcon("Back") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 14f); lineTo(4f, 9f); lineTo(9f, 4f)
                moveTo(4f, 9f); lineTo(15f, 9f); quadTo(20f, 9f, 20f, 14f); lineTo(20f, 19f)
            }
        }
    }

    val Home: ImageVector by lazy {
        strokeIcon("Home") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3f, 11f); lineTo(12f, 4f); lineTo(21f, 11f)
                moveTo(6f, 10f); lineTo(6f, 20f); lineTo(18f, 20f); lineTo(18f, 10f)
            }
        }
    }

    val Menu: ImageVector by lazy {
        strokeIcon("Menu") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(4f, 7f); lineTo(20f, 7f)
                moveTo(4f, 12f); lineTo(20f, 12f)
                moveTo(4f, 17f); lineTo(20f, 17f)
            }
        }
    }

    val PlayPause: ImageVector by lazy {
        strokeIcon("PlayPause") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(5f, 6f); lineTo(13f, 12f); lineTo(5f, 18f); close()
                moveTo(15f, 6f); lineTo(17.5f, 6f); lineTo(17.5f, 18f); lineTo(15f, 18f); close()
                moveTo(19.5f, 6f); lineTo(22f, 6f); lineTo(22f, 18f); lineTo(19.5f, 18f); close()
            }
        }
    }

    val Prev: ImageVector by lazy {
        strokeIcon("Prev") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 6f); lineTo(8.2f, 6f); lineTo(8.2f, 18f); lineTo(6f, 18f); close()
                moveTo(18f, 6f); lineTo(9.5f, 12f); lineTo(18f, 18f); close()
            }
        }
    }

    val Next: ImageVector by lazy {
        strokeIcon("Next") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 6f); lineTo(14.5f, 12f); lineTo(6f, 18f); close()
                moveTo(15.8f, 6f); lineTo(18f, 6f); lineTo(18f, 18f); lineTo(15.8f, 18f); close()
            }
        }
    }

    val Rewind: ImageVector by lazy {
        strokeIcon("Rewind") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(11f, 6f); lineTo(4f, 12f); lineTo(11f, 18f); close()
                moveTo(19f, 6f); lineTo(12f, 12f); lineTo(19f, 18f); close()
            }
        }
    }

    val FastForward: ImageVector by lazy {
        strokeIcon("FastForward") {
            path(fill = SolidColor(Color.Black)) {
                moveTo(5f, 6f); lineTo(12f, 12f); lineTo(5f, 18f); close()
                moveTo(13f, 6f); lineTo(20f, 12f); lineTo(13f, 18f); close()
            }
        }
    }

    val VolumeOff: ImageVector by lazy {
        strokeIcon("VolumeOff") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 9f); lineTo(8f, 9f); lineTo(13f, 5f); lineTo(13f, 19f); lineTo(8f, 15f); lineTo(4f, 15f); close()
                moveTo(17f, 9f); lineTo(21f, 15f)
                moveTo(21f, 9f); lineTo(17f, 15f)
            }
        }
    }

    val Mic: ImageVector by lazy {
        strokeIcon("Mic") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 6f); quadTo(9f, 3f, 12f, 3f); quadTo(15f, 3f, 15f, 6f)
                lineTo(15f, 12f); quadTo(15f, 15f, 12f, 15f); quadTo(9f, 15f, 9f, 12f); close()
                moveTo(6f, 11f); arcTo(6f, 6f, 0f, false, false, 18f, 11f)
                moveTo(12f, 17f); lineTo(12f, 21f)
            }
        }
    }

    val ChevronUp: ImageVector by lazy {
        strokeIcon("ChevronUp") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.4f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6f, 15f); lineTo(12f, 9f); lineTo(18f, 15f)
            }
        }
    }

    val ChevronDown: ImageVector by lazy {
        strokeIcon("ChevronDown") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.4f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f)
            }
        }
    }

    val ChevronLeft: ImageVector by lazy {
        strokeIcon("ChevronLeft") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.4f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(15f, 6f); lineTo(9f, 12f); lineTo(15f, 18f)
            }
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeIcon("ChevronRight") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.4f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f)
            }
        }
    }

    val Backspace: ImageVector by lazy {
        strokeIcon("Backspace") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 6f); lineTo(20f, 6f); lineTo(20f, 18f); lineTo(9f, 18f); lineTo(4f, 12f); close()
                moveTo(12f, 9.5f); lineTo(16.5f, 14.5f)
                moveTo(16.5f, 9.5f); lineTo(12f, 14.5f)
            }
        }
    }

    val Clipboard: ImageVector by lazy {
        strokeIcon("Clipboard") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9f, 4f); lineTo(15f, 4f); lineTo(15f, 7f); lineTo(9f, 7f); close()
                moveTo(9f, 5.5f); lineTo(6f, 5.5f); lineTo(6f, 20f); lineTo(18f, 20f); lineTo(18f, 5.5f); lineTo(15f, 5.5f)
            }
        }
    }
}
