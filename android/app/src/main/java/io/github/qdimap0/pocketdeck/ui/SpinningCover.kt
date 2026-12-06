package io.github.qdimap0.pocketdeck.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.sp

/** Seconds per turn. A real 33⅓ rpm record is 1.8 s; a bit slower reads calmer on a car screen. */
private const val TURN_MS = 4_000

/**
 * The album cover as a vinyl record: round, with grooves and a spindle hole.
 * Spins while music plays and stops where it is on pause.
 */
@Composable
fun SpinningCover(art: Bitmap?, isPlaying: Boolean, modifier: Modifier = Modifier) {
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            rotation.animateTo(rotation.value + 360f, tween(TURN_MS, easing = LinearEasing))
            rotation.snapTo(rotation.value % 360f)
        }
    }

    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        // Everything inside this box spins.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { rotationZ = rotation.value }
                .clip(CircleShape)
                .background(Color(0xFF0D0D10)),
            contentAlignment = Alignment.Center,
        ) {
            if (art != null) {
                Image(
                    bitmap = art.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // Grooves, rim and a small mark that makes the spin visible on plain covers.
            Canvas(Modifier.fillMaxSize()) {
                val r = size.minDimension / 2f
                for (i in 0 until 14) {
                    val rr = r * (0.42f + i * 0.04f)
                    drawCircle(Color.Black.copy(alpha = if (i % 3 == 0) 0.22f else 0.12f), radius = rr, style = Stroke(1.2f))
                }
                drawCircle(Color.Black.copy(alpha = 0.55f), radius = r * 0.985f, style = Stroke(r * 0.03f))
                drawCircle(Color.Black.copy(alpha = 0.35f), radius = r * 0.16f, style = Stroke(r * 0.02f))
                drawCircle(Color(0xFF0B0B0F), radius = r * 0.055f)
            }
        }
        // Static light reflection (real vinyl's shine doesn't rotate).
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.sweepGradient(
                    0f to Color.Transparent,
                    0.10f to Color.White.copy(alpha = 0.10f),
                    0.20f to Color.Transparent,
                    0.55f to Color.Transparent,
                    0.62f to Color.White.copy(alpha = 0.07f),
                    0.72f to Color.Transparent,
                    1f to Color.Transparent,
                ),
                radius = size.minDimension / 2f,
            )
        }
    }
}
