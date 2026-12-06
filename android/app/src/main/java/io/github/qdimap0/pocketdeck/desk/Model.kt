package io.github.qdimap0.pocketdeck.desk

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime

// ------------------------------------------------------------------ live PC state

/** [etaMin] = minutes left at the recent drain rate (PC computes it; null while unsure or charging). */
data class DevBattery(val pct: Int?, val charging: Boolean, val online: Boolean, val etaMin: Int? = null)
/** A battery device of the PC (HID dongle or any Bluetooth device Windows knows the charge of). */
data class NamedBattery(val id: String, val name: String, val kind: String, val battery: DevBattery)
/** [temp] = null when the driver doesn't report it; [shared] = integrated GPU (memory is system RAM). */
data class GpuInfo(val name: String, val util: Int, val temp: Int?, val vramUsed: Long, val vramTotal: Long, val shared: Boolean = false)
data class PcInfo(val cpu: Double, val ramUsed: Long, val ramTotal: Long, val cpuTemp: Double?, val gpu: GpuInfo?)
data class LimitInfo(val pct: Double, val resetsAt: Instant?)
data class ClaudeLimits(val five: LimitInfo?, val week: LimitInfo?, val error: String?)
data class AppVolume(val id: String, val name: String, val vol: Float, val mute: Boolean, val active: Boolean = false)
data class AudioInfo(val vol: Float, val mute: Boolean, val mic: Boolean?, val apps: List<AppVolume>)

data class DeskState(
    /** null = this PC has no such device (the tile is hidden). */
    val headset: DevBattery?,
    val mouse: DevBattery?,
    val devs: List<NamedBattery>,
    val pcName: String?,
    val pc: PcInfo?,
    val claude: ClaudeLimits?,
    val audio: AudioInfo?,
    val profile: String?,
    val fg: String?,
    /** Library game in the foreground on the PC. */
    val game: String? = null,
    /** null = Claude Code sessions are off on the PC (tray menu). */
    val sessions: ClaudeSessions? = null,
    val cmds: Map<String, CmdOut> = emptyMap(),
    val net: NetInfo? = null,
)

// ------------------------------------------------------------------ layout (layout.json on the PC)

/** Where a tile icon comes from: PC exe/shortcut ("path"), image file ("file"), DLL resource ("res"),
 *  uploaded image ("stored"), or an icon drawn by the app ("builtin"). */
@androidx.compose.runtime.Immutable
data class IconRef(val kind: String, val path: String? = null, val id: Int? = null, val hash: String? = null, val name: String? = null) {
    val remote: Boolean get() = kind != "builtin"
    fun json(): JSONObject = JSONObject().put("kind", kind).apply {
        path?.let { put("path", it) }
        id?.let { put("id", it) }
        hash?.let { put("hash", it) }
        name?.let { put("name", it) }
    }
    /** Stable cache key. */
    val key: String get() = listOf(kind, path.orEmpty(), id?.toString().orEmpty(), hash.orEmpty(), name.orEmpty()).joinToString("|")

    companion object {
        fun from(o: JSONObject?): IconRef? = o?.let {
            IconRef(
                kind = it.optString("kind").ifBlank { return null },
                path = it.str("path"),
                id = if (it.has("id")) it.optInt("id") else null,
                hash = it.str("hash"),
                name = it.str("name"),
            )
        }
        fun builtin(name: String) = IconRef("builtin", name = name)
    }
}

