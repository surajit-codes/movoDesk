package com.movodesk.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.unit.dp

/**
 * Modern Solar / Phosphor-inspired rounded **duotone** vector icons.
 * Every icon combines a soft tinted secondary fill with crisp rounded strokes
 * so buttons, settings rows, and tabs look rich and tactile on OLED & Light themes.
 */
object ActionIcons {
    private fun duotoneIcon(
        name: String,
        fillBlock: (PathBuilder.() -> Unit)? = null,
        strokeWidth: Float = 2.1f,
        strokeBlock: PathBuilder.() -> Unit
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        if (fillBlock != null) {
            addPath(
                pathData = PathBuilder().apply(fillBlock).nodes,
                fill = SolidColor(Color.Black),
                fillAlpha = 0.26f,
                pathFillType = PathFillType.NonZero
            )
        }
        addPath(
            pathData = PathBuilder().apply(strokeBlock).nodes,
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        )
    }.build()

    private fun solidBadgeIcon(
        name: String,
        bgBlock: PathBuilder.() -> Unit,
        fgBlock: PathBuilder.() -> Unit,
        fgStroke: Float = 2.1f
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        addPath(
            pathData = PathBuilder().apply(bgBlock).nodes,
            fill = SolidColor(Color.Black),
            fillAlpha = 0.28f
        )
        addPath(
            pathData = PathBuilder().apply(fgBlock).nodes,
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = fgStroke,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        )
    }.build()

    val QrScan: ImageVector by lazy {
        duotoneIcon(
            "QrScan",
            fillBlock = { moveTo(5f, 5f); lineTo(19f, 5f); lineTo(19f, 19f); lineTo(5f, 19f); close() },
            strokeBlock = {
                moveTo(3f, 8f); lineTo(3f, 5f); quadTo(3f, 3f, 5f, 3f); lineTo(8f, 3f)
                moveTo(16f, 3f); lineTo(19f, 3f); quadTo(21f, 3f, 21f, 5f); lineTo(21f, 8f)
                moveTo(21f, 16f); lineTo(21f, 19f); quadTo(21f, 21f, 19f, 21f); lineTo(16f, 21f)
                moveTo(8f, 21f); lineTo(5f, 21f); quadTo(3f, 21f, 3f, 19f); lineTo(3f, 16f)
                moveTo(7f, 12f); lineTo(17f, 12f)
            }
        )
    }

    val Reconnect: ImageVector by lazy {
        duotoneIcon(
            "Reconnect",
            fillBlock = { moveTo(12f, 20f); arcTo(8f, 8f, 0f, true, false, 12f, 4f); arcTo(8f, 8f, 0f, true, false, 12f, 20f) },
            strokeBlock = {
                moveTo(20f, 12f); arcTo(8f, 8f, 0f, true, true, 17.5f, 6.2f)
                moveTo(18f, 3f); lineTo(18f, 7f); lineTo(14f, 7f)
            }
        )
    }

    val Camera: ImageVector by lazy {
        duotoneIcon(
            "Camera",
            fillBlock = { moveTo(2f, 8f); quadTo(2f, 6f, 4f, 6f); lineTo(13f, 6f); quadTo(15f, 6f, 15f, 8f); lineTo(15f, 16f); quadTo(15f, 18f, 13f, 18f); lineTo(4f, 18f); quadTo(2f, 18f, 2f, 16f); close() },
            strokeBlock = {
                moveTo(4f, 6f); lineTo(13f, 6f); quadTo(15f, 6f, 15f, 8f); lineTo(15f, 16f); quadTo(15f, 18f, 13f, 18f); lineTo(4f, 18f); quadTo(2f, 18f, 2f, 16f); lineTo(2f, 8f); quadTo(2f, 6f, 4f, 6f); close()
                moveTo(15f, 10.5f); lineTo(21.5f, 7f); lineTo(21.5f, 17f); lineTo(15f, 13.5f)
            }
        )
    }

    val Media: ImageVector by lazy {
        duotoneIcon(
            "Media",
            fillBlock = { moveTo(3f, 6f); quadTo(3f, 4f, 5f, 4f); lineTo(19f, 4f); quadTo(21f, 4f, 21f, 6f); lineTo(21f, 18f); quadTo(21f, 20f, 19f, 20f); lineTo(5f, 20f); quadTo(3f, 20f, 3f, 18f); close() },
            strokeBlock = {
                moveTo(5f, 4f); lineTo(19f, 4f); quadTo(21f, 4f, 21f, 6f); lineTo(21f, 18f); quadTo(21f, 20f, 19f, 20f); lineTo(5f, 20f); quadTo(3f, 20f, 3f, 18f); lineTo(3f, 6f); quadTo(3f, 4f, 5f, 4f); close()
                moveTo(3f, 16f); lineTo(8f, 11f); lineTo(13f, 16f); lineTo(16f, 13f); lineTo(21f, 18f)
                moveTo(9f, 9f); arcTo(1.5f, 1.5f, 0f, true, false, 6f, 9f); arcTo(1.5f, 1.5f, 0f, true, false, 9f, 9f)
            }
        )
    }

