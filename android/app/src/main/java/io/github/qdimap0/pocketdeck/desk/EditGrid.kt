package io.github.qdimap0.pocketdeck.desk

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val GAP = 10.dp

/** What the finger is doing to one tile in edit mode. */
private enum class Grab { None, Move, Resize }

/**
 * The page's tile grid.
 *
 * Normal mode: long press on a tile or on empty space opens edit mode.
 * Edit mode (tiles wiggle): drag a tile's body to move it, drag the corner handle to resize it.
 * Both follow the finger; the neighbours make room (preview while dragging, at each cell crossing
 * only, not per frame) and the result snaps to whole cells when the finger lifts. If there's no
 * room, the outline turns red and nothing changes. Tap empty space to leave edit mode, long press
 * an empty cell to add a tile there.
 */
@Composable
fun PageGrid(
    page: Page, env: TileEnv, editing: Boolean,
    onLongPress: () -> Unit, onDragging: (Boolean) -> Unit, onEdit: (Tile) -> Unit,
    onAdd: (Int, Int) -> Unit, onChange: (Page) -> Unit, onExitEditing: () -> Unit,
) {
    // Side room for the corner badges, then clip left/right only: the pager draws the next page
    // too and its badges must not poke into this one. Top/bottom stay unclipped, so tile height
    // (and what fits in a 1-cell tile) is the same as outside edit mode.
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .drawWithContent { clipRect(0f, -10_000f, size.width, size.height + 10_000f) { this@drawWithContent.drawContent() } }
            .padding(horizontal = 8.dp),
    ) {
        val density = LocalDensity.current
        val gapPx = with(density) { GAP.toPx() }
        val cellW = (constraints.maxWidth - gapPx * (page.cols - 1)) / page.cols
        val cellH = (constraints.maxHeight - gapPx * (page.rows - 1)) / page.rows
        val geo = Geo(cellW, cellH, gapPx, page.cols, page.rows)

        // Only changes of the hidden set recompose the grid, not every PC push.
        val hidden by remember(page) { derivedStateOf { page.tiles.filter { it.unavailable(env.state) }.map { it.id }.toSet() } }
        // While a finger drags: the page as it would be if released now (null = no room), and who is dragged.
        var preview by remember(page) { mutableStateOf<Page?>(null) }
        var activeId by remember(page) { mutableStateOf<String?>(null) }
        var blocked by remember(page) { mutableStateOf(false) }
        val currentPage by rememberUpdatedState(page)

        val wiggle: State<Float> = if (editing) {
            rememberInfiniteTransition(label = "wiggle").animateFloat(
                -1f, 1f, infiniteRepeatable(tween(150), RepeatMode.Reverse), label = "angle",
            )
        } else remember { mutableFloatStateOf(0f) }

        // Background: empty space. Outlines of free cells in edit mode are drawn, not separate views.
        Box(
            Modifier.fillMaxSize().pointerInput(editing, page) {
                if (!editing) {
                    detectTapGestures(onLongPress = { onLongPress() })
                } else {
                    detectTapGestures(
                        onTap = { onExitEditing() },
                        onLongPress = { o ->
                            val x = (o.x / (cellW + gapPx)).toInt().coerceIn(0, page.cols - 1)
                            val y = (o.y / (cellH + gapPx)).toInt().coerceIn(0, page.rows - 1)
                            if (page.tiles.none { it.overlaps(Tile("?", x, y, 1, 1, "button", "")) }) onAdd(x, y)
                        },
                    )
                }
            },
        ) {
            if (editing) {
                val shown = preview ?: page
                Canvas(Modifier.fillMaxSize()) {
                    for (y in 0 until page.rows) for (x in 0 until page.cols) {
                        if (shown.tiles.any { it.overlaps(Tile("?", x, y, 1, 1, "button", "")) }) continue
                        drawRoundRect(
                            Color.White.copy(alpha = 0.18f), topLeft = Offset(x * (cellW + gapPx), y * (cellH + gapPx)),
                            size = Size(cellW, cellH), cornerRadius = CornerRadius(24.dp.toPx()), style = Stroke(1.5.dp.toPx()),
                        )
                    }
                }
            }
        }

        page.tiles.forEach { t ->
            // A tile for hardware this PC doesn't have stays out of the way (shown in the editor).
            if (!editing && t.id in hidden) return@forEach
            androidx.compose.runtime.key(t.id) {
                val target = preview?.tiles?.firstOrNull { it.id == t.id } ?: t
                GridTile(
                    t = t, target = target, geo = geo, env = env, editing = editing,
                    active = activeId == t.id, blocked = blocked && activeId == t.id, wiggle = wiggle,
                    onLongPress = onLongPress, onEdit = { onEdit(t) },
                    onDelete = { onChange(currentPage.copy(tiles = currentPage.tiles.filter { it.id != t.id })) },
                    onGrab = { onDragging(true); activeId = t.id; preview = null; blocked = false },
                    onCells = { x, y, w, h ->
                        val r = if (x == t.x && y == t.y && w == t.w && h == t.h) null else reflow(currentPage, t.id, x, y, w, h)
                        blocked = r == null && !(x == t.x && y == t.y && w == t.w && h == t.h)
                        preview = r
                    },
                    onRelease = {
                        val r = preview
                        preview = null; activeId = null; blocked = false
                        onDragging(false)
                        if (r != null) onChange(r)
                    },
                )
            }
        }
    }
}

