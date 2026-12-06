package io.github.qdimap0.pocketdeck.desk

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import io.github.qdimap0.pocketdeck.L
import io.github.qdimap0.pocketdeck.ui.Clock
import io.github.qdimap0.pocketdeck.ui.rememberPlaybackPosition
import kotlin.math.roundToInt

private val SHIFTS = listOf(0 to 0, 2 to 0, 2 to 2, 0 to 2, -2 to 2, -2 to 0, -2 to -2, 0 to -2, 2 to -2)

@Composable
fun DeskScreen(vm: DeskViewModel, onDimmed: (Boolean) -> Unit) {
    val status by vm.link.status.collectAsStateWithLifecycle()
    when (val s = status) {
        LinkStatus.NotPaired -> PairScreen(vm, revokedFrom = null)
        is LinkStatus.Revoked -> PairScreen(vm, revokedFrom = s.pc)
        else -> DeskMain(vm, status, onDimmed)
    }
}

@Composable
private fun DeskMain(vm: DeskViewModel, status: LinkStatus, onDimmed: (Boolean) -> Unit) {
    val layout by vm.layout.collectAsStateWithLifecycle()
    val profileId by vm.profileId.collectAsStateWithLifecycle()
    val editing by vm.editing.collectAsStateWithLifecycle()
    // Live data stays in State objects (not `by`): this screen doesn't recompose on every PC push,
    // only the tiles that read the values do.
    val stateS = vm.link.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val iconsS = vm.icons.images.collectAsStateWithLifecycle()
    val historyS = vm.history.collectAsStateWithLifecycle()
    val trackS = vm.track.collectAsStateWithLifecycle()
    val playbackS = vm.playback.collectAsStateWithLifecycle()
    val lyricsS = vm.lyrics.collectAsStateWithLifecycle()
    val spotifyS = vm.spotify.collectAsStateWithLifecycle()
    val accent by vm.accent.collectAsStateWithLifecycle()
    val wallpaper by vm.wallpaper.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val canWake by vm.link.canWake.collectAsStateWithLifecycle()
    val batteryS = vm.battery.collectAsStateWithLifecycle()
    val procsS = vm.procs.collectAsStateWithLifecycle()
    val notices by vm.notices.collectAsStateWithLifecycle()
    val pendingSwitch by vm.pendingSwitch.collectAsStateWithLifecycle()
    val goTo by vm.goTo.collectAsStateWithLifecycle()
    val layoutS = vm.layout.collectAsStateWithLifecycle()
    val position = rememberPlaybackPosition(playbackS.value)
    val connected = status is LinkStatus.Connected
    val haze = remember { HazeState() }

    val profile = layout?.profile(profileId)
    LaunchedEffect(profile, connected) {
        if (connected) profile?.pages?.forEach { p -> p.tiles.forEach { vm.icons.request(it.icon) } }
    }

    // Anti burn-in: 2 px walk every 2 minutes.
    val shift by produceState(IntOffset.Zero) {
        var i = 0
        while (true) { delay(120_000); i = (i + 1) % SHIFTS.size; value = IntOffset(SHIFTS[i].first, SHIFTS[i].second) }
    }
    // Last touch is a plain value (not State): touches during a swipe must not recompose the screen.
    val lastTouch = remember { LongArray(1) { SystemClock.elapsedRealtime() } }
    var idle by remember { mutableStateOf(false) }
    LaunchedEffect(settings.idleEnabled, settings.idleMinutes, editing, idle) {
        if (idle) return@LaunchedEffect
        onDimmed(false)
        if (!settings.idleEnabled || editing) return@LaunchedEffect
        while (true) {
            val left = lastTouch[0] + settings.idleMinutes * 60_000L - SystemClock.elapsedRealtime()
            if (left <= 0) { idle = true; onDimmed(true); break }
            delay(left)
        }
    }

    var showSettings by remember { mutableStateOf(false) }
    var addingPc by remember { mutableStateOf(false) }
    val notice by vm.link.notice.collectAsStateWithLifecycle()
    var editTile by remember { mutableStateOf<Pair<String, Tile>?>(null) } // pageId to tile
    var addAt by remember { mutableStateOf<Triple<String, Int, Int>?>(null) } // pageId, x, y
    var pageDialog by remember { mutableStateOf<Page?>(null) }
    var profileDialog by remember { mutableStateOf<Profile?>(null) }
    var confirmPower by remember { mutableStateOf<Tile?>(null) }
    var confirmKill by remember { mutableStateOf<ProcItem?>(null) }
    /** Permission prompts the user sent to the PC ("Решу на ПК"). */
    val laterPerms = remember { mutableStateListOf<String>() }
    val context = LocalContext.current
    val dictate = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(vm::typeText)
    }
    fun startDictation() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, L.tr("Говори — текст напечатается на ПК", "Speak — the text will be typed on the PC"))
        runCatching { dictate.launch(i) }.onFailure { android.widget.Toast.makeText(context, L.tr("На телефоне нет распознавания речи (нужно приложение Google)", "No speech recognition on this phone (needs the Google app)"), android.widget.Toast.LENGTH_LONG).show() }
    }
    val ext = remember {
        DeskExt(
            batteryS = batteryS, procsS = procsS, layoutS = layoutS,
            onPtt = vm::ptt,
            onDictate = { startDictation() },
            // A dangerous "allow" from the tile opens the full prompt (second tap there).
            onDecide = { r, allow -> if (allow && r.danger) laterPerms.remove(r.id) else vm.decide(r.id, allow) },
            onKill = { confirmKill = it },
            wantProcs = vm::wantProcs,
        )
    }

    val connectedS = rememberUpdatedState(connected)
    val simpleGlassS = rememberUpdatedState(settings.simpleGlass)
    val showMusicS = rememberUpdatedState(settings.showMusic)
    val env = remember(position) {
        TileEnv(
            stateS = stateS, connectedS = connectedS, iconsS = iconsS, historyS = historyS, haze = haze,
            simpleGlassS = simpleGlassS, trackS = trackS, playbackS = playbackS,
            position = position, lyricsS = lyricsS, spotifyS = spotifyS, showMusicS = showMusicS, textScale = vm.textScale,
            onRun = { t ->
                when (t.action?.optString("kind")) {
                    "power" -> confirmPower = t
                    "dictate" -> startDictation()
                    else -> vm.runTile(t)
                }
            },
            onVolume = vm::setVolume,
            onToggle = { vm.toggle(it) },
            onSeek = vm::seek,
            ext = ext,
        )
    }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) { awaitPointerEvent(PointerEventPass.Initial); lastTouch[0] = SystemClock.elapsedRealtime() }
                }
            },
    ) {
        Background(
            wallpaper = if (settings.useWallpaper) wallpaper else null,
            cover = if (settings.showMusic) trackS.value?.art else null,
            accent = Color(accent),
            parallax = settings.parallax,
            modifier = Modifier.fillMaxSize().hazeSource(haze),
        )
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout).offset { shift }
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            TopBar(
                layout = layout, profileId = profile?.id, status = status, editing = editing,
                canWake = canWake, onWake = vm::wakePc, wakeName = vm.link.wakeName(),
                onProfile = vm::selectProfile,
                onEdit = vm::startEditing,
                onSettings = { showSettings = true },
                onDone = vm::saveEditing,
                onCancel = vm::cancelEditing,
                onProfileSettings = { profileDialog = profile },
                onAddProfile = {
                    val p = Profile(newId("pr"), L.tr("Новый профиль", "New profile"), emptyList(), listOf(Page(newId("p"), L.tr("Страница 1", "Page 1"), 5, 3, emptyList())))
                    vm.editDraft { it.copy(profiles = it.profiles + p) }
                    vm.selectProfile(p.id)
                },
            )
            notice?.let { n ->
                // Connection hint (Wi-Fi isolation, USB fallback, revoked PC); tap to hide.
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xCC2A2410))
                        .clickable { vm.link.consumeNotice() }.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(DeskIcons.Usb, null, tint = Yellow, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(n, color = Color.White, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text("×", color = Muted, fontSize = 18.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            if (profile == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (connected) L.tr("Загружаю раскладку…", "Loading layout…") else L.tr("Ищу ПК…", "Looking for PC…"), color = Muted, fontSize = 16.sp)
                        if (!connected && canWake) {
                            Spacer(Modifier.height(14.dp))
                            SmallChip(L.tr("Разбудить ", "Wake ") + (vm.link.wakeName()?.let { "«$it»" } ?: L.tr("ПК", "PC")), vm::wakePc)
                        }
                    }
                }
            } else {
                val pages = profile.pages
                // Keep the open page when the layout arrives again (reconnect, edit on the PC).
                val start = vm.currentPage?.takeIf { it.profile == profile.id }?.let { c -> pages.indexOfFirst { it.id == c.page } }?.takeIf { it >= 0 } ?: 0
                val pager = rememberPagerState(initialPage = start, pageCount = { pages.size })
                LaunchedEffect(pager.currentPage, profile.id, pages) {
                    pages.getOrNull(pager.currentPage)?.let { vm.currentPage = PageRef(profile.id, it.id) }
                }
                LaunchedEffect(goTo, profile.id) {
                    val g = goTo?.first ?: return@LaunchedEffect
                    if (g.profile == profile.id) pages.indexOfFirst { it.id == g.page }.takeIf { it >= 0 }?.let { pager.animateScrollToPage(it) }
                }
                var dragging by remember { mutableStateOf(false) }
                HorizontalPager(state = pager, userScrollEnabled = !dragging, beyondViewportPageCount = 1, modifier = Modifier.weight(1f).fillMaxWidth(), key = { pages[it].id }) { i ->
                    val page = pages[i]
                    PageGrid(
                        page = page, env = env, editing = editing,
                        onLongPress = { vm.startEditing() },
                        onDragging = { dragging = it },
                        onEdit = { editTile = page.id to it },
                        onAdd = { x, y -> addAt = Triple(page.id, x, y) },
                        onChange = { newPage -> vm.editDraft { it.mapPage(profile.id, page.id) { newPage } } },
                    )
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    pages.forEachIndexed { i, p ->
                        Box(Modifier.padding(horizontal = 3.dp).size(if (i == pager.currentPage) 8.dp else 6.dp).clip(CircleShape)
                            .background(Color.White.copy(alpha = if (i == pager.currentPage) 0.9f else 0.35f)))
                    }
                    if (editing) {
                        Spacer(Modifier.width(14.dp))
                        SmallChip(L.tr("Страница «${pages.getOrNull(pager.currentPage)?.name ?: ""}»…", "Page “${pages.getOrNull(pager.currentPage)?.name ?: ""}”…")) { pageDialog = pages.getOrNull(pager.currentPage) }
                        Spacer(Modifier.width(8.dp))
                        SmallChip(L.tr("+ страница", "+ page")) {
                            val p = Page(newId("p"), L.tr("Страница ${pages.size + 1}", "Page ${pages.size + 1}"), 5, 3, emptyList())
                            vm.editDraft { l -> l.mapProfile(profile.id) { it.copy(pages = it.pages + p) } }
                        }
                    }
                }
            }
        }

        message?.let { m ->
            LaunchedEffect(m) { delay(3_000); vm.consumeMessage() }
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp).clip(RoundedCornerShape(16.dp))
                .background(Color(0xE6202028)).padding(horizontal = 18.dp, vertical = 10.dp)) { Text(m, color = Color.White, fontSize = 14.sp) }
        }

        // Battery care: the phone lives on the charger.
        val bat = batteryS.value
        val batWarn = settings.batteryWarn && bat != null &&
            (bat.temp >= PhoneBattery.HOT_C || bat.fullSinceMs?.let { SystemClock.elapsedRealtime() - it > PhoneBattery.FULL_WARN_MS } == true)
        if (batWarn && !idle) {
            Text(
                if (bat!!.temp >= PhoneBattery.HOT_C) L.tr("Телефон нагрелся: ${bat.temp.roundToInt()} °C", "Phone is hot: ${bat.temp.roundToInt()} °C") else L.tr("Телефон давно на 100% — включи ограничение заряда (Настройки → Батарея)", "Phone has been at 100% for long — turn on the charge limit (Settings → Battery)"),
                color = Color.Black, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.BottomStart).padding(16.dp).clip(RoundedCornerShape(12.dp)).background(Yellow).padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        if (!idle) NoticeStack(notices, vm::dismissNotice, Modifier.align(Alignment.TopEnd).padding(top = 56.dp, end = 16.dp))
        pendingSwitch?.let { p ->
            if (!idle && !editing) SwitchCountdown(p, settings.ruleDelay, lastTouch, onGo = vm::acceptSwitch, onStay = vm::stay, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 30.dp))
        }

        if (idle) IdleOverlay(nightClock = settings.nightClock) { lastTouch[0] = SystemClock.elapsedRealtime(); idle = false }

        // Claude Code permission prompt: above everything (also wakes the night clock).
        val sessions = stateS.value?.sessions
        val perm = sessions?.pending?.firstOrNull { it.id !in laterPerms }
        if (perm != null && sessions.approve) {
            LaunchedEffect(perm.id) { lastTouch[0] = SystemClock.elapsedRealtime(); idle = false }
            PermissionOverlay(perm, sessions.timeout,
                onDecide = { allow, confirmed -> vm.decide(perm.id, allow, confirmed) },
                onLater = { laterPerms.add(perm.id) })
        }
    }

    if (showSettings) SettingsDialog(vm, status, onDismiss = { showSettings = false }, onAddPc = { addingPc = true })
    if (addingPc) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { addingPc = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
        ) { PairScreen(vm, revokedFrom = null, onClose = { addingPc = false }) }
    }
    editTile?.let { (pageId, tile) ->
        TileEditorDialog(
            vm = vm, tile = tile, icons = iconsS.value,
            onDismiss = { editTile = null },
            onSave = { nt ->
                profile?.let { p -> vm.editDraft { l -> l.mapPage(p.id, pageId) { pg -> pg.copy(tiles = pg.tiles.map { if (it.id == nt.id) nt else it }) } } }
                editTile = null
            },
            onDelete = {
                profile?.let { p -> vm.editDraft { l -> l.mapPage(p.id, pageId) { pg -> pg.copy(tiles = pg.tiles.filter { it.id != tile.id }) } } }
                editTile = null
            },
        )
    }
    addAt?.let { (pageId, x, y) ->
        AddTileDialog(
            vm = vm, icons = iconsS.value, audioApps = stateS.value?.audio?.apps.orEmpty(),
            onDismiss = { addAt = null },
            onAdd = { proto ->
                profile?.let { p ->
                    vm.editDraft { l ->
                        l.mapPage(p.id, pageId) { pg ->
                            val probe = proto.copy(id = newId("t"), x = x, y = y)
                            val fits = probe.x + probe.w <= pg.cols && probe.y + probe.h <= pg.rows && pg.tiles.none { it.overlaps(probe) }
                            val spot = if (fits) x to y else pg.freeSpot(proto.w, proto.h) ?: pg.freeSpot(1, 1)
                            if (spot == null) pg else {
                                val sized = if (fits || pg.freeSpot(proto.w, proto.h) != null) probe else probe.copy(w = 1, h = 1)
                                pg.copy(tiles = pg.tiles + sized.copy(x = spot.first, y = spot.second))
                            }
                        }
                    }
                    proto.icon?.let { vm.icons.request(it) }
                }
                addAt = null
            },
        )
    }
    pageDialog?.let { pg ->
        PageDialog(pg, canDelete = (profile?.pages?.size ?: 0) > 1, onDismiss = { pageDialog = null },
            onSave = { name, cols, rows ->
                profile?.let { p -> vm.editDraft { l -> l.mapPage(p.id, pg.id) { it.copy(name = name, cols = cols, rows = rows, tiles = it.tiles.filter { t -> t.x + t.w <= cols && t.y + t.h <= rows }) } } }
                pageDialog = null
            },
            onDelete = {
                profile?.let { p -> vm.editDraft { l -> l.mapProfile(p.id) { it.copy(pages = it.pages.filter { x -> x.id != pg.id }) } } }
                pageDialog = null
            })
    }
    profileDialog?.let { pr ->
        ProfileDialog(pr, autoSwitch = layout?.autoSwitch == true, canDelete = (layout?.profiles?.size ?: 0) > 1, fg = stateS.value?.fg,
            onDismiss = { profileDialog = null },
            onSave = { name, match, auto ->
                vm.editDraft { l -> l.mapProfile(pr.id) { it.copy(name = name, match = match) }.copy(autoSwitch = auto) }
                profileDialog = null
            },
            onDelete = {
                vm.editDraft { l -> l.copy(profiles = l.profiles.filter { it.id != pr.id }, activeProfile = l.profiles.first { it.id != pr.id }.id) }
                profileDialog = null
            })
    }
    confirmKill?.let { p ->
        AlertDialog(
            onDismissRequest = { confirmKill = null },
            title = { Text(L.tr("Завершить «${p.name}»?", "End “${p.name}”?")) },
            text = { Text(if (p.count > 1) L.tr("Будут закрыты все ${p.count} процесса. Несохранённые данные пропадут.", "All ${p.count} processes will be closed. Unsaved data will be lost.") else L.tr("Несохранённые данные пропадут.", "Unsaved data will be lost.")) },
            confirmButton = { TextButton(onClick = { vm.killProc(p.id); confirmKill = null }) { Text(L.tr("Завершить", "End"), color = Red) } },
            dismissButton = { TextButton(onClick = { confirmKill = null }) { Text(L.tr("Отмена", "Cancel")) } },
        )
    }
    confirmPower?.let { t ->
        val what = when (t.action?.optString("what")) { "sleep" -> L.tr("перевести ПК в сон", "put the PC to sleep"); "shutdown" -> L.tr("выключить ПК", "shut down the PC"); else -> L.tr("заблокировать ПК", "lock the PC") }
        AlertDialog(
            onDismissRequest = { confirmPower = null },
            title = { Text(L.tr("Точно $what?", "Really $what?")) },
            confirmButton = { TextButton(onClick = { vm.runTile(t); confirmPower = null }) { Text(L.tr("Да", "Yes")) } },
            dismissButton = { TextButton(onClick = { confirmPower = null }) { Text(L.tr("Нет", "No")) } },
        )
    }
}