    val Folder: ImageVector by lazy {
        duotoneIcon(
            "Folder",
            fillBlock = { moveTo(3f, 7f); quadTo(3f, 5f, 5f, 5f); lineTo(9f, 5f); lineTo(11f, 7f); lineTo(19f, 7f); quadTo(21f, 7f, 21f, 9f); lineTo(21f, 18f); quadTo(21f, 20f, 19f, 20f); lineTo(5f, 20f); quadTo(3f, 20f, 3f, 18f); close() },
            strokeBlock = {
                moveTo(3f, 7f); quadTo(3f, 5f, 5f, 5f); lineTo(9f, 5f); lineTo(11f, 7.5f); lineTo(19f, 7.5f); quadTo(21f, 7.5f, 21f, 9.5f); lineTo(21f, 18f); quadTo(21f, 20f, 19f, 20f); lineTo(5f, 20f); quadTo(3f, 20f, 3f, 18f); close()
            }
        )
    }

    val PcMirror: ImageVector by lazy {
        duotoneIcon(
            "PcMirror",
            fillBlock = { moveTo(3f, 4f); lineTo(21f, 4f); quadTo(22f, 4f, 22f, 5f); lineTo(22f, 15f); quadTo(22f, 16f, 21f, 16f); lineTo(3f, 16f); quadTo(2f, 16f, 2f, 15f); lineTo(2f, 5f); quadTo(2f, 4f, 3f, 4f); close() },
            strokeBlock = {
                moveTo(4f, 4f); lineTo(20f, 4f); quadTo(22f, 4f, 22f, 6f); lineTo(22f, 14f); quadTo(22f, 16f, 20f, 16f); lineTo(4f, 16f); quadTo(2f, 16f, 2f, 14f); lineTo(2f, 6f); quadTo(2f, 4f, 4f, 4f); close()
                moveTo(8f, 20f); lineTo(16f, 20f); moveTo(12f, 16f); lineTo(12f, 20f)
            }
        )
    }

    val PhoneMirror: ImageVector by lazy {
        duotoneIcon(
            "PhoneMirror",
            fillBlock = { moveTo(7f, 2f); lineTo(17f, 2f); quadTo(18f, 2f, 18f, 3f); lineTo(18f, 21f); quadTo(18f, 22f, 17f, 22f); lineTo(7f, 22f); quadTo(6f, 22f, 6f, 21f); lineTo(6f, 3f); quadTo(6f, 2f, 7f, 2f); close() },
            strokeBlock = {
                moveTo(8f, 2f); lineTo(16f, 2f); quadTo(18f, 2f, 18f, 4f); lineTo(18f, 20f); quadTo(18f, 22f, 16f, 22f); lineTo(8f, 22f); quadTo(6f, 22f, 6f, 20f); lineTo(6f, 4f); quadTo(6f, 2f, 8f, 2f); close()
                moveTo(10f, 18.5f); lineTo(14f, 18.5f)
            }
        )
    }

    val Mic: ImageVector by lazy {
        duotoneIcon(
            "Mic",
            fillBlock = { moveTo(12f, 2f); quadTo(15f, 2f, 15f, 5f); lineTo(15f, 11f); quadTo(15f, 14f, 12f, 14f); quadTo(9f, 14f, 9f, 11f); lineTo(9f, 5f); quadTo(9f, 2f, 12f, 2f); close() },
            strokeBlock = {
                moveTo(12f, 2f); quadTo(15f, 2f, 15f, 5f); lineTo(15f, 11f); quadTo(15f, 14f, 12f, 14f); quadTo(9f, 14f, 9f, 11f); lineTo(9f, 5f); quadTo(9f, 2f, 12f, 2f); close()
                moveTo(5f, 11f); arcTo(7f, 7f, 0f, false, false, 19f, 11f)
                moveTo(12f, 18f); lineTo(12f, 22f); moveTo(9f, 22f); lineTo(15f, 22f)
            }
        )
    }

