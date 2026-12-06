package io.github.qdimap0.pocketdeck.desk

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import io.github.qdimap0.pocketdeck.L
import io.github.qdimap0.pocketdeck.lyrics.Lyrics
import io.github.qdimap0.pocketdeck.media.PlaybackInfo
import io.github.qdimap0.pocketdeck.media.TrackInfo
import io.github.qdimap0.pocketdeck.ui.LyricsState
import io.github.qdimap0.pocketdeck.ui.LyricsText
import io.github.qdimap0.pocketdeck.ui.SpinningCover
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

val Muted = Color(0xFFB4B4C0)
val Green = Color(0xFF30C46C)
val Yellow = Color(0xFFF5C02B)
val Red = Color(0xFFE5484D)
val Blue = Color(0xFF3DA5FF)
val Orange = Color(0xFFE8875A)

/**
 * Everything a tile may need, created once per screen. Values are read through State objects, so
 * a state push from the PC (every 1.5 s) recomposes only the tiles that actually show that data
 * (a game button reads nothing live and is skipped).
 */
@Stable
class TileEnv(
    private val stateS: State<DeskState?>,
    private val connectedS: State<Boolean>,
    private val iconsS: State<Map<String, ImageBitmap>>,
    private val historyS: State<History>,
    val haze: HazeState?,
    private val simpleGlassS: State<Boolean>,
    private val trackS: State<TrackInfo?>,
    private val playbackS: State<PlaybackInfo?>,
    val position: State<Long>,
    private val lyricsS: State<LyricsState>,
    private val spotifyS: State<SpotifyLink>,
    private val showMusicS: State<Boolean>,
    val textScale: Float,
    val onRun: (Tile) -> Unit,
    val onVolume: (String, Float) -> Unit,
    val onToggle: (String) -> Unit,
    val onSeek: (Long) -> Unit,
    val ext: DeskExt,
) {
    val state get() = stateS.value
    val connected get() = connectedS.value
    val icons get() = iconsS.value
    val history get() = historyS.value
    val simpleGlass get() = simpleGlassS.value
    val track get() = trackS.value
    val playback get() = playbackS.value
    val lyrics get() = lyricsS.value
    val spotify get() = spotifyS.value
    val showMusic get() = showMusicS.value
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TileView(t: Tile, env: TileEnv, editing: Boolean, onLongPress: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    // Pressed state straight from the touch-down (Initial pass), not from clickable: inside the
    // pager clickable reports "pressed" ~100 ms late, after the PC has already reacted.
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier
            .then(
                if (editing) Modifier
                else Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        pressed = true
                        waitForUpOrCancellation(pass = PointerEventPass.Initial)
                        pressed = false
                    }
                },
            )
            .glass(env.haze, env.simpleGlass || !t.glass, parseColor(t.color), pressed)
            .then(
                if (editing) Modifier
                else Modifier.combinedClickable(interaction, indication = null, onLongClick = if (t.toggle == "ptt") null else onLongPress) {
                    if (env.connected && (t.type == "button" || (t.type == "toggle" && t.toggle != "ptt"))) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        env.onRun(t)
                    }
                },
            ),
    ) {
        // Push-to-talk follows the finger: down = mic on, up / cancel = off.
        if (t.type == "toggle" && t.toggle == "ptt" && !editing) {
            LaunchedEffect(pressed) {
                if (pressed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                env.ext.onPtt(pressed && env.connected)
            }
        }
        TileContent(t, env, editing, pressed)
    }
}

/** What a tile draws (also used for the items of a Smart Stack). */
@Composable
fun TileContent(t: Tile, env: TileEnv, editing: Boolean, pressed: Boolean) {
    when (t.type) {
        "button" -> ButtonTile(t, env)
        "toggle" -> if (t.toggle == "ptt") PttTile(t, env, pressed) else ToggleTile(t, env)
        "volume" -> VolumeTile(t, env, editing)
        "info" -> InfoTile(t, env, editing)
        "stack" -> StackTile(t, env, editing)
    }
}

// ------------------------------------------------------------------ buttons

