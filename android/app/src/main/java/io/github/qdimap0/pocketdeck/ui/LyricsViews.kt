package io.github.qdimap0.pocketdeck.ui

import io.github.qdimap0.pocketdeck.L

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import io.github.qdimap0.pocketdeck.lyrics.LrcParser
import io.github.qdimap0.pocketdeck.lyrics.LyricLine
import io.github.qdimap0.pocketdeck.lyrics.LyricWord
import io.github.qdimap0.pocketdeck.lyrics.WordTiming
import io.github.qdimap0.pocketdeck.lyrics.Lyrics

private const val RESUME_AUTOSCROLL_MS = 3_500L

/** Synced or plain lyrics. Other states are shown as the vinyl record by the caller. */
@Composable
fun LyricsText(
    lyrics: Lyrics,
    position: State<Long>,
    offsetMs: Int,
    textScale: Float,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        when (lyrics) {
            is Lyrics.Synced -> SyncedLyricsView(lyrics.lines, position, offsetMs, textScale, onSeek)
            is Lyrics.Plain -> PlainLyricsView(lyrics.lines, textScale)
            else -> Unit
        }
    }
}

@Composable
private fun SyncedLyricsView(
    lines: List<LyricLine>,
    position: State<Long>,
    offsetMs: Int,
    textScale: Float,
    onSeek: (Long) -> Unit,
) {
    val currentIndex by remember(lines, offsetMs) {
        derivedStateOf { LrcParser.currentIndex(lines, position.value - offsetMs) }
    }
    // New song -> fresh scroll position.
    val listState = remember(lines) { LazyListState() }

    // If the user scrolls by hand, pause auto-scroll for a few seconds.
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    var lastUserScroll by remember { mutableLongStateOf(0L) }
    LaunchedEffect(dragged) {
        if (dragged) {
            lastUserScroll = SystemClock.elapsedRealtime()
        } else if (lastUserScroll > 0) {
            lastUserScroll = SystemClock.elapsedRealtime()
            delay(RESUME_AUTOSCROLL_MS)
            listState.animateScrollToItem(currentIndex.coerceAtLeast(0))
        }
    }

    LaunchedEffect(currentIndex, lines) {
        val userBusy = dragged || SystemClock.elapsedRealtime() - lastUserScroll < RESUME_AUTOSCROLL_MS
        if (!userBusy) listState.animateScrollToItem(currentIndex.coerceAtLeast(0))
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Top padding puts the "current" line about a third of the way down.
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = maxHeight * 0.30f, bottom = maxHeight * 0.65f),
            modifier = Modifier.fillMaxSize().fadingEdges(),
        ) {
            itemsIndexed(lines) { index, line ->
                val active = index == currentIndex
                val words = if (active) {
                    remember(line, index) { WordTiming.words(line, lines.getOrNull(index + 1)?.timeMs) }
                } else null
                LyricLineItem(
                    text = line.text,
                    active = active,
                    past = index < currentIndex,
                    textScale = textScale,
                    words = words,
                    positionMs = if (active) ({ position.value - offsetMs }) else null,
                    onClick = { onSeek(line.timeMs) },
                )
            }
        }
    }
}

@Composable
private fun LyricLineItem(
    text: String,
    active: Boolean,
    past: Boolean,
    textScale: Float,
    words: List<LyricWord>?,
    positionMs: (() -> Long)?,
    onClick: () -> Unit,
) {
    val alpha by animateFloatAsState(
        targetValue = when {
            active -> 1f
            past -> 0.32f
            else -> 0.55f
        },
        animationSpec = tween(300),
        label = "lineAlpha",
    )
    val scale by animateFloatAsState(
        targetValue = if (active) 1f else 0.84f,
        animationSpec = tween(300),
        label = "lineScale",
    )
    val content: AnnotatedString = if (active && !words.isNullOrEmpty() && positionMs != null) {
        // Karaoke: sung words light up one by one, the current one fades in.
        val pos = positionMs()
        buildAnnotatedString {
            words.forEachIndexed { i, w ->
                val lit = WordTiming.progress(w, pos)
                withStyle(SpanStyle(color = Color.White.copy(alpha = 0.38f + 0.62f * lit))) { append(w.text) }
                if (i < words.lastIndex) append(" ")
            }
        }
    } else {
        AnnotatedString(text.ifBlank { "· · ·" })
    }
    Text(
        text = content,
        color = Color.White,
        fontSize = (34 * textScale).sp,
        lineHeight = (42 * textScale).sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0f, 0.5f)
            },
    )
}

@Composable
private fun PlainLyricsView(lines: List<String>, textScale: Float) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().fadingEdges(),
        contentPadding = PaddingValues(vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            Text(
                L.tr("Текст без синхронизации", "Lyrics not synced"),
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 14.sp,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
        items(lines) { line ->
            Text(
                text = line,
                color = Color.White.copy(alpha = 0.85f),
                fontSize = (26 * textScale).sp,
                lineHeight = (34 * textScale).sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** Fades the top and bottom of a scrolling list into the background. */
private fun Modifier.fadingEdges(): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Transparent,
                0.12f to Color.Black,
                0.82f to Color.Black,
                1f to Color.Transparent,
            ),
            blendMode = BlendMode.DstIn,
        )
    }