    val Clipboard: ImageVector by lazy {
        duotoneIcon(
            "Clipboard",
            fillBlock = { moveTo(5f, 6f); quadTo(5f, 4f, 7f, 4f); lineTo(17f, 4f); quadTo(19f, 4f, 19f, 6f); lineTo(19f, 19f); quadTo(19f, 21f, 17f, 21f); lineTo(7f, 21f); quadTo(5f, 21f, 5f, 19f); close() },
            strokeBlock = {
                moveTo(9f, 4f); lineTo(7f, 4f); quadTo(5f, 4f, 5f, 6f); lineTo(5f, 19f); quadTo(5f, 21f, 7f, 21f); lineTo(17f, 21f); quadTo(19f, 21f, 19f, 19f); lineTo(19f, 6f); quadTo(19f, 4f, 17f, 4f); lineTo(15f, 4f)
                moveTo(9f, 2.5f); lineTo(15f, 2.5f); lineTo(15f, 6f); lineTo(9f, 6f); close()
                moveTo(8.5f, 11.5f); lineTo(15.5f, 11.5f)
                moveTo(8.5f, 15.5f); lineTo(13f, 15.5f)
            }
        )
    }

    val CursorSystem: ImageVector by lazy {
        duotoneIcon(
            "CursorSystem",
            fillBlock = { moveTo(5f, 3f); lineTo(19f, 11f); lineTo(12f, 13f); lineTo(10f, 20f); close() },
            strokeBlock = { moveTo(5f, 3f); lineTo(19f, 11f); lineTo(12f, 13f); lineTo(10f, 20f); close() }
        )
    }

    val CursorAero: ImageVector by lazy {
        duotoneIcon(
            "CursorAero",
            fillBlock = { moveTo(5f, 3f); lineTo(19f, 12f); lineTo(12f, 13.5f); lineTo(16f, 20f); lineTo(13.5f, 21f); lineTo(9.5f, 14.5f); lineTo(5f, 19f); close() },
            strokeBlock = { moveTo(5f, 3f); lineTo(19f, 12f); lineTo(12f, 13.5f); lineTo(16f, 20f); lineTo(13.5f, 21f); lineTo(9.5f, 14.5f); lineTo(5f, 19f); close() }
        )
    }

    val CursorCrosshair: ImageVector by lazy {
        duotoneIcon(
            "CursorCrosshair",
            fillBlock = { moveTo(12f, 19f); arcTo(7f, 7f, 0f, true, false, 12f, 5f); arcTo(7f, 7f, 0f, true, false, 12f, 19f) },
            strokeBlock = {
                moveTo(12f, 19f); arcTo(7f, 7f, 0f, true, false, 12f, 5f); arcTo(7f, 7f, 0f, true, false, 12f, 19f)
                moveTo(12f, 2f); lineTo(12f, 6f); moveTo(12f, 18f); lineTo(12f, 22f)
                moveTo(2f, 12f); lineTo(6f, 12f); moveTo(18f, 12f); lineTo(22f, 12f)
            }
        )
    }

    val CursorDot: ImageVector by lazy {
        solidBadgeIcon(
            "CursorDot",
            bgBlock = { moveTo(12f, 20f); arcTo(8f, 8f, 0f, true, false, 12f, 4f); arcTo(8f, 8f, 0f, true, false, 12f, 20f) },
            fgBlock = {
                moveTo(12f, 16f); arcTo(4f, 4f, 0f, true, false, 12f, 8f); arcTo(4f, 4f, 0f, true, false, 12f, 16f)
            }
        )
    }

    val Shield: ImageVector by lazy {
        duotoneIcon(
            "Shield",
            fillBlock = { moveTo(12f, 22f); quadTo(20f, 18f, 20f, 11.5f); lineTo(20f, 5.5f); lineTo(12f, 2f); lineTo(4f, 5.5f); lineTo(4f, 11.5f); quadTo(4f, 18f, 12f, 22f); close() },
            strokeBlock = {
                moveTo(12f, 22f); quadTo(20f, 18f, 20f, 11.5f); lineTo(20f, 5.5f); lineTo(12f, 2f); lineTo(4f, 5.5f); lineTo(4f, 11.5f); quadTo(4f, 18f, 12f, 22f); close()
                moveTo(9f, 12f); lineTo(11f, 14f); lineTo(15f, 9.5f)
            }
        )
    }

    val Disconnect: ImageVector by lazy {
        duotoneIcon(
            "Disconnect",
            fillBlock = { moveTo(12f, 20f); arcTo(8f, 8f, 0f, true, false, 12f, 4f); arcTo(8f, 8f, 0f, true, false, 12f, 20f) },
            strokeBlock = {
                moveTo(18.36f, 6.64f); arcTo(9f, 9f, 0f, true, true, 5.64f, 6.64f)
                moveTo(12f, 2f); lineTo(12f, 11f)
            }
        )
    }

