package com.careerpilot.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

internal object CareerPilotIcons {

    val Compass: ImageVector by lazy {
        strokeIcon("Compass") {
            circlePath(12f, 12f, 9f)
            path(
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(15.6f, 8.4f)
                lineTo(13.8f, 13.8f)
                lineTo(8.4f, 15.6f)
                lineTo(10.2f, 10.2f)
                close()
            }
        }
    }

    val CalendarCheck: ImageVector by lazy {
        strokeIcon("CalendarCheck") {
            strokePath {
                moveTo(8f, 2.5f)
                lineTo(8f, 5.5f)
                moveTo(16f, 2.5f)
                lineTo(16f, 5.5f)
                moveTo(3f, 9.5f)
                lineTo(21f, 9.5f)
                moveTo(9f, 15f)
                lineTo(11.2f, 17.2f)
                lineTo(15.5f, 12.8f)
            }
            roundedRectPath(3f, 4.5f, 18f, 17f, 2.5f)
        }
    }

    val Target: ImageVector by lazy {
        strokeIcon("Target") {
            circlePath(12f, 12f, 9f)
            circlePath(12f, 12f, 5.2f)
            circlePath(12f, 12f, 1.8f)
        }
    }

    val Sparkles: ImageVector by lazy {
        strokeIcon("Sparkles") {
            strokePath {
                moveTo(11f, 3f)
                lineTo(12.6f, 8.4f)
                lineTo(18f, 10f)
                lineTo(12.6f, 11.6f)
                lineTo(11f, 17f)
                lineTo(9.4f, 11.6f)
                lineTo(4f, 10f)
                lineTo(9.4f, 8.4f)
                close()
                moveTo(18.5f, 14f)
                lineTo(19.3f, 16.7f)
                lineTo(22f, 17.5f)
                lineTo(19.3f, 18.3f)
                lineTo(18.5f, 21f)
                lineTo(17.7f, 18.3f)
                lineTo(15f, 17.5f)
                lineTo(17.7f, 16.7f)
                close()
            }
        }
    }

    val BarChart: ImageVector by lazy {
        strokeIcon("BarChart") {
            strokePath {
                moveTo(4f, 20f)
                lineTo(20f, 20f)
                moveTo(7f, 20f)
                lineTo(7f, 13f)
                moveTo(12f, 20f)
                lineTo(12f, 7f)
                moveTo(17f, 20f)
                lineTo(17f, 10f)
            }
        }
    }

    val UserCircle: ImageVector by lazy {
        strokeIcon("UserCircle") {
            circlePath(12f, 12f, 9.2f)
            circlePath(12f, 9.2f, 2.8f)
            strokePath {
                moveTo(7.2f, 18.6f)
                curveTo(8.3f, 16.2f, 10f, 15.2f, 12f, 15.2f)
                curveTo(14f, 15.2f, 15.7f, 16.2f, 16.8f, 18.6f)
            }
        }
    }

    val ClipboardCheck: ImageVector by lazy {
        strokeIcon("ClipboardCheck") {
            roundedRectPath(8f, 2.5f, 8f, 3.2f, 1.2f)
            roundedRectPath(5f, 4.2f, 14f, 17.3f, 2.2f)
            strokePath {
                moveTo(9f, 13.2f)
                lineTo(11.2f, 15.4f)
                lineTo(15.5f, 11f)
            }
        }
    }

    val Briefcase: ImageVector by lazy {
        strokeIcon("Briefcase") {
            roundedRectPath(3f, 7f, 18f, 13.5f, 2.2f)
            strokePath {
                moveTo(8.5f, 7f)
                lineTo(8.5f, 4.8f)
                curveTo(8.5f, 3.8f, 9.3f, 3.2f, 10.3f, 3.2f)
                lineTo(13.7f, 3.2f)
                curveTo(14.7f, 3.2f, 15.5f, 3.8f, 15.5f, 4.8f)
                lineTo(15.5f, 7f)
                moveTo(3f, 12.5f)
                lineTo(21f, 12.5f)
            }
        }
    }

    val Layers: ImageVector by lazy {
        strokeIcon("Layers") {
            strokePath {
                moveTo(12f, 3f)
                lineTo(21f, 7.8f)
                lineTo(12f, 12.6f)
                lineTo(3f, 7.8f)
                close()
                moveTo(3f, 12.5f)
                lineTo(12f, 17.3f)
                lineTo(21f, 12.5f)
                moveTo(3f, 16.8f)
                lineTo(12f, 21.5f)
                lineTo(21f, 16.8f)
            }
        }
    }

