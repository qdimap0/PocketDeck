package io.github.qdimap0.pocketdeck.desk

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.palette.graphics.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import io.github.qdimap0.pocketdeck.L
import io.github.qdimap0.pocketdeck.lyrics.LyricsRepository
import io.github.qdimap0.pocketdeck.media.PlaybackInfo
import io.github.qdimap0.pocketdeck.media.TrackInfo
import io.github.qdimap0.pocketdeck.spotify.ImageLoader
import io.github.qdimap0.pocketdeck.spotify.RemotePlayback
import io.github.qdimap0.pocketdeck.spotify.SpotifyAccount
import io.github.qdimap0.pocketdeck.spotify.SpotifyApi
import io.github.qdimap0.pocketdeck.spotify.SpotifyAuth
import io.github.qdimap0.pocketdeck.spotify.SpotifyHttpException
import io.github.qdimap0.pocketdeck.ui.LyricsState
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

enum class SpotifyLink { Ok, NotLoggedIn, Offline }

/** Phone-side desk settings (everything else lives in layout.json on the PC). */
class DeskPrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("desk", Context.MODE_PRIVATE)
    private fun b(k: String, d: Boolean) = sp.getBoolean(k, d)
    var idleEnabled: Boolean get() = b("dim_enabled", true); set(v) = sp.edit().putBoolean("dim_enabled", v).apply()
    var idleMinutes: Int get() = sp.getInt("idle_minutes_v2", 15); set(v) = sp.edit().putInt("idle_minutes_v2", v).apply()
    /** Keep the screen on while the desk is open even when not charging. */
    var keepOn: Boolean get() = b("keep_on", true); set(v) = sp.edit().putBoolean("keep_on", v).apply()
    /** true: night clock after idle; false: just dim. */
    var nightClock: Boolean get() = b("night_clock", true); set(v) = sp.edit().putBoolean("night_clock", v).apply()
    var showMusic: Boolean get() = b("show_music", true); set(v) = sp.edit().putBoolean("show_music", v).apply()
    var simpleGlass: Boolean get() = b("simple_glass_v2", true); set(v) = sp.edit().putBoolean("simple_glass_v2", v).apply()
    var parallax: Boolean get() = b("parallax", false); set(v) = sp.edit().putBoolean("parallax", v).apply()
    var useWallpaper: Boolean get() = b("use_wallpaper", false); set(v) = sp.edit().putBoolean("use_wallpaper", v).apply()
    var rules: Boolean get() = b("rules", true); set(v) = sp.edit().putBoolean("rules", v).apply()
    var ruleClaude: Boolean get() = b("rule_claude", true); set(v) = sp.edit().putBoolean("rule_claude", v).apply()
    var ruleGame: Boolean get() = b("rule_game", true); set(v) = sp.edit().putBoolean("rule_game", v).apply()
    var ruleMusic: Boolean get() = b("rule_music", false); set(v) = sp.edit().putBoolean("rule_music", v).apply()
    var ruleDelay: Int get() = sp.getInt("rule_delay", 5); set(v) = sp.edit().putInt("rule_delay", v).apply()
    /** "profileId/pageId" or "" (automatic) per rule. */
    fun ruleTarget(k: RuleKind): String = sp.getString("rule_target_${k.name}", "").orEmpty()
    fun setRuleTarget(k: RuleKind, v: String) = sp.edit().putString("rule_target_${k.name}", v).apply()
    var batteryWarn: Boolean get() = b("battery_warn", true); set(v) = sp.edit().putBoolean("battery_warn", v).apply()
    var notifications: Boolean get() = b("notifications", true); set(v) = sp.edit().putBoolean("notifications", v).apply()
    /** Demo mode: made-up PC and readings (see Demo.kt). */
    var demo: Boolean get() = b("demo", false); set(v) = sp.edit().putBoolean("demo", v).apply()
}

