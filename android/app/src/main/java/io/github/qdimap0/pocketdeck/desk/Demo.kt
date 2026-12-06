package io.github.qdimap0.pocketdeck.desk

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sin

/**
 * Demo mode: made-up PC, tiles and readings, no agent needed. Used for screenshots and to try the
 * app before installing the agent (`adb shell am start -n <app>/.desk.DeskActivity --ez demo true`).
 * Nothing here comes from a real PC or account.
 */
object Demo {
    const val PC = "Demo PC"
    const val AGENT_ID = "demo"

    private fun tile(x: Int, y: Int, w: Int, h: Int, vararg kv: Pair<String, Any>): JSONObject =
        JSONObject().put("id", "d${x}${y}${w}${h}${kv.hashCode() and 0xffff}").put("x", x).put("y", y).put("w", w).put("h", h)
            .put("showLabel", true).put("style", JSONObject().put("glass", true).put("color", JSONObject.NULL)).put("icon", JSONObject.NULL)
            .apply { kv.forEach { (k, v) -> put(k, v) } }

    private fun info(x: Int, y: Int, w: Int, h: Int, kind: String, title: String) = tile(x, y, w, h, "type" to "info", "info" to kind, "title" to title)

    private fun media(x: Int, a: String, title: String) = tile(x, 2, 1, 1, "type" to "button", "title" to title, "showLabel" to false,
        "action" to JSONObject().put("kind", "media").put("action", a), "icon" to JSONObject().put("kind", "builtin").put("name", a))

    private fun page(id: String, name: String, tiles: List<JSONObject>) =
        JSONObject().put("id", id).put("name", name).put("cols", 5).put("rows", 3).put("tiles", JSONArray(tiles))

    fun layout(): Layout {
        val home = page("dp1", "Home", listOf(
            info(0, 0, 2, 1, "clock", "Clock"), info(2, 0, 2, 1, "cpu", "CPU"), info(4, 0, 1, 1, "ram", "RAM"),
            info(0, 1, 2, 1, "gpu", "GPU"), info(2, 1, 1, 1, "net", "Network"), info(3, 1, 1, 1, "phone", "Phone"), info(4, 1, 1, 1, "claude", "Claude"),
            media(0, "prev", "Previous"), media(1, "playpause", "Play"), media(2, "next", "Next"),
            tile(3, 2, 2, 1, "type" to "volume", "volume" to JSONObject().put("target", "master"), "title" to "Volume"),
        ))
        val audio = page("dp2", "Audio", listOf(
            tile(0, 0, 3, 3, "type" to "volume", "volume" to JSONObject().put("target", "apps"), "orientation" to "v", "title" to "Mixer"),
            tile(3, 0, 1, 1, "type" to "toggle", "toggle" to "mic", "title" to "Mic"),
            tile(4, 0, 1, 1, "type" to "toggle", "toggle" to "ptt", "title" to "Talk"),
            tile(3, 1, 1, 1, "type" to "button", "title" to "Dictation", "action" to JSONObject().put("kind", "dictate"), "icon" to JSONObject().put("kind", "builtin").put("name", "keyboard")),
            tile(4, 1, 1, 1, "type" to "button", "title" to "Screenshot", "action" to JSONObject().put("kind", "screenshot"), "icon" to JSONObject().put("kind", "builtin").put("name", "camera")),
            tile(3, 2, 2, 1, "type" to "info", "info" to "command", "command" to "uptime", "title" to "Uptime"),
        ))
        val work = page("dp3", "Work", listOf(info(0, 0, 3, 3, "sessions", "Claude Code"), info(3, 0, 2, 3, "procs", "Processes")))
        val o = JSONObject().put("version", 1).put("rev", 1).put("activeProfile", "work").put("autoSwitch", false).put("pcName", PC)
            .put("profiles", JSONArray(listOf(
                JSONObject().put("id", "work").put("name", "Work").put("match", JSONArray()).put("pages", JSONArray(listOf(home, audio, work))),
                JSONObject().put("id", "games").put("name", "Games").put("match", JSONArray()).put("pages", JSONArray(listOf(page("dg", "Games", emptyList())))),
                JSONObject().put("id", "music").put("name", "Music").put("match", JSONArray()).put("pages", JSONArray(listOf(page("dm", "Music", emptyList())))),
            )))
            .put("commands", JSONArray(listOf(JSONObject().put("id", "uptime").put("title", "Uptime").put("every", 60))))
        return Layout.from(o)
    }

    /** Readings that move a little over time ([t] = seconds). */
    fun state(t: Long): DeskState {
        val w = { a: Double, p: Double -> sin(t / p) * a }
        val cpu = 18 + w(9.0, 7.0) + w(4.0, 2.3)
        val now = java.time.Instant.now()
        return DeskState(
            headset = null, mouse = null,
            devs = listOf(
                NamedBattery("bt:demo1", "Headphones", "headset", DevBattery(72, false, true, 640)),
                NamedBattery("bt:demo2", "Mouse", "mouse", DevBattery(45, false, true, null)),
            ),
            pcName = PC,
            pc = PcInfo(cpu, 11_800_000_000L, 32_000_000_000L, 54.0 + w(3.0, 11.0), GpuInfo("Demo GPU", (24 + w(12.0, 5.0)).toInt(), 58, 2_400_000_000L, 8_000_000_000L)),
            claude = ClaudeLimits(LimitInfo(42.0, now.plusSeconds(2 * 3600 + 900)), LimitInfo(18.0, now.plusSeconds(4 * 86400)), null),
            audio = AudioInfo(0.62f, false, false, listOf(
                AppVolume("browser.exe", "Browser", 0.8f, false, true), AppVolume("music.exe", "Music", 0.55f, false, true),
                AppVolume("game.exe", "Game", 1f, false, false), AppVolume("chat.exe", "Chat", 0.4f, true, false),
            )),
            profile = "work", fg = "editor.exe",
            sessions = ClaudeSessions(true, 45, listOf(
                ClaudeSession("s1", "website", "working", "", now.epochSecond),
                ClaudeSession("s2", "api-server", "waiting", "Claude is waiting for your input", now.epochSecond - 60),
                ClaudeSession("s3", "notes", "done", "All tests pass.", now.epochSecond - 600),
            ), emptyList()),
            cmds = mapOf("uptime" to CmdOut("2 d 5 h 17 min", true, 3)),
            net = NetInfo((1_400_000 + w(600_000.0, 3.0)).toLong(), (180_000 + w(60_000.0, 4.0)).toLong(), 12),
        )
    }

    fun procs(): JSONObject = JSONObject().put("t", "procs").put("items", JSONArray(listOf(
        listOf("game.exe", "Game", 21.4, 3_200_000_000L, 1), listOf("browser.exe", "Browser", 6.8, 2_100_000_000L, 24),
        listOf("editor.exe", "Editor", 2.1, 900_000_000L, 6), listOf("music.exe", "Music", 1.2, 350_000_000L, 4),
        listOf("chat.exe", "Chat", 0.6, 420_000_000L, 5), listOf("svchost.exe", "Svchost", 0.4, 160_000_000L, 6),
    ).map { (id, n, c, m, k) -> JSONObject().put("id", id).put("name", n).put("cpu", c).put("mem", m).put("count", k).put("protected", id == "svchost.exe") }))
}