    val Activity: ImageVector by lazy {
        strokeIcon("Activity") {
            strokePath {
                moveTo(21f, 12f)
                lineTo(17.5f, 12f)
                lineTo(15f, 19.5f)
                lineTo(9f, 4.5f)
                lineTo(6.5f, 12f)
                lineTo(3f, 12f)
            }
        }
    }

    val Clock: ImageVector by lazy {
        strokeIcon("Clock") {
            circlePath(12f, 12f, 9f)
            strokePath {
                moveTo(12f, 7f)
                lineTo(12f, 12f)
                lineTo(15.5f, 14f)
            }
        }
    }

    val BookOpen: ImageVector by lazy {
        strokeIcon("BookOpen") {
            strokePath {
                moveTo(12f, 6.5f)
                curveTo(10f, 4.8f, 6.8f, 4.3f, 3.5f, 4.8f)
                lineTo(3.5f, 18.8f)
                curveTo(6.8f, 18.3f, 10f, 18.8f, 12f, 20.5f)
                moveTo(12f, 6.5f)
                curveTo(14f, 4.8f, 17.2f, 4.3f, 20.5f, 4.8f)
                lineTo(20.5f, 18.8f)
                curveTo(17.2f, 18.3f, 14f, 18.8f, 12f, 20.5f)
                moveTo(12f, 6.5f)
                lineTo(12f, 20.5f)
            }
        }
    }

    val CheckCircle: ImageVector by lazy {
        strokeIcon("CheckCircle") {
            circlePath(12f, 12f, 9f)
            strokePath {
                moveTo(8.5f, 12.2f)
                lineTo(10.8f, 14.5f)
                lineTo(15.8f, 9.5f)
            }
        }
    }

    val Sliders: ImageVector by lazy {
        strokeIcon("Sliders") {
            strokePath {
                moveTo(4f, 7f)
                lineTo(20f, 7f)
                moveTo(4f, 17f)
                lineTo(20f, 17f)
            }
            circlePath(9f, 7f, 2.2f)
            circlePath(15f, 17f, 2.2f)
        }
    }

    val ChevronRight: ImageVector by lazy {
        strokeIcon("ChevronRight") {
            strokePath {
                moveTo(9f, 6f)
                lineTo(15f, 12f)
                lineTo(9f, 18f)
            }
        }
    }

    val ShieldCheck: ImageVector by lazy {
        strokeIcon("ShieldCheck") {
            strokePath {
                moveTo(12f, 3f)
                lineTo(19f, 6f)
                lineTo(19f, 11.5f)
                curveTo(19f, 16.2f, 15.9f, 19.6f, 12f, 21f)
                curveTo(8.1f, 19.6f, 5f, 16.2f, 5f, 11.5f)
                lineTo(5f, 6f)
                close()
                moveTo(9.2f, 12.2f)
                lineTo(11.1f, 14.1f)
                lineTo(15f, 10.2f)
            }
        }
    }

    val LogOut: ImageVector by lazy {
        strokeIcon("LogOut") {
            strokePath {
                moveTo(9.5f, 20f)
                lineTo(5.2f, 20f)
                curveTo(4.1f, 20f, 3.5f, 19.4f, 3.5f, 18.3f)
                lineTo(3.5f, 5.7f)
                curveTo(3.5f, 4.6f, 4.1f, 4f, 5.2f, 4f)
                lineTo(9.5f, 4f)
                moveTo(15.5f, 16.5f)
                lineTo(20f, 12f)
                lineTo(15.5f, 7.5f)
                moveTo(20f, 12f)
                lineTo(9f, 12f)
            }
        }
    }
}

private inline fun strokeIcon(
    name: String,
    block: ImageVector.Builder.() -> Unit,
): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply(block).build()

private inline fun ImageVector.Builder.strokePath(
    block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit,
) {
    path(
        fill = null,
        stroke = SolidColor(Color.Black),
        strokeLineWidth = 1.9f,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = block,
    )
}

private fun ImageVector.Builder.circlePath(cx: Float, cy: Float, r: Float) {
    strokePath {
        moveTo(cx + r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, cx - r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, cx + r, cy)
        close()
    }
}

private fun ImageVector.Builder.roundedRectPath(
    x: Float,
    y: Float,
    w: Float,
    h: Float,
    r: Float,
) {
    strokePath {
        moveTo(x + r, y)
        lineTo(x + w - r, y)
        quadTo(x + w, y, x + w, y + r)
        lineTo(x + w, y + h - r)
        quadTo(x + w, y + h, x + w - r, y + h)
        lineTo(x + r, y + h)
        quadTo(x, y + h, x, y + h - r)
        lineTo(x, y + r)
        quadTo(x, y, x + r, y)
        close()
    }
}