data class DeskSettings(
    val idleEnabled: Boolean,
    val idleMinutes: Int,
    val nightClock: Boolean,
    val showMusic: Boolean,
    val simpleGlass: Boolean,
    val parallax: Boolean,
    val useWallpaper: Boolean,
    val keepOn: Boolean,
    val rules: Boolean = true,
    val ruleClaude: Boolean = true,
    val ruleGame: Boolean = true,
    val ruleMusic: Boolean = false,
    val ruleDelay: Int = 5,
    val batteryWarn: Boolean = true,
    val notifications: Boolean = true,
)

class DeskViewModel(app: Application) : AndroidViewModel(app) {
    val link = AgentLink(app, viewModelScope).also { it.demo = DeskPrefs(app).demo }
    val icons = IconCache(app, link, viewModelScope)
    private val lyricsRepo = LyricsRepository(app)
    val textScale: Float = 1f
    private val prefs = DeskPrefs(app)

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<DeskSettings> = _settings.asStateFlow()
    private fun readSettings() = DeskSettings(
        prefs.idleEnabled, prefs.idleMinutes, prefs.nightClock, prefs.showMusic, prefs.simpleGlass, prefs.parallax, prefs.useWallpaper, prefs.keepOn,
        prefs.rules, prefs.ruleClaude, prefs.ruleGame, prefs.ruleMusic, prefs.ruleDelay, prefs.batteryWarn, prefs.notifications,
    )
    fun updateSettings(f: DeskSettings.() -> DeskSettings) {
        val s = _settings.value.f()
        prefs.idleEnabled = s.idleEnabled; prefs.idleMinutes = s.idleMinutes; prefs.nightClock = s.nightClock
        prefs.showMusic = s.showMusic; prefs.simpleGlass = s.simpleGlass; prefs.parallax = s.parallax; prefs.useWallpaper = s.useWallpaper; prefs.keepOn = s.keepOn
        prefs.rules = s.rules; prefs.ruleClaude = s.ruleClaude; prefs.ruleGame = s.ruleGame; prefs.ruleMusic = s.ruleMusic
        prefs.ruleDelay = s.ruleDelay; prefs.batteryWarn = s.batteryWarn; prefs.notifications = s.notifications
        _settings.value = s
        poke.trySend(Unit)
    }

    // ------------------------------------------------------------------ wallpaper / accent
    val wallpaperFile = File(app.filesDir, "desk_wallpaper.jpg")
    private val _wallpaper = MutableStateFlow<Bitmap?>(null)
    val wallpaper: StateFlow<Bitmap?> = _wallpaper.asStateFlow()
    private val _accent = MutableStateFlow(0xFF1ED760.toInt())
    val accent: StateFlow<Int> = _accent.asStateFlow()