@Composable
fun TileIcon(ref: IconRef?, env: TileEnv, size: androidx.compose.ui.unit.Dp, fallback: String) {
    val img = ref?.takeIf { it.remote }?.let { env.icons[it.key] }
    val vec = ref?.takeIf { !it.remote }?.name?.let { DeskIcons.builtin[it] }
    when {
        img != null -> Image(img, null, Modifier.size(size).clip(RoundedCornerShape(size / 5)), contentScale = ContentScale.Fit)
        vec != null -> Icon(vec, null, tint = Color.White, modifier = Modifier.size(size))
        else -> Box(Modifier.size(size).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Text(fallback.take(1).uppercase(), color = Color.White, fontSize = (size.value * 0.45f).sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun ButtonTile(t: Tile, env: TileEnv) {
    val img = t.icon?.takeIf { it.remote && it.kind == "file" }?.let { env.icons[it.key] }
    // Game covers (tall images) fill the tile, everything else is a centered icon.
    if (img != null && img.height > img.width) {
        Box(Modifier.fillMaxSize()) {
            Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (t.showLabel) {
                Box(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f))))
                        .padding(10.dp),
                ) { Text(t.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2) }
            }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(10.dp)) {
        val iconSize = (minOf(maxWidth, maxHeight) * if (t.showLabel) 0.52f else 0.62f).coerceAtMost(96.dp)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            TileIcon(t.icon, env, iconSize, t.title)
            if (t.showLabel) {
                Spacer(Modifier.height(6.dp))
                Text(t.title, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun ToggleTile(t: Tile, env: TileEnv) {
    val a = env.state?.audio
    val (on, icon, label) = when (t.toggle) {
        "mic" -> Triple(a?.mic == true, if (a?.mic == true) DeskIcons.MicOff else DeskIcons.Mic, if (a?.mic == true) L.tr("Микрофон выкл", "Mic off") else L.tr("Микрофон вкл", "Mic on"))
        else -> Triple(a?.mute == true, if (a?.mute == true) DeskIcons.Mute else DeskIcons.VolumeUp, if (a?.mute == true) L.tr("Звук выкл", "Sound off") else L.tr("Звук вкл", "Sound on"))
    }
    Box(Modifier.fillMaxSize().background(if (on) Red.copy(alpha = 0.35f) else Color.Transparent)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(10.dp)) {
            val s = (minOf(maxWidth, maxHeight) * 0.45f).coerceAtMost(72.dp)
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(icon, null, tint = Color.White, modifier = Modifier.size(s))
                if (t.showLabel) {
                    Spacer(Modifier.height(6.dp))
                    Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ volume

@Composable
private fun VolumeTile(t: Tile, env: TileEnv, editing: Boolean) {
    val a = env.state?.audio
    if (t.volumeTarget == "apps" && t.vertical) {
        Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(t.title.ifBlank { L.tr("Микшер", "Mixer") }, color = Muted, fontSize = 12.sp)
            // A plain row (no scrolling): a horizontal swipe over the mixer still turns the page.
            // As many columns as fit; if there are more apps, those playing right now win.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val fit = (maxWidth / 62.dp).toInt().coerceAtLeast(1)
                val all = a?.apps.orEmpty()
                val apps = if (all.size < fit) all else all.sortedByDescending { it.active }.take(fit - 1)
                // Columns share the width up to 96 dp each and sit centred, so a wide tile has no empty half.
                val n = apps.size + 1
                val colW = ((maxWidth - 4.dp * (n - 1)) / n).coerceAtMost(96.dp)
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                    VerticalVolume(L.tr("Общая", "Master"), a?.vol ?: 0f, a?.mute == true, enabled = !editing && env.connected, modifier = Modifier.width(colW).fillMaxHeight(),
                        onMute = { env.onToggle("mute") }) { env.onVolume("master", it) }
                    apps.forEach { app ->
                        androidx.compose.runtime.key(app.id) {
                            VerticalVolume(app.name, app.vol, app.mute, enabled = !editing, modifier = Modifier.width(colW).fillMaxHeight(),
                                onMute = { env.onToggle("app:${app.id}") }) { env.onVolume(app.id, it) }
                        }
                    }
                }
            }
        }
        return
    }
    if (t.volumeTarget == "apps") {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Text(t.title.ifBlank { L.tr("Микшер", "Mixer") }, color = Muted, fontSize = 12.sp)
            // Only whole rows (a row is ~46 dp: name line + slider), like the processes tile; no scrolling,
            // so a half-visible row never appears. With more apps than fit, those playing right now win.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val fit = (maxHeight.value / 46f).toInt().coerceAtLeast(1)
                val all = a?.apps.orEmpty()
                val apps = if (all.size <= fit) all else all.sortedByDescending { it.active }.take(fit)
                Column(Modifier.fillMaxSize()) {
                    apps.forEach { app ->
                        androidx.compose.runtime.key(app.id) {
                            Box(Modifier.height(46.dp), contentAlignment = Alignment.Center) {
                                VolumeRow(app.name, app.vol, app.mute, enabled = !editing, onMute = { env.onToggle("app:${app.id}") }) { env.onVolume(app.id, it) }
                            }
                        }
                    }
                }
            }
        }
        return
    }
    val target = t.volumeTarget ?: "master"
    val app = a?.apps?.firstOrNull { it.id == target }
    val (name, vol, mute) = when {
        target == "master" -> Triple(t.title.ifBlank { L.tr("Громкость", "Volume") }, a?.vol ?: 0f, a?.mute == true)
        app != null -> Triple(app.name, app.vol, app.mute)
        else -> Triple(t.title, 0f, false)
    }
    if (t.vertical) {
        VerticalVolume(name, vol, mute, enabled = !editing && env.connected, modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 8.dp),
            onMute = { env.onToggle(if (target == "master") "mute" else "app:$target") }) { env.onVolume(target, it) }
        return
    }
    Box(Modifier.fillMaxSize().padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        VolumeRow(name, vol, mute, enabled = !editing && env.connected,
            onMute = { env.onToggle(if (target == "master") "mute" else "app:$target") }) { env.onVolume(target, it) }
    }
}

/**
 * Vertical fader: drag or tap anywhere on the bar (bottom = 0, top = 100 %). Like [VolumeRow] it
 * follows the PC value unless the finger is on it and sends at most every 80 ms.
 */
@Composable
private fun VerticalVolume(name: String, pcValue: Float, muted: Boolean, enabled: Boolean, modifier: Modifier, onMute: () -> Unit, onSet: (Float) -> Unit) {
    var local by remember { mutableFloatStateOf(-1f) }
    var lastSent by remember { mutableLongStateOf(0L) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    val shown = if (local >= 0 && SystemClock.elapsedRealtime() - lastTouch < 2_500) local else pcValue
    fun set(v: Float, final: Boolean) {
        local = v.coerceIn(0f, 1f)
        lastTouch = SystemClock.elapsedRealtime()
        if (final || lastTouch - lastSent > 80) { lastSent = lastTouch; onSet(local) }
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("${(shown * 100).toInt()}%", color = Muted, fontSize = 11.sp, maxLines = 1)
        Spacer(Modifier.height(4.dp))
        BoxWithConstraints(
            Modifier.weight(1f).width(36.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.14f))
                .then(
                    if (!enabled) Modifier
                    else Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            set(1f - down.position.y / size.height, false)
                            while (true) {
                                val e = awaitPointerEvent()
                                val c = e.changes.firstOrNull() ?: break
                                if (!c.pressed) { set(1f - c.position.y / size.height, true); break }
                                c.consume()
                                set(1f - c.position.y / size.height, false)
                            }
                        }
                    },
                ),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(shown.coerceIn(0f, 1f)).background(if (muted) Red.copy(alpha = 0.6f) else Color.White.copy(alpha = 0.85f)))
        }
        Spacer(Modifier.height(4.dp))
        Icon(if (muted) DeskIcons.Mute else DeskIcons.VolumeUp, null, tint = if (muted) Red else Color.White,
            modifier = Modifier.size(26.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onMute).padding(3.dp))
        Text(name, color = Color.White, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private val sliderColors @Composable get() = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(alpha = 0.2f))

/** Slider that follows the PC value unless the finger is on it; sends at most every 80 ms. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun VolumeRow(name: String, pcValue: Float, muted: Boolean, enabled: Boolean, onMute: () -> Unit, onSet: (Float) -> Unit) {
    var local by remember { mutableFloatStateOf(-1f) }
    var lastSent by remember { mutableLongStateOf(0L) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    val shown = if (local >= 0 && SystemClock.elapsedRealtime() - lastTouch < 2_500) local else pcValue
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(if (muted) DeskIcons.Mute else DeskIcons.VolumeUp, null, tint = if (muted) Red else Color.White,
            modifier = Modifier.size(28.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onMute).padding(3.dp))
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Row {
                Text(name, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("${(shown * 100).toInt()}%", color = Muted, fontSize = 12.sp)
            }
            Slider(
                value = shown,
                enabled = enabled,
                onValueChange = {
                    local = it
                    lastTouch = SystemClock.elapsedRealtime()
                    if (lastTouch - lastSent > 80) { lastSent = lastTouch; onSet(it) }
                },
                onValueChangeFinished = { if (local >= 0) onSet(local) },
                colors = sliderColors,
                modifier = Modifier.height(28.dp),
                // Round thumb on a gapless track: the default M3 bar thumb sticks out past the track end at 100 %.
                thumb = { Box(Modifier.size(18.dp).clip(CircleShape).background(if (enabled) Color.White else Muted)) },
                track = { SliderDefaults.Track(sliderState = it, colors = sliderColors, enabled = enabled, thumbTrackGapSize = 0.dp, drawStopIndicator = null, modifier = Modifier.height(6.dp)) },
            )
        }
    }
}

// ------------------------------------------------------------------ info tiles

@Composable
private fun InfoTile(t: Tile, env: TileEnv, editing: Boolean) {
    val s = env.state
    when (t.info) {
        "sessions" -> SessionsTile(t, env)
        "phone" -> PhoneTile(t, env)
        "command" -> CommandTile(t, env)
        "procs" -> ProcsTile(t, env, editing)
        "net" -> NetTile(t, env)
        "lyrics" -> LyricsTile(t, env)
        "clock" -> ClockTile()
        "claude" -> ClaudeTile(s?.claude)
        "headset" -> BatteryTile(t.title.ifBlank { L.tr("Наушники", "Headphones") }, DeskIcons.Headphones, s?.headset)
        "mouse" -> BatteryTile(t.title.ifBlank { L.tr("Мышь", "Mouse") }, DeskIcons.Mouse, s?.mouse)
        "battery" -> {
            val d = s?.devs?.firstOrNull { it.id == t.device }
            val icon = when (d?.kind) { "mouse" -> DeskIcons.Mouse; else -> DeskIcons.Headphones }
            BatteryTile(t.title.ifBlank { d?.name ?: L.tr("Заряд", "Battery") }, icon, d?.battery)
        }
        "cpu" -> {
            val pc = s?.pc
            Metric("CPU", pc?.let { "${it.cpu.toInt()}%" }, pc?.cpuTemp?.let { "${it.toInt()} °C" } ?: L.tr("загрузка", "load"),
                pc?.let { (it.cpu / 100).toFloat() }, pc?.let { loadColor(it.cpu) }, if (t.w >= 2 || t.h >= 2) env.history.cpu else null, t.vertical)
        }
        "gpu" -> {
            val g = s?.pc?.gpu
            Metric("GPU", g?.let { "${it.util}%" }, g?.let { gpuSub(it) },
                g?.let { it.util / 100f }, g?.let { loadColor(it.util.toDouble()) }, if (t.w >= 2 || t.h >= 2) env.history.gpu else null, t.vertical)
        }
        "ram" -> {
            val r = s?.pc?.takeIf { it.ramTotal > 0 }
            Metric("RAM", r?.let { "${it.ramUsed * 100 / it.ramTotal}%" }, r?.let { L.tr("${gb(it.ramUsed)} / ${gb(it.ramTotal)} ГБ", "${gb(it.ramUsed)} / ${gb(it.ramTotal)} GB") },
                r?.let { it.ramUsed.toFloat() / it.ramTotal }, r?.let { loadColor(it.ramUsed * 100.0 / it.ramTotal) }, null, t.vertical)
        }
        else -> Metric(t.title, null, null, null, null, null)
    }
}

/** "65 °C · 3.1/8.0 ГБ"; integrated GPU without a sensor: "общая 1.4 ГБ". */
private fun gpuSub(g: GpuInfo): String = listOfNotNull(
    g.temp?.let { "$it °C" },
    if (g.shared) L.tr("общая ${gb(g.vramUsed)} ГБ", "shared ${gb(g.vramUsed)} GB") else if (g.vramTotal > 0) L.tr("${gb(g.vramUsed)}/${gb(g.vramTotal)} ГБ", "${gb(g.vramUsed)}/${gb(g.vramTotal)} GB") else null,
).joinToString(" · ")

/**
 * True when this PC has nothing for the tile (no such battery device, no GPU): it is hidden
 * outside the editor. Unknown yet (not connected, no data) counts as available.
 */
fun Tile.unavailable(s: DeskState?): Boolean {
    if (type != "info" || s == null) return false
    return when (info) {
        "headset" -> s.headset == null
        "mouse" -> s.mouse == null
        "battery" -> s.devs.none { it.id == device }
        "gpu" -> s.pc != null && s.pc.gpu == null
        else -> false
    }
}

@Composable
private fun Metric(label: String, value: String?, sub: String?, progress: Float?, color: Color?, graph: List<Float>?, vertical: Boolean = false) {
    if (vertical) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(label, color = Muted, fontSize = 12.sp, maxLines = 1)
            Text(value ?: "—", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            if (graph != null && graph.size > 2) Sparkline(graph, color ?: Blue, Modifier.weight(1f).fillMaxWidth().padding(vertical = 6.dp))
            else Spacer(Modifier.weight(1f))
            if (!sub.isNullOrEmpty()) Text(sub, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Bar(progress, color ?: Muted)
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Muted, fontSize = 12.sp, maxLines = 1)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value ?: "—", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            if (graph != null && graph.size > 2) {
                Spacer(Modifier.width(10.dp))
                Sparkline(graph, color ?: Blue, Modifier.weight(1f).height(34.dp))
            }
        }
        Column {
            if (!sub.isNullOrEmpty()) Text(sub, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Bar(progress, color ?: Muted)
        }
    }
}

@Composable
private fun Sparkline(values: List<Float>, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val n = values.size
        if (n < 2) return@Canvas
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = size.width * i / (n - 1)
            val y = size.height * (1f - (v / 100f).coerceIn(0f, 1f))
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val fill = Path().apply { addPath(path); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.35f), Color.Transparent)))
        drawPath(path, color, style = Stroke(width = 2.dp.toPx()))
    }
}