    val Search: ImageVector by lazy {
        duotoneIcon(
            "Search",
            fillBlock = { moveTo(17.5f, 10.5f); arcTo(7f, 7f, 0f, true, false, 3.5f, 10.5f); arcTo(7f, 7f, 0f, true, false, 17.5f, 10.5f) },
            strokeBlock = {
                moveTo(17.5f, 10.5f); arcTo(7f, 7f, 0f, true, false, 3.5f, 10.5f); arcTo(7f, 7f, 0f, true, false, 17.5f, 10.5f)
                moveTo(21f, 21f); lineTo(16.2f, 16.2f)
            }
        )
    }

    val Send: ImageVector by lazy {
        duotoneIcon(
            "Send",
            fillBlock = { moveTo(21.5f, 2.5f); lineTo(14.5f, 21.5f); lineTo(10.8f, 13.2f); lineTo(2.5f, 9.5f); close() },
            strokeBlock = {
                moveTo(21.5f, 2.5f); lineTo(10.8f, 13.2f)
                moveTo(21.5f, 2.5f); lineTo(14.5f, 21.5f); lineTo(10.8f, 13.2f); lineTo(2.5f, 9.5f); close()
            }
        )
    }

    val Copy: ImageVector by lazy {
        duotoneIcon(
            "Copy",
            fillBlock = { moveTo(9f, 9f); quadTo(9f, 7f, 11f, 7f); lineTo(18f, 7f); quadTo(20f, 7f, 20f, 9f); lineTo(20f, 19f); quadTo(20f, 21f, 18f, 21f); lineTo(11f, 21f); quadTo(9f, 21f, 9f, 19f); close() },
            strokeBlock = {
                moveTo(11f, 7f); lineTo(18f, 7f); quadTo(20f, 7f, 20f, 9f); lineTo(20f, 19f); quadTo(20f, 21f, 18f, 21f); lineTo(11f, 21f); quadTo(9f, 21f, 9f, 19f); lineTo(9f, 9f); quadTo(9f, 7f, 11f, 7f); close()
                moveTo(5f, 15f); lineTo(5f, 5f); quadTo(5f, 3f, 7f, 3f); lineTo(15f, 3f)
            }
        )
    }

    val Trash: ImageVector by lazy {
        duotoneIcon(
            "Trash",
            fillBlock = { moveTo(6f, 7f); lineTo(18f, 7f); lineTo(17f, 20f); quadTo(17f, 21f, 16f, 21f); lineTo(8f, 21f); quadTo(7f, 21f, 7f, 20f); close() },
            strokeBlock = {
                moveTo(3f, 6.5f); lineTo(21f, 6.5f)
                moveTo(9f, 6.5f); lineTo(9f, 4f); quadTo(9f, 3f, 10f, 3f); lineTo(14f, 3f); quadTo(15f, 3f, 15f, 4f); lineTo(15f, 6.5f)
                moveTo(6f, 6.5f); lineTo(7f, 19.5f); quadTo(7f, 21f, 8.5f, 21f); lineTo(15.5f, 21f); quadTo(17f, 21f, 17f, 19.5f); lineTo(18f, 6.5f)
                moveTo(10f, 11f); lineTo(10f, 17f); moveTo(14f, 11f); lineTo(14f, 17f)
            }
        )
    }

    val Phone: ImageVector by lazy { PhoneMirror }
    val Desktop: ImageVector by lazy { PcMirror }

    val ArrowUp: ImageVector by lazy {
        duotoneIcon(
            "ArrowUp",
            fillBlock = { moveTo(12f, 20f); arcTo(8f, 8f, 0f, true, false, 12f, 4f); arcTo(8f, 8f, 0f, true, false, 12f, 20f) },
            strokeWidth = 2.4f,
            strokeBlock = {
                moveTo(12f, 17f); lineTo(12f, 7f)
                moveTo(7.5f, 11.5f); lineTo(12f, 7f); lineTo(16.5f, 11.5f)
            }
        )
    }

    val ExternalLink: ImageVector by lazy {
        duotoneIcon(
            "ExternalLink",
            fillBlock = {
                moveTo(5f, 8f); lineTo(16f, 8f); lineTo(16f, 19f); lineTo(5f, 19f); close()
            },
            strokeWidth = 2.2f,
            strokeBlock = {
                moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f)
                moveTo(20f, 4f); lineTo(10f, 14f)
                moveTo(11f, 6f); lineTo(6f, 6f); quadTo(4.5f, 6f, 4.5f, 7.5f); lineTo(4.5f, 18f); quadTo(4.5f, 19.5f, 6f, 19.5f); lineTo(16.5f, 19.5f); quadTo(18f, 19.5f, 18f, 18f); lineTo(18f, 13f)
            }
        )
    }
}