    fun setWallpaper(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = decodeUri(uri, 1600) ?: return@launch
            wallpaperFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            _wallpaper.value = bmp
            updateSettings { copy(useWallpaper = true) }
        }
    }

    // ------------------------------------------------------------------ layout & editing
    private val _editing = MutableStateFlow(false)
    val editing: StateFlow<Boolean> = _editing.asStateFlow()
    private val _draft = MutableStateFlow<Layout?>(null)
    /** What the screen shows: the draft while editing, otherwise the PC's layout. */
    /** Just saved, PC hasn't pushed it back yet: keep showing it (no flash of the old layout). */
    private val _saved = MutableStateFlow<Layout?>(null)
    val layout: StateFlow<Layout?> = combine(link.layout, _draft, _editing, _saved) { pc, draft, ed, saved ->
        when {
            ed -> draft ?: pc
            saved != null && (pc?.rev ?: 0) < saved.rev -> saved
            else -> pc
        }
    }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val _selectedProfile = MutableStateFlow<String?>(null)
    /** Active profile: auto-switch from the PC when enabled, else the user's choice. */
    val profileId: StateFlow<String?> = combine(layout, link.state, _selectedProfile) { l, st, sel ->
        when {
            l == null -> null
            l.autoSwitch && st?.profile != null -> st.profile
            sel != null && l.profiles.any { it.id == sel } -> sel
            else -> l.profile(l.activeProfile)?.id
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    fun consumeMessage() { _message.value = null }
    fun say(m: String) { _message.value = m }

    /** Wake-on-LAN: the PC usually answers 10–30 s later; the link reconnects on its own. */
    fun wakePc() {
        viewModelScope.launch {
            _message.value = if (link.wake()) L.tr("Сигнал отправлен — ПК просыпается, это 10–30 секунд", "Signal sent — the PC is waking up, this takes 10–30 seconds")
            else L.tr("Не удалось отправить: телефон должен быть в той же сети, что и ПК", "Couldn't send: the phone must be on the same network as the PC")
        }
    }

    val demo: Boolean get() = link.demo

    /** Demo mode on/off (settings switch, "Try the demo" on the pairing screen). */
    fun setDemo(on: Boolean) {
        prefs.demo = on
        link.switchDemo(on)
    }

    // Edit mode saves by itself: every committed change (finger lifted) is sent to the PC after a
    // short pause, so a quick series of drags makes one request. "Cancel" restores the layout as it
    // was when edit mode started (and saves that, if something was already saved).
    private var editSnapshot: Layout? = null
    private var savedDuringEdit = false
    private var lastSavedRev = 0L
    private var saveJob: Job? = null
    private val saveLock = Mutex()

    fun startEditing() {
        if (_editing.value) return
        editSnapshot = link.layout.value
        savedDuringEdit = false
        _draft.value = link.layout.value
        _editing.value = true
        requestPcLists()
    }

    fun cancelEditing() {
        saveJob?.cancel()
        val snap = editSnapshot
        val restore = savedDuringEdit && snap != null
        _editing.value = false
        _draft.value = null
        editSnapshot = null
        if (restore) viewModelScope.launch { if (push(snap!!, quiet = true)) _saved.value = snap.copy(rev = lastSavedRev) }
    }

    fun editDraft(f: (Layout) -> Layout) {
        val d = _draft.value ?: return
        val n = f(d)
        if (n == d) return
        _draft.value = n
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DELAY_MS)
            _draft.value?.let { if (push(it, quiet = true)) savedDuringEdit = true }
        }
    }

    fun saveEditing() {
        val d = _draft.value ?: return cancelEditing()
        saveJob?.cancel()
        viewModelScope.launch {
            if (d == editSnapshot && !savedDuringEdit) { _editing.value = false; _draft.value = null; return@launch }
            if (push(d, quiet = false)) { _saved.value = d.copy(rev = lastSavedRev); _editing.value = false; _draft.value = null; editSnapshot = null; _message.value = L.tr("Сохранено на ПК", "Saved on the PC") }
        }
    }

    /** Sends a layout to the PC; one request at a time, each based on the revision the last one produced. */
    private suspend fun push(l: Layout, quiet: Boolean): Boolean = saveLock.withLock {
        val base = maxOf(link.layout.value?.rev ?: l.rev, lastSavedRev)
        if (!link.send(JSONObject().put("t", "layout.save").put("rev", base).put("layout", l.json()))) {
            _message.value = L.tr("ПК не подключён — изменения не сохранены", "PC not connected — changes not saved")
            return@withLock false
        }
        val r = withTimeoutOrNull(5_000) { link.events.first { it.optString("t") in setOf("layout.saved", "layout.error") } }
        when (r?.optString("t")) {
            "layout.saved" -> { lastSavedRev = r.optLong("rev", base + 1); true }
            "layout.error" -> {
                _message.value = if (r.optString("reason") == "conflict") L.tr("Раскладку изменили с другого устройства — открой редактор заново", "The layout was changed from another device — reopen the editor") else L.tr("Ошибка: ${r.optString("reason")}", "Error: ${r.optString("reason")}")
                false
            }
            else -> { if (!quiet) _message.value = L.tr("ПК не ответил", "PC did not respond"); false }
        }
    }

    fun selectProfile(id: String) {
        _selectedProfile.value = id
        if (!_editing.value) link.send(JSONObject().put("t", "profile.set").put("id", id))
    }

    // ------------------------------------------------------------------ PC lists (games / apps)
    private val _games = MutableStateFlow<List<PcItem>>(emptyList())
    val games: StateFlow<List<PcItem>> = _games.asStateFlow()
    private val _apps = MutableStateFlow<List<PcItem>>(emptyList())
    val apps: StateFlow<List<PcItem>> = _apps.asStateFlow()

    fun requestPcLists() {
        link.send(JSONObject().put("t", "games"))
        link.send(JSONObject().put("t", "apps"))
    }

    // ------------------------------------------------------------------ commands
    fun runTile(t: Tile) {
        link.send(JSONObject().put("t", "run").put("tile", t.id))
        if (t.action?.optString("kind") == "media" && _settings.value.showMusic) refreshSoon()
    }

    fun media(action: String) {
        link.send(JSONObject().put("t", "media").put("a", action))
        if (_settings.value.showMusic) refreshSoon()
    }

    fun setVolume(target: String, value: Float) {
        link.send(JSONObject().put("t", "volume").put("target", target).put("value", value.toDouble()))
    }

    fun toggle(what: String) = link.send(JSONObject().put("t", "toggle").put("what", what))

    /** Phone image -> 256 px PNG -> stored on the PC -> icon ref. */
    fun uploadIcon(uri: Uri, onDone: (IconRef?) -> Unit) {
        viewModelScope.launch {
            val data = withContext(Dispatchers.IO) {
                val bmp = decodeUri(uri, 256) ?: return@withContext null
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            }
            if (data == null) return@launch onDone(null)
            val req = newId("u")
            link.send(JSONObject().put("t", "icon.upload").put("data", data).put("req", req))
            val r = withTimeoutOrNull(8_000) { link.events.first { it.optString("t") == "icon.stored" && it.optString("req") == req } }
            onDone(IconRef.from(r?.optJSONObject("ref")))
        }
    }

    private fun decodeUri(uri: Uri, maxSide: Int): Bitmap? = runCatching {
        val cr = getApplication<Application>().contentResolver
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, b) }
        var sample = 1
        while (maxOf(b.outWidth, b.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val scale = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
        if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
    }.getOrNull()

    // ------------------------------------------------------------------ history for graphs (phone-side)
    private val _history = MutableStateFlow(History())
    val history: StateFlow<History> = _history.asStateFlow()

    // ------------------------------------------------------------------ Spotify (lyrics tile)
    private val _track = MutableStateFlow<TrackInfo?>(null)
    val track: StateFlow<TrackInfo?> = _track.asStateFlow()
    private val _playback = MutableStateFlow<PlaybackInfo?>(null)
    val playback: StateFlow<PlaybackInfo?> = _playback.asStateFlow()
    private val _device = MutableStateFlow<String?>(null)
    val device: StateFlow<String?> = _device.asStateFlow()
    private val _lyrics = MutableStateFlow<LyricsState>(LyricsState.Idle)
    val lyrics: StateFlow<LyricsState> = _lyrics.asStateFlow()
    private val _spotify = MutableStateFlow(SpotifyLink.Ok)
    val spotify: StateFlow<SpotifyLink> = _spotify.asStateFlow()

    private var pollJob: Job? = null
    private var lyricsJob: Job? = null
    private val poke = Channel<Unit>(Channel.CONFLATED)

    // ------------------------------------------------------------------ notifications (webhook, Claude)
    private val _notices = MutableStateFlow<List<DeskNotice>>(emptyList())
    val notices: StateFlow<List<DeskNotice>> = _notices.asStateFlow()
    private var noticeSeq = 0L

    /** The desk is on screen: banners + a short buzz instead of system notifications. */
    @Volatile private var foreground = false

    private fun notice(title: String, text: String, kind: String) {
        if (!_settings.value.notifications) return
        _notices.value = (_notices.value + DeskNotice(++noticeSeq, title, text, kind)).takeLast(4)
        if (foreground) buzz() else DeskNotifier.show(getApplication(), title, text)
    }

    private fun buzz() = runCatching {
        val v = getApplication<Application>().getSystemService(android.os.VibratorManager::class.java).defaultVibrator
        v.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 60, 80, 60), -1))
    }

    fun dismissNotice(id: Long) { _notices.value = _notices.value.filter { it.id != id } }

    // ------------------------------------------------------------------ Claude permissions
    fun decide(req: String, allow: Boolean, confirmed: Boolean = false) =
        link.send(JSONObject().put("t", "claude.decide").put("req", req).put("allow", allow).put("confirmed", confirmed))

    // ------------------------------------------------------------------ push-to-talk & dictation
    private var pttJob: Job? = null

    /** Mic open while held: "held" every 0.5 s; the PC mutes on release, silence or a lost link. */
    fun ptt(on: Boolean) {
        pttJob?.cancel()
        pttJob = null
        if (on) {
            pttJob = viewModelScope.launch {
                while (isActive) { link.send(JSONObject().put("t", "ptt").put("on", true)); delay(500) }
            }
        } else {
            link.send(JSONObject().put("t", "ptt").put("on", false))
        }
    }

    fun typeText(text: String) {
        if (text.isBlank()) return
        if (link.send(JSONObject().put("t", "type.text").put("text", text))) _message.value = L.tr("Напечатано на ПК", "Typed on the PC")
        else _message.value = L.tr("ПК не подключён", "PC not connected")
    }

    // ------------------------------------------------------------------ processes
    private val _procs = MutableStateFlow<List<ProcItem>>(emptyList())
    val procs: StateFlow<List<ProcItem>> = _procs.asStateFlow()
    private var procsJob: Job? = null
    @Volatile private var procsWantedAt = 0L

    /** Called while a processes tile is on screen: polls every 3 s, stops 6 s after the last call. */
    fun wantProcs() {
        procsWantedAt = SystemClock.elapsedRealtime()
        if (procsJob?.isActive == true) return
        procsJob = viewModelScope.launch {
            while (isActive && SystemClock.elapsedRealtime() - procsWantedAt < 6_000) {
                link.send(JSONObject().put("t", "procs"))
                delay(3_000)
            }
        }
    }

    fun killProc(id: String) = link.send(JSONObject().put("t", "proc.kill").put("id", id))

    // ------------------------------------------------------------------ phone battery
    private val _battery = MutableStateFlow<PhoneBattery?>(null)
    val battery: StateFlow<PhoneBattery?> = _battery.asStateFlow()

    fun onBattery(pct: Int, plugged: Boolean, temp: Float) {
        val prev = _battery.value
        val full = plugged && pct >= 100
        val since = if (full) prev?.fullSinceMs ?: SystemClock.elapsedRealtime() else null
        _battery.value = PhoneBattery(pct, plugged, temp, since)
    }

    // ------------------------------------------------------------------ automatic page switching
    private val _switch = MutableStateFlow<PendingSwitch?>(null)
    /** Proposed switch (the screen shows a countdown «Остаться / Перейти»). */
    val pendingSwitch: StateFlow<PendingSwitch?> = _switch.asStateFlow()
    private val _goTo = MutableStateFlow<Pair<PageRef, Long>?>(null)
    /** Page the screen must open (with a sequence number so the same page can be asked twice). */
    val goTo: StateFlow<Pair<PageRef, Long>?> = _goTo.asStateFlow()
    @Volatile var currentPage: PageRef? = null
    private val suppressed = mutableSetOf<RuleKind>()
    private val applied = mutableSetOf<RuleKind>()

    fun ruleTarget(k: RuleKind) = prefs.ruleTarget(k)
    fun setRuleTarget(k: RuleKind, v: String) { prefs.setRuleTarget(k, v); poke.trySend(Unit) }

    private fun evaluateRules(st: DeskState?) {
        val s = _settings.value
        val l = link.layout.value
        if (!s.rules || l == null || _editing.value || link.demo) { _switch.value = null; return }
        val active = mapOf(
            RuleKind.Claude to (s.ruleClaude && st?.sessions?.waiting == true),
            RuleKind.Game to (s.ruleGame && st?.game != null),
            RuleKind.Music to (s.ruleMusic && Rules.musicPlaying(st, _playback.value?.isPlaying == true)),
        )
        active.forEach { (k, on) -> if (!on) { suppressed.remove(k); applied.remove(k) } }
        val kind = RuleKind.entries.firstOrNull { active[it] == true && it !in suppressed && it !in applied }
        val target = kind?.let { Rules.target(it, l, prefs.ruleTarget(it).ifBlank { null }) }
        if (kind == null || target == null || target == currentPage) {
            if (kind != null && target == currentPage) applied += kind
            if (_switch.value?.let { active[it.kind] != true || it.kind in applied } == true) _switch.value = null
            return
        }
        if (_switch.value?.kind != kind) _switch.value = PendingSwitch(kind, target, Rules.pageName(l, target))
    }

    fun acceptSwitch() {
        val p = _switch.value ?: return
        applied += p.kind
        _switch.value = null
        _selectedProfile.value = p.target.profile
        _goTo.value = p.target to SystemClock.elapsedRealtime()
    }

    fun stay() {
        val p = _switch.value ?: return
        suppressed += p.kind
        _switch.value = null
    }

    init {
        if (prefs.useWallpaper) viewModelScope.launch(Dispatchers.IO) {
            _wallpaper.value = runCatching { BitmapFactory.decodeFile(wallpaperFile.path) }.getOrNull()
        }
        viewModelScope.launch {
            link.events.collect { o ->
                when (o.optString("t")) {
                    "games" -> _games.value = o.optJSONArray("items").objects().map {
                        PcItem(it.optString("name"), it.optString("launch"), IconRef.from(it.optJSONObject("icon")), it.optString("source"))
                    }
                    "apps" -> _apps.value = o.optJSONArray("items").objects().map {
                        PcItem(it.optString("name"), it.optString("target"), IconRef.from(it.optJSONObject("icon")), null)
                    }
                    "procs" -> _procs.value = FeatureJson.procs(o)
                    "proc.killed" -> _message.value = if (o.optBoolean("ok")) L.tr("Завершено: ${o.optString("id")}", "Ended: ${o.optString("id")}") else L.tr("Не удалось: ${o.optString("reason")}", "Failed: ${o.optString("reason")}")
                    "notify" -> notice(o.optString("title").ifBlank { L.tr("ПК", "PC") }, o.optString("text"), "notify")
                    "claude.event" -> {
                        val project = o.optString("project").ifBlank { "Claude Code" }
                        if (o.optString("kind") == "done") notice(L.tr("$project: готово", "$project: done"), o.optString("message").ifBlank { L.tr("Claude Code закончил", "Claude Code finished") }, "claude")
                        else notice(L.tr("$project: ждёт тебя", "$project: waiting for you"), o.optString("message").ifBlank { L.tr("Claude Code ждёт ответа", "Claude Code is waiting for a reply") }, "claude")
                    }
                    "claude.perm" -> {
                        val r = o.optJSONObject("req")?.let(FeatureJson::perm)
                        if (r != null && _settings.value.notifications) {
                            if (foreground) buzz() else DeskNotifier.show(getApplication(), L.tr("${r.project}: разрешение ${r.tool}", "${r.project}: permission ${r.tool}"), r.summary)
                        }
                    }
                    "claude.decided" -> if (!o.optBoolean("ok")) _message.value = L.tr("Запрос уже закрыт на ПК", "The request is already closed on the PC")
                }
            }
        }
        viewModelScope.launch {
            link.status.collect { if (it is LinkStatus.Connected) icons.newSession() }
        }
        viewModelScope.launch {
            link.state.collect { st ->
                evaluateRules(st)
                val pc = st?.pc ?: return@collect
                _history.value = _history.value.add(pc.cpu.toFloat(), pc.gpu?.util?.toFloat())
            }
        }
    }

    fun onStart() {
        DeskNotifier.ensureChannel(getApplication())
        foreground = true
        link.start()
        if (pollJob?.isActive != true) {
            pollJob = viewModelScope.launch {
                while (isActive) {
                    val wait = pollOnce()
                    withTimeoutOrNull(wait) { poke.receive() }
                }
            }
        }
    }

    fun onStop() {
        foreground = false
        ptt(false)
        link.stop()
        pollJob?.cancel()
        pollJob = null
    }

    /** Spotify only while the music panel is on and the active profile has a lyrics tile. */
    private fun needsMusic(): Boolean {
        if (!_settings.value.showMusic) return false
        val l = layout.value ?: return true
        val p = l.profile(profileId.value) ?: return false
        return p.pages.any { pg -> pg.tiles.any { it.info == "lyrics" } }
    }

    private suspend fun pollOnce(): Long {
        if (!needsMusic()) return 15_000
        if (SpotifyAuth.account.value !is SpotifyAccount.LoggedIn) {
            // No Spotify Web API: music playing on this phone (its media session) still has lyrics.
            val local = io.github.qdimap0.pocketdeck.media.NowPlayingRepository.track.value
            if (local != null) {
                applyLocal(local, io.github.qdimap0.pocketdeck.media.NowPlayingRepository.playback.value)
                _spotify.value = SpotifyLink.Ok
                return 2_000
            }
            _spotify.value = SpotifyLink.NotLoggedIn
            return 5_000
        }
        return try {
            val t0 = SystemClock.elapsedRealtime()
            val p = SpotifyApi.currentPlayback()
            apply(p, (t0 + SystemClock.elapsedRealtime()) / 2)
            _spotify.value = SpotifyLink.Ok
            4_000
        } catch (e: SpotifyHttpException) {
            if (e.code == 401) _spotify.value = SpotifyLink.NotLoggedIn
            if (e.code == 429) 15_000 else 6_000
        } catch (_: IOException) {
            _spotify.value = SpotifyLink.Offline
            6_000
        }
    }

    private fun apply(p: RemotePlayback?, at: Long) {
        if (p == null) {
            _playback.value = _playback.value?.let { it.copy(isPlaying = false, positionMs = it.currentPosition(at), updateTimeMs = at) }
            return
        }
        _device.value = p.deviceName
        val t = TrackInfo(p.title, p.artist, p.album, p.durationMs, art = null, packageName = "spotify-web")
        if (_track.value?.key != t.key) {
            _track.value = t
            loadArt(t.key, p.imageUrl)
            loadLyrics(t)
        }
        _playback.value = PlaybackInfo(p.isPlaying, p.progressMs, at, 1f)
    }

    private fun applyLocal(t: TrackInfo, p: PlaybackInfo?) {
        _device.value = null
        if (_track.value?.key != t.key) {
            _track.value = t
            loadLyrics(t)
            t.art?.let { bmp ->
                viewModelScope.launch(Dispatchers.Default) {
                    Palette.from(bmp).generate().let { it.vibrantSwatch ?: it.lightVibrantSwatch ?: it.dominantSwatch }?.let { _accent.value = it.rgb }
                }
            }
        }
        _playback.value = p
    }

    private fun loadArt(key: String, url: String?) {
        if (url == null) return
        viewModelScope.launch {
            val bmp = ImageLoader.load(url) ?: return@launch
            _track.value?.takeIf { it.key == key }?.let { _track.value = it.copy(art = bmp) }
            withContext(Dispatchers.Default) {
                val sw = Palette.from(bmp).generate().let { it.vibrantSwatch ?: it.lightVibrantSwatch ?: it.dominantSwatch }
                sw?.let { _accent.value = it.rgb }
            }
        }
    }

    private fun loadLyrics(t: TrackInfo) {
        lyricsJob?.cancel()
        lyricsJob = viewModelScope.launch {
            _lyrics.value = LyricsState.Loading
            _lyrics.value = LyricsState.Ready(lyricsRepo.get(t))
        }
    }

    fun seek(lineTimeMs: Long) {
        viewModelScope.launch {
            if (runCatching { SpotifyApi.seek(lineTimeMs) }.getOrDefault(false)) {
                _playback.value = _playback.value?.copy(positionMs = lineTimeMs, updateTimeMs = SystemClock.elapsedRealtime())
            }
            refreshSoon()
        }
    }

    private fun refreshSoon() {
        viewModelScope.launch {
            delay(700)
            poke.trySend(Unit)
        }
    }

    override fun onCleared() = link.stop()
}

/** Last 15 minutes of CPU/GPU load (one sample per 1.5 s push). */
data class History(val cpu: List<Float> = emptyList(), val gpu: List<Float> = emptyList()) {
    fun add(c: Float, g: Float?): History = History(
        (cpu + c).takeLast(MAX),
        if (g == null) gpu else (gpu + g).takeLast(MAX),
    )
    companion object { const val MAX = 600 }
}

private const val SAVE_DELAY_MS = 700L