/** 45 -> "45 мин", 200 -> "3 ч 20 мин", 1180 -> "20 ч", 3000 -> "2 дн" (same as the PC tray). */
internal fun etaText(min: Int): String = when {
    min < 60 -> L.tr("$min мин", "$min min")
    min < 600 && min % 60 >= 5 -> L.tr("${min / 60} ч ${min % 60} мин", "${min / 60} h ${min % 60} min")
    min < 2880 -> L.tr("${(min + 30) / 60} ч", "${(min + 30) / 60} h")
    else -> L.tr("${(min + 720) / 1440} дн", "${(min + 720) / 1440} d")
}

@Composable
private fun BatteryTile(label: String, icon: ImageVector, d: DevBattery?) {
    val pct = d?.pct
    val sub = when {
        d == null -> ""
        pct == null -> L.tr("нет связи", "no connection")
        d.charging -> L.tr("заряжается", "charging")
        !d.online -> L.tr("спит", "asleep")
        d.etaMin != null -> L.tr("ещё ≈ ${etaText(d.etaMin)}", "≈ ${etaText(d.etaMin)} left")
        else -> ""
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Muted, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            Text(label, color = Muted, fontSize = 12.sp, maxLines = 1)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(pct?.let { "$it%" } ?: "—", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            if (d?.charging == true) Icon(DeskIcons.Bolt, null, tint = Green, modifier = Modifier.padding(start = 4.dp).size(22.dp))
        }
        Column {
            if (sub.isNotEmpty()) Text(sub, color = Muted, fontSize = 11.sp)
            Spacer(Modifier.height(4.dp))
            Bar(pct?.let { it / 100f }, pct?.let { levelColor(it, d.charging) } ?: Muted)
        }
    }
}