// ------------------------------------------------------------------ top bar

@Composable
private fun TopBar(
    layout: Layout?, profileId: String?, status: LinkStatus, editing: Boolean,
    canWake: Boolean, onWake: () -> Unit, wakeName: String?,
    onProfile: (String) -> Unit, onEdit: () -> Unit, onSettings: () -> Unit, onDone: () -> Unit, onCancel: () -> Unit,
    onProfileSettings: () -> Unit, onAddProfile: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(layout?.profiles.orEmpty(), key = { it.id }) { p ->
                val sel = p.id == profileId
                Box(
                    Modifier.clip(RoundedCornerShape(20.dp))
                        .background(if (sel) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.07f))
                        .border(1.dp, Color.White.copy(alpha = if (sel) 0.4f else 0.12f), RoundedCornerShape(20.dp))
                        .clickable { if (sel && editing) onProfileSettings() else onProfile(p.id) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) { Text(p.name, color = Color.White, fontSize = 13.sp) }
            }
            if (editing) item { SmallChip(L.tr("+ профиль", "+ profile"), onAddProfile) }
        }
        if (editing) {
            SmallChip(L.tr("Отмена", "Cancel"), onCancel)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.clip(RoundedCornerShape(20.dp)).background(Color.White).clickable(onClick = onDone).padding(horizontal = 16.dp, vertical = 7.dp)) {
                Text(L.tr("Готово", "Done"), color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            return@Row
        }
        val (icon, text, color) = when (status) {
            is LinkStatus.Connected -> Triple(if (status.usb) DeskIcons.Usb else DeskIcons.Wifi, status.pc, Green)
            else -> Triple(DeskIcons.Wifi, L.tr("Ищу ПК…", "Looking for PC…"), Red)
        }
        if (status !is LinkStatus.Connected && canWake) {
            SmallChip(L.tr("Разбудить ", "Wake ") + (wakeName?.let { "«$it»" } ?: L.tr("ПК", "PC")), onWake)
            Spacer(Modifier.width(10.dp))
        }
        Icon(icon, null, tint = color, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        Text(text, color = Muted, fontSize = 12.sp, maxLines = 1)
        Spacer(Modifier.width(10.dp))
        Icon(DeskIcons.Edit, L.tr("Редактировать", "Edit"), tint = Muted, modifier = Modifier.size(34.dp).clip(CircleShape).clickable(onClick = onEdit).padding(7.dp))
        Icon(Icons.Filled.Settings, L.tr("Настройки", "Settings"), tint = Muted, modifier = Modifier.size(34.dp).clip(CircleShape).clickable(onClick = onSettings).padding(7.dp))
        Spacer(Modifier.width(6.dp))
        Clock()
    }
}