@androidx.compose.runtime.Immutable
data class Tile(
    val id: String,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val type: String, // button | info | toggle | volume
    val title: String,
    val showLabel: Boolean = true,
    val icon: IconRef? = null,
    val glass: Boolean = true,
    val color: String? = null,
    val action: JSONObject? = null,
    val info: String? = null,
    val toggle: String? = null,
    val volumeTarget: String? = null,
    /** info = "battery": device id on the PC ("bt:0123456789AB"). */
    val device: String? = null,
    /** info = "command": id of a command from layout.json "commands" (defined on the PC only). */
    val command: String? = null,
    /** type = "stack" (Smart Stack): tiles shown one at a time in this cell, swipe to change. */
    val items: List<Tile> = emptyList(),
    /** "auto" (by shape: taller than wide = vertical), "h" or "v". Volume sliders, Smart Stack paging, metric layout. */
    val orientation: String = "auto",
) {
    val vertical: Boolean get() = when (orientation) { "v" -> true; "h" -> false; else -> h > w }

    fun json(): JSONObject = JSONObject()
        .put("id", id).put("x", x).put("y", y).put("w", w).put("h", h)
        .put("type", type).put("title", title).put("showLabel", showLabel)
        .put("icon", icon?.json() ?: JSONObject.NULL)
        .put("style", JSONObject().put("glass", glass).put("color", color ?: JSONObject.NULL))
        .apply {
            action?.let { put("action", it) }
            info?.let { put("info", it) }
            toggle?.let { put("toggle", it) }
            volumeTarget?.let { put("volume", JSONObject().put("target", it)) }
            device?.let { put("device", it) }
            command?.let { put("command", it) }
            if (orientation != "auto") put("orientation", orientation)
            if (type == "stack") put("items", JSONArray(items.map { it.json() }))
        }

    fun overlaps(o: Tile): Boolean = x < o.x + o.w && o.x < x + w && y < o.y + o.h && o.y < y + h

    companion object {
        fun from(o: JSONObject): Tile = Tile(
            id = o.optString("id"),
            x = o.optInt("x"), y = o.optInt("y"),
            w = o.optInt("w", 1).coerceAtLeast(1), h = o.optInt("h", 1).coerceAtLeast(1),
            type = o.optString("type", "button"),
            title = o.optString("title"),
            showLabel = o.optBoolean("showLabel", true),
            icon = IconRef.from(o.optJSONObject("icon")),
            glass = o.optJSONObject("style")?.optBoolean("glass", true) ?: true,
            color = o.optJSONObject("style")?.str("color"),
            action = o.optJSONObject("action"),
            info = o.str("info"),
            toggle = o.str("toggle"),
            volumeTarget = o.optJSONObject("volume")?.str("target"),
            device = o.str("device"),
            command = o.str("command"),
            items = o.optJSONArray("items").objects().map { from(it) },
            orientation = o.str("orientation")?.takeIf { it == "h" || it == "v" } ?: if (o.optBoolean("vertical")) "v" else "auto",
        )
    }
}

/** A PC-side command for "command" tiles (read-only on the phone). */
data class PcCommand(val id: String, val title: String, val every: Int)

@androidx.compose.runtime.Immutable
data class Page(val id: String, val name: String, val cols: Int, val rows: Int, val tiles: List<Tile>) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("cols", cols).put("rows", rows)
        .put("tiles", JSONArray(tiles.map { it.json() }))

    /** First free cell for a w×h tile, or null. */
    fun freeSpot(w: Int, h: Int, except: String? = null): Pair<Int, Int>? {
        for (y in 0..rows - h) for (x in 0..cols - w) {
            val probe = Tile("?", x, y, w, h, "button", "")
            if (tiles.none { it.id != except && it.overlaps(probe) }) return x to y
        }
        return null
    }

    companion object {
        fun from(o: JSONObject) = Page(
            id = o.optString("id"),
            name = o.optString("name"),
            cols = o.optInt("cols", 5).coerceIn(1, 8),
            rows = o.optInt("rows", 3).coerceIn(1, 6),
            tiles = o.optJSONArray("tiles").objects().map(Tile::from),
        )
    }
}

@androidx.compose.runtime.Immutable
data class Profile(val id: String, val name: String, val match: List<String>, val pages: List<Page>) {
    fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("match", JSONArray(match))
        .put("pages", JSONArray(pages.map { it.json() }))

    companion object {
        fun from(o: JSONObject) = Profile(
            id = o.optString("id"),
            name = o.optString("name"),
            match = o.optJSONArray("match")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
            pages = o.optJSONArray("pages").objects().map(Page::from),
        )
    }
}