@Composable
private fun ClaudeTile(c: ClaudeLimits?) {
    val now by produceState(Instant.now()) { while (true) { delay(30_000); value = Instant.now() } }
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Text("Claude", color = Muted, fontSize = 12.sp)
        if (c?.five == null && c?.week == null) {
            Text(c?.error ?: "—", color = Muted, fontSize = 12.sp, maxLines = 3)
        } else {
            LimitRow(L.tr("5 ч", "5 h"), c.five, now)
            LimitRow(L.tr("Неделя", "Week"), c.week, now)
        }
    }
}

@Composable
private fun LimitRow(label: String, l: LimitInfo?, now: Instant) {
    Column {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(5.dp))
            Text(l?.let { "${it.pct.toInt()}%" } ?: "—", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(6.dp))
            Text(resetText(l?.resetsAt, now), color = Muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(2.dp))
        Bar(l?.let { (it.pct / 100).toFloat() }, l?.let { limitColor(it.pct) } ?: Muted)
    }
}

private val clockFmt = DateTimeFormatter.ofPattern("HH:mm")
private val dateFmt get() = DateTimeFormatter.ofPattern("EEEE, d MMMM", L.locale)

@Composable
fun ClockTile() {
    val now by produceState(LocalTime.now()) { while (true) { value = LocalTime.now(); delay(1_000L - System.currentTimeMillis() % 1_000L) } }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(now.format(clockFmt), color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold)
        Text(java.time.LocalDate.now().format(dateFmt), color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun LyricsTile(t: Tile, env: TileEnv) {
    if (!env.showMusic) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(L.tr("Музыка выключена в настройках", "Music is turned off in settings"), color = Muted, fontSize = 13.sp) }
        return
    }
    val track = env.track
    val shown = (env.lyrics as? LyricsState.Ready)?.lyrics?.takeIf { it is Lyrics.Synced || it is Lyrics.Plain }
    Column(Modifier.fillMaxSize().padding(14.dp)) {
        if (track != null) {
            Text(track.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (shown != null) {
                LyricsText(shown, env.position, offsetMs = 0, textScale = env.textScale * (if (t.w >= 3) 0.8f else 0.62f), onSeek = env.onSeek)
            } else {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    SpinningCover(track?.art, env.playback?.isPlaying == true, Modifier.fillMaxHeight(0.8f))
                    Spacer(Modifier.width(12.dp))
                    Text(caption(track, env.lyrics, env.spotify), color = Muted, fontSize = 13.sp)
                }
            }
        }
    }
}

