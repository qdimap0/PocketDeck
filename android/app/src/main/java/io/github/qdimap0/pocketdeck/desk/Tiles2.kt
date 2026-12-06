package io.github.qdimap0.pocketdeck.desk

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Locale
import io.github.qdimap0.pocketdeck.L

/** Live data and callbacks for the newer tiles. */
@Stable
class DeskExt(
    private val batteryS: State<PhoneBattery?>,
    private val procsS: State<List<ProcItem>>,
    private val layoutS: State<Layout?>,
    val onPtt: (Boolean) -> Unit,
    val onDictate: () -> Unit,
    val onDecide: (PermRequest, Boolean) -> Unit,
    val onKill: (ProcItem) -> Unit,
    val wantProcs: () -> Unit,
) {
    val battery get() = batteryS.value
    val procs get() = procsS.value
    val layout get() = layoutS.value
}

private fun header(text: String) = text

@Composable
private fun TileHeader(text: String) = Text(header(text), color = Muted, fontSize = 12.sp, maxLines = 1)

// ------------------------------------------------------------------ Claude Code sessions

@Composable
fun SessionsTile(t: Tile, env: TileEnv) {
    val s = env.state?.sessions
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp)) {
        TileHeader(t.title.ifBlank { "Claude Code" })
        Spacer(Modifier.height(4.dp))
        when {
            env.state == null -> Hint("—")
            s == null -> Hint(L.tr("Включи «Сессии Claude Code на телефоне» в меню трея на ПК", "Turn on “Claude Code sessions on phone” in the PC tray menu"))
            s.list.isEmpty() && s.pending.isEmpty() -> Hint(L.tr("Нет активных сессий", "No active sessions"))
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(s.pending, key = { "p" + it.id }) { r -> PermCard(r, env) }
                items(s.list, key = { it.id }) { c -> SessionRow(c) }
            }
        }
    }
}

/** Empty-state text centred in the rest of the tile (not stuck to the top with a blank area below). */
@Composable
private fun ColumnScope.Hint(text: String) {
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(text, color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun PermCard(r: PermRequest, env: TileEnv) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background((if (r.danger) Red else Yellow).copy(alpha = 0.18f)).padding(8.dp)) {
        Text("${r.project} · ${r.tool}${if (r.danger) L.tr(" · опасно", " · dangerous") else ""}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        if (r.summary.isNotBlank()) Text(r.summary, color = Color.White, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 3, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallChip(L.tr("Разрешить", "Allow")) { env.ext.onDecide(r, true) }
            SmallChip(L.tr("Запретить", "Deny")) { env.ext.onDecide(r, false) }
        }
    }
}

@Composable
private fun SessionRow(c: ClaudeSession) {
    val (color, label) = when (c.status) {
        "working" -> Blue to L.tr("работает", "working")
        "waiting" -> Yellow to L.tr("ждёт тебя", "waiting for you")
        else -> Green to L.tr("закончил", "done")
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(c.project.ifBlank { L.tr("сессия", "session") }, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.message.isNotBlank()) Text(c.message, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(label, color = color, fontSize = 11.sp)
    }
}

// ------------------------------------------------------------------ phone battery

@Composable
fun PhoneTile(t: Tile, env: TileEnv) {
    val b = env.ext.battery
    val longFull = b?.fullSinceMs?.let { android.os.SystemClock.elapsedRealtime() - it > PhoneBattery.FULL_WARN_MS } == true
    val hot = (b?.temp ?: 0f) >= PhoneBattery.HOT_C
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
        TileHeader(t.title.ifBlank { L.tr("Телефон", "Phone") })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(b?.let { "${it.pct}%" } ?: "—", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            if (b?.plugged == true) Icon(DeskIcons.Bolt, null, tint = Green, modifier = Modifier.padding(start = 4.dp).size(22.dp))
        }
        Column {
            Text(
                when {
                    b == null -> ""
                    hot -> String.format(Locale.US, L.tr("%.0f °C — горячий!", "%.0f °C — hot!"), b.temp)
                    longFull -> L.tr("давно на 100% — включи ограничение заряда", "at 100% for long — turn on the charge limit")
                    else -> String.format(Locale.US, "%.0f °C", b.temp)
                },
                color = if (hot || longFull) Yellow else Muted, fontSize = 11.sp, maxLines = 2,
            )
            Spacer(Modifier.height(4.dp))
            Bar(b?.let { it.pct / 100f }, b?.let { levelColor(it.pct, it.plugged) } ?: Muted)
        }
    }
}

// ------------------------------------------------------------------ PowerShell command output

@Composable
fun CommandTile(t: Tile, env: TileEnv) {
    val cmd = env.ext.layout?.commands?.firstOrNull { it.id == t.command }
    val out = t.command?.let { env.state?.cmds?.get(it) }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp)) {
        TileHeader(t.title.ifBlank { cmd?.title ?: L.tr("Команда", "Command") })
        Spacer(Modifier.height(4.dp))
        val text = when {
            t.command == null -> L.tr("Выбери команду в редакторе плитки", "Pick a command in the tile editor")
            cmd == null && env.ext.layout != null -> L.tr("Команды «${t.command}» нет в layout.json на ПК", "No command “${t.command}” in layout.json on the PC")
            out == null -> "…"
            else -> out.out.ifBlank { L.tr("(пусто)", "(empty)") }
        }
        val big = text.length <= 18 && !text.contains('\n')
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text(
                text, color = if (out?.ok == false) Red else Color.White,
                fontSize = if (big) 26.sp else 12.sp, fontWeight = if (big) FontWeight.Bold else FontWeight.Normal,
                fontFamily = if (big) FontFamily.Default else FontFamily.Monospace,
            )
        }
    }
}

