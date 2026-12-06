package io.github.qdimap0.pocketdeck.desk

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect

val TileShape = RoundedCornerShape(24.dp)

fun parseColor(hex: String?): Color? = runCatching {
    if (hex.isNullOrBlank()) null else Color(android.graphics.Color.parseColor(hex))
}.getOrNull()

/** Swatches for the tile editor (null = plain glass). */
val TileColors = listOf(null, "#3DA5FF", "#30C46C", "#F5C02B", "#E8875A", "#E5484D", "#B07CFF", "#FF6EB4", "#1C1C22")

private val Rim = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.38f), Color.White.copy(alpha = 0.06f)))
private val HazeStyleGlass = HazeStyle(
    backgroundColor = Color(0xFF0B0B10),
    tints = listOf(HazeTint(Color.Black.copy(alpha = 0.18f))),
    blurRadius = 26.dp,
    noiseFactor = 0f,
)

/**
 * Liquid-glass surface. Default ("simple") is cheap: the background behind the tiles is already a
 * pre-blurred image, so a translucent fill + light rim + top highlight gives the same look without
 * a per-tile blur pass. With `simple = false` each tile also blurs its backdrop (Haze/RenderEffect).
 * Press: scale + glow driven by `pressed` (touch-down, no clickable delay).
 */
@Composable
fun Modifier.glass(haze: HazeState?, simple: Boolean, tint: Color?, pressed: Boolean): Modifier {
    val scale by animateFloatAsState(if (pressed) 0.94f else 1f, spring(dampingRatio = 0.6f, stiffness = 1400f), label = "press")
    val glow by animateFloatAsState(if (pressed) 0.18f else 0f, tween(if (pressed) 40 else 220), label = "glow")
    val blur = !simple && haze != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val fill = tint?.copy(alpha = 0.42f) ?: Color.White.copy(alpha = if (blur) 0.07f else 0.09f)
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            shape = TileShape
            clip = true
        }
        .then(if (blur) Modifier.hazeEffect(state = haze, style = HazeStyleGlass) else Modifier.background(Color(0x66101016)))
        .drawWithCache {
            val body = Brush.verticalGradient(listOf(fill.copy(alpha = (fill.alpha + 0.06f).coerceAtMost(1f)), fill))
            val r = CornerRadius(24.dp.toPx())
            val stroke = Stroke(1.dp.toPx())
            onDrawBehind {
                drawRoundRect(body, cornerRadius = r)
                if (glow > 0f) drawRoundRect(Color.White.copy(alpha = glow), cornerRadius = r)
                drawRoundRect(Rim, cornerRadius = r, style = stroke)
            }
        }
}

@Suppress("unused")
private fun Modifier.unusedClip() = clip(TileShape).border(0.dp, Color.Transparent, TileShape)
