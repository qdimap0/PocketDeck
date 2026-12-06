package io.github.qdimap0.pocketdeck.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Small hand-made icon set (avoids pulling in the huge material-icons-extended). */
object PlayerIcons {

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()

    private val white = SolidColor(Color.White)

    val Play: ImageVector by lazy {
        icon("Play") {
            path(fill = white) {
                moveTo(8f, 5f); lineTo(19f, 12f); lineTo(8f, 19f); close()
            }
        }
    }

    val Pause: ImageVector by lazy {
        icon("Pause") {
            path(fill = white) {
                moveTo(6f, 5f); lineTo(10f, 5f); lineTo(10f, 19f); lineTo(6f, 19f); close()
                moveTo(14f, 5f); lineTo(18f, 5f); lineTo(18f, 19f); lineTo(14f, 19f); close()
            }
        }
    }

    val Next: ImageVector by lazy {
        icon("Next") {
            path(fill = white) {
                moveTo(5f, 6f); lineTo(14.5f, 12f); lineTo(5f, 18f); close()
                moveTo(16f, 6f); lineTo(18.5f, 6f); lineTo(18.5f, 18f); lineTo(16f, 18f); close()
            }
        }
    }

    /** Lines of text with a quote mark: "show lyrics". */
    val Lyrics: ImageVector by lazy {
        icon("Lyrics") {
            path(fill = white) {
                moveTo(3f, 6f); lineTo(15f, 6f); lineTo(15f, 8f); lineTo(3f, 8f); close()
                moveTo(3f, 11f); lineTo(21f, 11f); lineTo(21f, 13f); lineTo(3f, 13f); close()
                moveTo(3f, 16f); lineTo(12f, 16f); lineTo(12f, 18f); lineTo(3f, 18f); close()
                moveTo(17f, 4f); lineTo(21f, 4f); lineTo(21f, 8f); lineTo(19f, 9f); lineTo(19.5f, 8f); lineTo(17f, 8f); close()
            }
        }
    }

    /** Playlists / library button. */
    val Library: ImageVector by lazy {
        icon("Library") {
            path(fill = white) {
                // Three stacked bars (library) + a note.
                moveTo(3f, 5f); lineTo(5f, 5f); lineTo(5f, 19f); lineTo(3f, 19f); close()
                moveTo(7f, 5f); lineTo(9f, 5f); lineTo(9f, 19f); lineTo(7f, 19f); close()
                moveTo(12f, 5.5f); lineTo(14f, 5f); lineTo(17.5f, 18.5f); lineTo(15.5f, 19f); close()
            }
            path(fill = white) {
                moveTo(19f, 3f); lineTo(21f, 3f); lineTo(21f, 9f); lineTo(19f, 9f); close()
            }
        }
    }

    /** Map pin for the Waze button. */
    val Navigation: ImageVector by lazy {
        icon("Navigation") {
            path(fill = white, pathFillType = PathFillType.EvenOdd) {
                moveTo(12f, 2f)
                curveTo(8.1f, 2f, 5f, 5.1f, 5f, 9f)
                curveTo(5f, 14.2f, 12f, 22f, 12f, 22f)
                curveTo(12f, 22f, 19f, 14.2f, 19f, 9f)
                curveTo(19f, 5.1f, 15.9f, 2f, 12f, 2f)
                close()
                moveTo(12f, 11.5f)
                curveTo(10.6f, 11.5f, 9.5f, 10.4f, 9.5f, 9f)
                curveTo(9.5f, 7.6f, 10.6f, 6.5f, 12f, 6.5f)
                curveTo(13.4f, 6.5f, 14.5f, 7.6f, 14.5f, 9f)
                curveTo(14.5f, 10.4f, 13.4f, 11.5f, 12f, 11.5f)
                close()
            }
        }
    }

    val Shuffle: ImageVector by lazy {
        icon("Shuffle") {
            path(stroke = white, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3f, 7f); lineTo(7f, 7f); lineTo(17f, 17f); lineTo(21f, 17f)
                moveTo(3f, 17f); lineTo(7f, 17f); lineTo(9.6f, 14.4f)
                moveTo(14.4f, 9.6f); lineTo(17f, 7f); lineTo(21f, 7f)
                moveTo(18f, 4f); lineTo(21f, 7f); lineTo(18f, 10f)
                moveTo(18f, 14f); lineTo(21f, 17f); lineTo(18f, 20f)
            }
        }
    }

    val Repeat: ImageVector by lazy {
        icon("Repeat") {
            path(stroke = white, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 12f); lineTo(4f, 9.5f); quadTo(4f, 6.5f, 7f, 6.5f); lineTo(19f, 6.5f)
                moveTo(16f, 3.5f); lineTo(19f, 6.5f); lineTo(16f, 9.5f)
                moveTo(20f, 12f); lineTo(20f, 14.5f); quadTo(20f, 17.5f, 17f, 17.5f); lineTo(5f, 17.5f)
                moveTo(8f, 20.5f); lineTo(5f, 17.5f); lineTo(8f, 14.5f)
            }
        }
    }

    val Previous: ImageVector by lazy {
        icon("Previous") {
            path(fill = white) {
                moveTo(19f, 6f); lineTo(9.5f, 12f); lineTo(19f, 18f); close()
                moveTo(5.5f, 6f); lineTo(8f, 6f); lineTo(8f, 18f); lineTo(5.5f, 18f); close()
            }
        }
    }
}