private fun caption(track: TrackInfo?, lyrics: LyricsState, spotify: SpotifyLink): String = when {
    spotify == SpotifyLink.NotLoggedIn -> L.tr("Включи музыку на телефоне\nили подключи Spotify в настройках", "Play music on the phone\nor connect Spotify in the settings")
    spotify == SpotifyLink.Offline && track == null -> L.tr("Нет интернета", "No internet")
    track == null -> L.tr("Ничего не играет", "Nothing playing")
    lyrics is LyricsState.Loading -> L.tr("Ищу текст…", "Looking for lyrics…")
    lyrics is LyricsState.Ready -> when (lyrics.lyrics) {
        Lyrics.Instrumental -> L.tr("Инструментал", "Instrumental")
        Lyrics.NotFound -> L.tr("Текст не найден", "Lyrics not found")
        is Lyrics.Error -> L.tr("Нет сети для текста", "No network for lyrics")
        else -> ""
    }
    else -> ""
}

@Composable
fun Bar(progress: Float?, color: Color) {
    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = 0.14f))) {
        if (progress != null) Box(Modifier.fillMaxWidth(progress.coerceIn(0.02f, 1f)).fillMaxHeight().background(color))
    }
}

fun gb(bytes: Long): String = String.format(Locale.US, "%.1f", bytes / 1_073_741_824.0)

fun levelColor(pct: Int, charging: Boolean): Color = when {
    charging -> Blue
    pct <= 20 -> Red
    pct <= 50 -> Yellow
    else -> Green
}

fun loadColor(pct: Double): Color = when {
    pct >= 90 -> Red
    pct >= 70 -> Yellow
    else -> Blue
}

fun limitColor(pct: Double): Color = when {
    pct >= 90 -> Red
    pct >= 70 -> Yellow
    else -> Orange
}

fun resetText(at: Instant?, now: Instant): String {
    if (at == null) return ""
    val left = Duration.between(now, at)
    if (left.isNegative || left.isZero) return L.tr("сброс…", "resetting…")
    val h = left.toHours()
    val m = left.toMinutes() % 60
    return when {
        h >= 48 -> L.tr("${(h + 12) / 24} д", "${(h + 12) / 24}d")
        h >= 24 -> L.tr("1 д ${h % 24} ч", "1d ${h % 24}h")
        h > 0 -> L.tr("$h ч $m м", "${h}h ${m}m")
        else -> L.tr("${m.coerceAtLeast(1)} мин", "${m.coerceAtLeast(1)} min")
    }
}

@Suppress("unused")
private val unusedOffset = Offset.Zero