/** Grid geometry in pixels. */
private class Geo(val cellW: Float, val cellH: Float, val gap: Float, val cols: Int, val rows: Int) {
    fun x(cx: Int) = cx * (cellW + gap)
    fun y(cy: Int) = cy * (cellH + gap)
    fun w(cw: Int) = cw * cellW + (cw - 1) * gap
    fun h(ch: Int) = ch * cellH + (ch - 1) * gap
    /** Nearest whole number of cells for a size in px. */
    fun cellsW(px: Float) = ((px + gap) / (cellW + gap)).roundToInt()
    fun cellsH(px: Float) = ((px + gap) / (cellH + gap)).roundToInt()
}

@Composable
private fun GridTile(
    t: Tile, target: Tile, geo: Geo, env: TileEnv, editing: Boolean,
    active: Boolean, blocked: Boolean, wiggle: State<Float>,
    onLongPress: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit,
    onGrab: () -> Unit, onCells: (Int, Int, Int, Int) -> Unit, onRelease: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val limits = remember(t) { t.sizeLimits() }

    // Where the tile is drawn (px). Animated toward the target cell rect unless a finger holds it.
    val ax = remember { Animatable(geo.x(t.x)) }
    val ay = remember { Animatable(geo.y(t.y)) }
    val aw = remember { Animatable(geo.w(t.w)) }
    val ah = remember { Animatable(geo.h(t.h)) }
    var grab by remember { mutableStateOf(Grab.None) }
    // Finger offsets while grabbed (px).
    var fx by remember { mutableFloatStateOf(0f) }
    var fy by remember { mutableFloatStateOf(0f) }
    // Cells shown under the finger (content is laid out for this size).
    var cells by remember(t) { mutableStateOf(listOf(t.x, t.y, t.w, t.h)) }

    val tx = geo.x(target.x); val ty = geo.y(target.y); val tw = geo.w(target.w); val th = geo.h(target.h)
    LaunchedEffect(tx, ty, tw, th, grab) {
        if (grab != Grab.None) return@LaunchedEffect
        val s = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
        launch { ax.animateTo(tx, s) }; launch { ay.animateTo(ty, s) }
        launch { aw.animateTo(tw, s) }; launch { ah.animateTo(th, s) }
    }

    fun curX() = if (grab == Grab.Move) geo.x(t.x) + fx else ax.value
    fun curY() = if (grab == Grab.Move) geo.y(t.y) + fy else ay.value
    fun curW() = if (grab == Grab.Resize) (geo.w(t.w) + fx).coerceIn(geo.w(limits.minW), geo.w(minOf(limits.maxW, geo.cols - t.x).coerceAtLeast(limits.minW))) else aw.value
    fun curH() = if (grab == Grab.Resize) (geo.h(t.h) + fy).coerceIn(geo.h(limits.minH), geo.h(minOf(limits.maxH, geo.rows - t.y).coerceAtLeast(limits.minH))) else ah.value

    fun release() {
        // Freeze where the finger left it, then let the target (new or old) pull it into place.
        val x = curX(); val y = curY(); val w = curW(); val h = curH()
        scope.launch {
            ax.snapTo(x); ay.snapTo(y); aw.snapTo(w); ah.snapTo(h)
            grab = Grab.None; fx = 0f; fy = 0f
            cells = listOf(t.x, t.y, t.w, t.h)
            onRelease()
        }
    }

    fun report(x: Int, y: Int, w: Int, h: Int) {
        val n = listOf(x, y, w, h)
        if (n == cells) return
        cells = n
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onCells(x, y, w, h)
    }

    val sign = if (t.id.hashCode() and 1 == 0) 1f else -1f
    val content = if (grab == Grab.Resize) t.copy(w = cells[2], h = cells[3]) else target

    Box(
        Modifier
            .zIndex(if (grab != Grab.None) 1f else 0f) // the held tile floats above its neighbours
            .offset { IntOffset(curX().roundToInt(), curY().roundToInt()) }
            .layout { m, _ ->
                val w = curW().roundToInt().coerceAtLeast(1); val h = curH().roundToInt().coerceAtLeast(1)
                val p = m.measure(Constraints.fixed(w, h))
                layout(w, h) { p.place(0, 0) }
            }
            .graphicsLayer {
                rotationZ = if (editing && grab == Grab.None) wiggle.value * 0.7f * sign else 0f
                if (grab == Grab.Move) { scaleX = 1.04f; scaleY = 1.04f; alpha = 0.92f }
                shadowElevation = if (grab != Grab.None) 12f else 0f
            }
            .then(
                if (editing) Modifier
                    .pointerInput(t) {
                        detectDragGestures(
                            onDragStart = { grab = Grab.Move; onGrab() },
                            onDragCancel = { release() },
                            onDragEnd = { release() },
                        ) { change, amount ->
                            change.consume()
                            fx += amount.x; fy += amount.y
                            val nx = (t.x + (fx / (geo.cellW + geo.gap)).roundToInt()).coerceIn(0, geo.cols - t.w)
                            val ny = (t.y + (fy / (geo.cellH + geo.gap)).roundToInt()).coerceIn(0, geo.rows - t.h)
                            report(nx, ny, t.w, t.h)
                        }
                    }
                    .pointerInput(t) { detectTapGestures(onTap = { onEdit() }) }
                else Modifier,
            ),
    ) {
        TileView(content, env, editing, onLongPress = onLongPress, modifier = Modifier.fillMaxSize())
        if (editing) {
            if (blocked) Box(Modifier.fillMaxSize().border(3.dp, Red, TileShape))
            else if (grab != Grab.None) Box(Modifier.fillMaxSize().border(2.dp, Color.White.copy(alpha = 0.7f), TileShape))
            Box(
                // Delete badge sits on the top-left corner, off the content (like iOS).
                Modifier.align(Alignment.TopStart).offset((-8).dp, (-8).dp).size(26.dp).clip(CircleShape).background(Color(0xF0202028))
                    .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape).clickable(onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Close, null, tint = Color.White, modifier = Modifier.size(14.dp)) }
            // Resize handle: an L-shaped corner, with a larger touch area than it looks.
            Box(
                Modifier.align(Alignment.BottomEnd).offset(8.dp, 8.dp).size(48.dp)
                    .pointerInput(t) {
                        detectDragGestures(
                            onDragStart = { grab = Grab.Resize; onGrab() },
                            onDragCancel = { release() },
                            onDragEnd = { release() },
                        ) { change, amount ->
                            change.consume()
                            fx += amount.x; fy += amount.y
                            val w = limits.clampW(geo.cellsW(geo.w(t.w) + fx), geo.cols - t.x)
                            val h = limits.clampH(geo.cellsH(geo.h(t.h) + fy), geo.rows - t.y)
                            report(t.x, t.y, w, h)
                        }
                    },
                contentAlignment = Alignment.BottomEnd,
            ) {
                Canvas(Modifier.padding(8.dp).size(20.dp)) {
                    val sw = 4.dp.toPx()
                    val c = if (blocked) Red else Color.White
                    drawLine(c, Offset(size.width, 0f), Offset(size.width, size.height), sw, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    drawLine(c, Offset(0f, size.height), Offset(size.width, size.height), sw, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
        }
    }
}