@Composable
fun SmallChip(text: String, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = 0.10f))
        .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(20.dp)).clickable(onClick = onClick)
        .padding(horizontal = 12.dp, vertical = 6.dp)) { Text(text, color = Color.White, fontSize = 12.sp) }
}

// ------------------------------------------------------------------ grid

@Composable
private fun PageGrid(
    page: Page, env: TileEnv, editing: Boolean,
    onLongPress: () -> Unit, onDragging: (Boolean) -> Unit, onEdit: (Tile) -> Unit,
    onAdd: (Int, Int) -> Unit, onChange: (Page) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gap = 10.dp
        val cw = (maxWidth - gap * (page.cols - 1)) / page.cols
        val ch = (maxHeight - gap * (page.rows - 1)) / page.rows
        val density = LocalDensity.current
        val stepX = with(density) { (cw + gap).toPx() }
        val stepY = with(density) { (ch + gap).toPx() }

        // Only changes of the hidden set recompose the grid, not every PC push.
        val hidden by remember(page) { derivedStateOf { page.tiles.filter { it.unavailable(env.state) }.map { it.id }.toSet() } }

        if (editing) {
            for (y in 0 until page.rows) for (x in 0 until page.cols) {
                val occupied = page.tiles.any { it.overlaps(Tile("?", x, y, 1, 1, "button", "")) }
                if (!occupied) {
                    Box(
                        Modifier.offset(x = (cw + gap) * x, y = (ch + gap) * y).size(cw, ch).clip(TileShape)
                            .border(1.5.dp, Color.White.copy(alpha = 0.25f), TileShape).clickable { onAdd(x, y) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.Add, null, tint = Color.White.copy(alpha = 0.5f)) }
                }
            }
        }

        page.tiles.forEach { t ->
            // A tile for hardware this PC doesn't have stays out of the way (shown in the editor).
            if (!editing && t.id in hidden) return@forEach
            key(t.id) {
                var dx by remember(t.x, t.y) { mutableFloatStateOf(0f) }
                var dy by remember(t.x, t.y) { mutableFloatStateOf(0f) }
                val w = cw * t.w + gap * (t.w - 1)
                val h = ch * t.h + gap * (t.h - 1)
                Box(
                    Modifier
                        .offset(x = (cw + gap) * t.x, y = (ch + gap) * t.y)
                        .offset { IntOffset(dx.roundToInt(), dy.roundToInt()) }
                        .size(w, h)
                        .graphicsLayer { if (dx != 0f || dy != 0f) { scaleX = 1.04f; scaleY = 1.04f; alpha = 0.9f } }
                        .then(
                            if (editing) Modifier
                                .pointerInput(t, page) {
                                    detectDragGestures(
                                        onDragStart = { onDragging(true) },
                                        onDragCancel = { dx = 0f; dy = 0f; onDragging(false) },
                                        onDragEnd = {
                                            onDragging(false)
                                            val nx = (t.x + (dx / stepX).roundToInt()).coerceIn(0, page.cols - t.w)
                                            val ny = (t.y + (dy / stepY).roundToInt()).coerceIn(0, page.rows - t.h)
                                            dx = 0f; dy = 0f
                                            if (nx != t.x || ny != t.y) onChange(move(page, t, nx, ny))
                                        },
                                    ) { change, amount -> change.consume(); dx += amount.x; dy += amount.y }
                                }
                                .pointerInput(t) { detectTapGestures(onTap = { onEdit(t) }) }
                            else Modifier,
                        ),
                ) {
                    TileView(t, env, editing, onLongPress = onLongPress, modifier = Modifier.fillMaxSize())
                    if (editing) {
                        EditBadge(Icons.Filled.Close, Modifier.align(Alignment.TopEnd)) { onChange(page.copy(tiles = page.tiles.filter { it.id != t.id })) }
                        EditBadge(null, Modifier.align(Alignment.BottomEnd), label = "${t.w}×${t.h}") { onChange(resize(page, t)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun key(id: String, content: @Composable () -> Unit) = androidx.compose.runtime.key(id) { content() }

@Composable
private fun EditBadge(icon: androidx.compose.ui.graphics.vector.ImageVector?, modifier: Modifier, label: String? = null, onClick: () -> Unit) {
    Box(
        modifier.padding(6.dp).clip(CircleShape).background(Color(0xE6202028)).border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape)
            .clickable(onClick = onClick).padding(horizontal = if (label != null) 8.dp else 5.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) Icon(icon, null, tint = Color.White, modifier = Modifier.size(14.dp))
        else Text(label.orEmpty(), color = Color.White, fontSize = 11.sp)
    }
}

/** Move to (x, y): free spot -> move; same-size tile there -> swap; otherwise unchanged. */
private fun move(page: Page, t: Tile, x: Int, y: Int): Page {
    val moved = t.copy(x = x, y = y)
    val hits = page.tiles.filter { it.id != t.id && it.overlaps(moved) }
    return when {
        hits.isEmpty() -> page.copy(tiles = page.tiles.map { if (it.id == t.id) moved else it })
        hits.size == 1 && hits[0].w == t.w && hits[0].h == t.h ->
            page.copy(tiles = page.tiles.map { when (it.id) { t.id -> moved; hits[0].id -> it.copy(x = t.x, y = t.y); else -> it } })
        else -> page
    }
}

/** 1×1 → 2×1 → 1×2 → 2×2 → 1×1, skipping sizes that don't fit. */
private fun resize(page: Page, t: Tile): Page {
    val sizes = listOf(1 to 1, 2 to 1, 1 to 2, 2 to 2, 3 to 2, 3 to 3)
    val start = sizes.indexOf(t.w to t.h).coerceAtLeast(0)
    for (i in 1..sizes.size) {
        val (w, h) = sizes[(start + i) % sizes.size]
        val c = t.copy(w = w, h = h)
        if (c.x + w <= page.cols && c.y + h <= page.rows && page.tiles.none { it.id != t.id && it.overlaps(c) }) {
            return page.copy(tiles = page.tiles.map { if (it.id == t.id) c else it })
        }
    }
    return page
}

// ------------------------------------------------------------------ background & idle

@Composable
private fun Background(wallpaper: android.graphics.Bitmap?, cover: android.graphics.Bitmap?, accent: Color, parallax: Boolean, modifier: Modifier) {
    val tilt = rememberTilt(parallax)
    val src = wallpaper ?: cover
    // Blurred once (shrink + smooth upscale), drawn as a plain image: no blur pass per frame.
    val img = remember(src) { src?.let { cheapBlur(it, if (wallpaper != null) 48 else 20).asImageBitmap() } }
    Box(modifier) {
        if (img != null) {
            Image(
                img, null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = 1.12f; scaleY = 1.12f; translationX = tilt.first; translationY = tilt.second },
            )
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
        } else {
            Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(accent.copy(alpha = 0.28f), Color.Black), radius = 1600f)))
        }
    }
}

/** Box-ish blur: downscale to `small` px wide, then upscale in two filtered steps. */
private fun cheapBlur(src: android.graphics.Bitmap, small: Int): android.graphics.Bitmap {
    val w = small.coerceAtLeast(8)
    val h = (w * src.height / src.width.coerceAtLeast(1)).coerceAtLeast(8)
    val tiny = android.graphics.Bitmap.createScaledBitmap(src, w, h, true)
    val mid = android.graphics.Bitmap.createScaledBitmap(tiny, w * 4, h * 4, true)
    return android.graphics.Bitmap.createScaledBitmap(mid, w * 16, h * 16, true)
}

/** Slow parallax from the rotation sensor (off by default). */
@Composable
private fun rememberTilt(enabled: Boolean): Pair<Float, Float> {
    var tilt by remember { mutableStateOf(0f to 0f) }
    val context = LocalContext.current
    DisposableEffect(enabled) {
        if (!enabled) { tilt = 0f to 0f; return@DisposableEffect onDispose {} }
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val l = object : SensorEventListener {
            val m = FloatArray(9); val o = FloatArray(3)
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(m, e.values)
                SensorManager.getOrientation(m, o)
                val (px, py) = (o[2] * 30f).coerceIn(-24f, 24f) to (o[1] * 30f).coerceIn(-24f, 24f)
                tilt = (tilt.first * 0.9f + px * 0.1f) to (tilt.second * 0.9f + py * 0.1f)
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sensor?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_UI) }
        onDispose { sm.unregisterListener(l) }
    }
    return tilt
}

@Composable
private fun IdleOverlay(nightClock: Boolean, onWake: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(if (nightClock) Color.Black else Color.Black.copy(alpha = 0.9f))
            .pointerInput(Unit) { awaitPointerEventScope { while (true) { awaitPointerEvent().changes.forEach { it.consume() }; onWake() } } },
        contentAlignment = Alignment.Center,
    ) {
        if (nightClock) {
            val t by produceState(java.time.LocalTime.now()) { while (true) { value = java.time.LocalTime.now(); delay(1_000) } }
            // Night clock drifts slowly across the screen (AMOLED).
            val drift by produceState(0 to 0) { while (true) { delay(60_000); value = (-40..40).random() to (-30..30).random() } }
            Text(
                t.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")),
                color = Color(0xFF8A8A96), fontSize = 120.sp, fontWeight = FontWeight.Light,
                modifier = Modifier.offset(drift.first.dp, drift.second.dp),
            )
        }
    }
}