@androidx.compose.runtime.Immutable
data class Layout(
    val rev: Long, val activeProfile: String, val autoSwitch: Boolean, val profiles: List<Profile>, val pcName: String? = null,
    val commands: List<PcCommand> = emptyList(),
) {
    fun json(): JSONObject = JSONObject().put("version", 1).put("rev", rev).put("activeProfile", activeProfile)
        .put("autoSwitch", autoSwitch).put("profiles", JSONArray(profiles.map { it.json() }))
        .apply { pcName?.let { put("pcName", it) } }

    fun profile(id: String?): Profile? = profiles.firstOrNull { it.id == id } ?: profiles.firstOrNull()

    fun mapPage(profileId: String, pageId: String, f: (Page) -> Page): Layout = copy(
        profiles = profiles.map { p -> if (p.id != profileId) p else p.copy(pages = p.pages.map { if (it.id == pageId) f(it) else it }) },
    )

    fun mapProfile(profileId: String, f: (Profile) -> Profile): Layout =
        copy(profiles = profiles.map { if (it.id == profileId) f(it) else it })

    companion object {
        fun from(o: JSONObject) = Layout(
            rev = o.optLong("rev"),
            activeProfile = o.optString("activeProfile"),
            autoSwitch = o.optBoolean("autoSwitch"),
            profiles = o.optJSONArray("profiles").objects().map(Profile::from),
            pcName = o.str("pcName"),
            commands = o.optJSONArray("commands").objects().map { PcCommand(it.optString("id"), it.optString("title").ifBlank { it.optString("id") }, it.optInt("every", 30)) },
        )
    }
}

fun newId(prefix: String) = prefix + (0 until 8).map { "0123456789abcdef".random() }.joinToString("")

// ------------------------------------------------------------------ JSON helpers

internal fun JSONObject.str(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() && it != "null" }

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal object StateJson {
    fun parse(o: JSONObject): DeskState {
        val bat = o.optJSONObject("bat")
        return DeskState(
            headset = bat?.optJSONObject("headset")?.let(::dev),
            mouse = bat?.optJSONObject("mouse")?.let(::dev),
            devs = o.optJSONArray("devs").objects().map { NamedBattery(it.optString("id"), it.optString("name"), it.optString("kind"), dev(it)) },
            pcName = o.str("pcName"),
            pc = o.optJSONObject("pc")?.let(::pc),
            claude = o.optJSONObject("claude")?.let(::claude),
            audio = o.optJSONObject("audio")?.let(::audio),
            profile = o.str("profile"),
            fg = o.str("fg"),
            game = o.str("game"),
            sessions = o.optJSONObject("sessions")?.let(FeatureJson::sessions),
            cmds = o.optJSONObject("cmds")?.let(FeatureJson::cmds).orEmpty(),
            net = o.optJSONObject("net")?.let(FeatureJson::net),
        )
    }

    private fun dev(o: JSONObject?) = DevBattery(
        pct = if (o == null || !o.has("pct") || o.isNull("pct")) null else o.optInt("pct"),
        charging = o?.optBoolean("chg") == true,
        online = o?.optBoolean("on") == true,
        etaMin = if (o == null || !o.has("eta") || o.isNull("eta")) null else o.optInt("eta"),
    )

    private fun pc(o: JSONObject) = PcInfo(
        cpu = o.optDouble("cpu", 0.0),
        ramUsed = o.optLong("ram_used"),
        ramTotal = o.optLong("ram_total"),
        cpuTemp = if (o.isNull("cpu_temp")) null else o.optDouble("cpu_temp").takeIf { !it.isNaN() },
        gpu = o.optJSONObject("gpu")?.let {
            GpuInfo(
                it.optString("name"), it.optInt("util"),
                if (it.isNull("temp") || !it.has("temp")) null else it.optInt("temp").takeIf { t -> t > 0 },
                it.optLong("vram_used"), it.optLong("vram_total"), it.optBoolean("shared"),
            )
        },
    )

    private fun claude(o: JSONObject) = ClaudeLimits(
        five = o.optJSONObject("five")?.let(::limit),
        week = o.optJSONObject("week")?.let(::limit),
        error = o.str("err"),
    )

    private fun limit(o: JSONObject) = LimitInfo(
        pct = o.optDouble("pct", 0.0),
        resetsAt = o.str("reset")?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() },
    )

    private fun audio(o: JSONObject) = AudioInfo(
        vol = o.optDouble("vol", 0.0).toFloat(),
        mute = o.optBoolean("mute"),
        mic = if (o.isNull("mic") || !o.has("mic")) null else o.optBoolean("mic"),
        apps = o.optJSONArray("apps").objects().map {
            AppVolume(it.optString("id"), it.optString("name"), it.optDouble("vol", 0.0).toFloat(), it.optBoolean("mute"), it.optBoolean("active"))
        },
    )
}

/** A game or app offered by the PC for "add tile". */
data class PcItem(val name: String, val target: String, val icon: IconRef?, val source: String?)