// ------------------------------------------------------------------ top processes

@Composable
fun ProcsTile(t: Tile, env: TileEnv, editing: Boolean) {
    LaunchedEffect(editing) {
        if (editing) return@LaunchedEffect
        while (true) { env.ext.wantProcs(); delay(2_000) }
    }
    val list = env.ext.procs
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp)) {
        TileHeader(t.title.ifBlank { L.tr("Процессы", "Processes") })
        Spacer(Modifier.height(4.dp))
        if (list.isEmpty()) Text("…", color = Muted)
        // Plain column (not lazy): the order changes every few seconds and must always start at the top.
        // As many rows as fit (a row is ~22 dp with its gap), so the last one is never cut in half.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val rows = ((maxHeight.value + 4f) / 24f).toInt().coerceIn(1, 8)
        val showMem = maxWidth >= 220.dp
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            list.take(rows).forEach { p ->
                Row(Modifier.height(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(p.name + if (p.count > 1) " (${p.count})" else "", color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(String.format(Locale.US, "%.1f%%", p.cpu), color = loadColor(p.cpu), fontSize = 12.sp, modifier = Modifier.width(48.dp), textAlign = TextAlign.End)
                    if (showMem) Text(mb(p.mem), color = Muted, fontSize = 11.sp, modifier = Modifier.width(62.dp), textAlign = TextAlign.End)
                    if (!p.protected && !editing) {
                        Text("×", color = Red, fontSize = 18.sp, modifier = Modifier.padding(start = 6.dp).clip(CircleShape).clickable { env.ext.onKill(p) }.padding(horizontal = 6.dp, vertical = 2.dp))
                    } else Spacer(Modifier.width(26.dp))
                }
            }
        }
        }
    }
}

// ------------------------------------------------------------------ network

@Composable
fun NetTile(t: Tile, env: TileEnv) {
    val n = env.state?.net
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
        TileHeader(t.title.ifBlank { L.tr("Сеть", "Network") })
        Column {
            Text("↓ " + (n?.let { speed(it.down) } ?: "—"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text("↑ " + (n?.let { speed(it.up) } ?: "—"), color = Color.White, fontSize = 12.sp, maxLines = 1)
        }
        Text(
            when { n == null -> ""; n.ping == null -> L.tr("пинг: нет ответа", "ping: no reply"); else -> L.tr("пинг ${n.ping} мс", "ping ${n.ping} ms") },
            color = when { n?.ping == null -> Muted; n.ping > 100 -> Yellow; else -> Green }, fontSize = 11.sp,
        )
    }
}

// ------------------------------------------------------------------ push-to-talk

@Composable
fun PttTile(t: Tile, env: TileEnv, pressed: Boolean) {
    Box(Modifier.fillMaxSize().background(if (pressed) Green.copy(alpha = 0.45f) else Color.Transparent)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(10.dp)) {
            val s = (minOf(maxWidth, maxHeight) * 0.45f).coerceAtMost(72.dp)
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(if (pressed) DeskIcons.Mic else DeskIcons.MicOff, null, tint = Color.White, modifier = Modifier.size(s))
                if (t.showLabel) {
                    Spacer(Modifier.height(6.dp))
                    Text(if (pressed) L.tr("Говори…", "Speak…") else t.title.ifBlank { L.tr("Держи и говори", "Hold and speak") }, color = Color.White, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Smart Stack

@Composable
fun StackTile(t: Tile, env: TileEnv, editing: Boolean) {
    val items = t.items
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(L.tr("Пустой стек", "Empty stack"), color = Muted, fontSize = 12.sp) }
        return
    }
    val pager = rememberPagerState(pageCount = { items.size })
    Box(Modifier.fillMaxSize()) {
        val dots: @Composable () -> Unit = {
            items.indices.forEach { i ->
                Box(Modifier.size(if (i == pager.currentPage) 5.dp else 4.dp).clip(CircleShape).background(Color.White.copy(alpha = if (i == pager.currentPage) 0.9f else 0.3f)))
            }
        }
        if (t.orientation == "h") {
            HorizontalPager(state = pager, userScrollEnabled = !editing, modifier = Modifier.fillMaxSize(), key = { items[it].id }) { i ->
                TileContent(items[i].copy(w = t.w, h = t.h, orientation = "auto"), env, editing, pressed = false)
            }
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) { dots() }
        } else {
            VerticalPager(state = pager, userScrollEnabled = !editing, modifier = Modifier.fillMaxSize(), key = { items[it].id }) { i ->
                TileContent(items[i].copy(w = t.w, h = t.h, orientation = "auto"), env, editing, pressed = false)
            }
            Column(Modifier.align(Alignment.CenterEnd).padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) { dots() }
        }
    }
}
