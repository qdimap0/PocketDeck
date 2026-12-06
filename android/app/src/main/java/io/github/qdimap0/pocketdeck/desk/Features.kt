package io.github.qdimap0.pocketdeck.desk

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.qdimap0.pocketdeck.L
import org.json.JSONObject

// ------------------------------------------------------------------ Claude Code sessions

/** status: "working" | "waiting" | "done". */
data class ClaudeSession(val id: String, val project: String, val status: String, val message: String, val updated: Long)

/** A permission prompt waiting for Allow / Deny. [danger] = needs a second tap. */
data class PermRequest(
    val id: String, val session: String, val project: String, val tool: String, val summary: String,
    val danger: Boolean, val created: Long,
)

data class ClaudeSessions(val approve: Boolean, val timeout: Int, val list: List<ClaudeSession>, val pending: List<PermRequest>) {
    val waiting: Boolean get() = pending.isNotEmpty() || list.any { it.status == "waiting" }
}

data class CmdOut(val out: String, val ok: Boolean, val age: Int)
data class NetInfo(val down: Long, val up: Long, val ping: Int?)
data class ProcItem(val id: String, val name: String, val cpu: Double, val mem: Long, val count: Int, val protected: Boolean)

/** A notification from the PC (webhook /api/notify or a Claude session event). */
data class DeskNotice(val id: Long, val title: String, val text: String, val kind: String)

internal object FeatureJson {
    fun sessions(o: JSONObject) = ClaudeSessions(
        approve = o.optBoolean("approve", true),
        timeout = o.optInt("timeout", 45),
        list = o.optJSONArray("list").objects().map {
            ClaudeSession(it.optString("id"), it.optString("project"), it.optString("status"), it.optString("message"), it.optLong("updated"))
        },
        pending = o.optJSONArray("pending").objects().map(::perm),
    )

    fun perm(o: JSONObject) = PermRequest(
        o.optString("id"), o.optString("session"), o.optString("project"), o.optString("tool"), o.optString("summary"),
        o.optBoolean("danger"), o.optLong("created"),
    )

    fun cmds(o: JSONObject): Map<String, CmdOut> = o.keys().asSequence().associateWith { k ->
        val c = o.optJSONObject(k) ?: JSONObject()
        CmdOut(c.optString("out"), c.optBoolean("ok", true), c.optInt("age"))
    }

    fun net(o: JSONObject) = NetInfo(o.optLong("down"), o.optLong("up"), if (o.isNull("ping") || !o.has("ping")) null else o.optInt("ping"))

    fun procs(o: JSONObject) = o.optJSONArray("items").objects().map {
        ProcItem(it.optString("id"), it.optString("name"), it.optDouble("cpu"), it.optLong("mem"), it.optInt("count", 1), it.optBoolean("protected"))
    }
}

/** "1.2 МБ/с", "340 КБ/с". */
fun speed(bytesPerSec: Long): String = when {
    bytesPerSec >= 1_048_576 -> String.format(java.util.Locale.US, L.tr("%.1f МБ/с", "%.1f MB/s"), bytesPerSec / 1_048_576.0)
    bytesPerSec >= 1024 -> L.tr("${bytesPerSec / 1024} КБ/с", "${bytesPerSec / 1024} KB/s")
    else -> L.tr("$bytesPerSec Б/с", "$bytesPerSec B/s")
}

fun mb(bytes: Long): String = if (bytes >= 1_073_741_824) gb(bytes) + L.tr(" ГБ", " GB") else L.tr("${bytes / 1_048_576} МБ", "${bytes / 1_048_576} MB")

// ------------------------------------------------------------------ phone battery (battery care)

/** [temp] in °C; [fullSinceMs] = elapsedRealtime when it reached 100 % on the charger (null otherwise). */
data class PhoneBattery(val pct: Int, val plugged: Boolean, val temp: Float, val fullSinceMs: Long?) {
    companion object {
        /** Warn after this long at 100 % (3 h; debug builds can lower it for tests). */
        @Volatile var FULL_WARN_MS = 3 * 3600_000L
        const val HOT_C = 40f
    }
}

// ------------------------------------------------------------------ system notifications

object DeskNotifier {
    private const val CHANNEL = "desk_events"
    private var nextId = 2000

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, L.tr("Стол: события с ПК", "Desk: events from the PC"), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = L.tr("Claude Code закончил или ждёт ответа, уведомления от скриптов на ПК", "Claude Code finished or is waiting for a reply, notifications from scripts on the PC")
                },
            )
        }
    }

    fun show(ctx: Context, title: String, text: String) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        ensureChannel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, DeskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title.ifBlank { L.tr("ПК", "PC") })
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(nextId++, n) }
    }
}

// ------------------------------------------------------------------ automatic page switching

/** Why the desk wants another page. Ordered by priority (Claude first). */
enum class RuleKind {
    Claude, Game, Music;

    val label: String
        get() = when (this) {
            Claude -> L.tr("Claude Code ждёт ответа", "Claude Code is waiting for a reply")
            Game -> L.tr("Запущена игра", "A game is running")
            Music -> L.tr("Играет музыка", "Music is playing")
        }
}

/** Where to go: profile + page. */
data class PageRef(val profile: String, val page: String)

/** A switch the desk proposes, with a countdown. */
data class PendingSwitch(val kind: RuleKind, val target: PageRef, val pageName: String)

object Rules {
    private val MUSIC_APPS = setOf("spotify.exe", "yandexmusic.exe", "applemusic.exe", "music.ui.exe", "itunes.exe", "deezer.exe", "tidal.exe", "foobar2000.exe", "aimp.exe", "vlc.exe")

    fun musicPlaying(s: DeskState?, phonePlaying: Boolean): Boolean =
        phonePlaying || s?.audio?.apps?.any { it.active && it.id in MUSIC_APPS } == true

    /** Page a rule goes to: the one picked in settings, else a sensible page of the layout. */
    fun target(kind: RuleKind, l: Layout, chosen: String?): PageRef? {
        chosen?.split('/')?.takeIf { it.size == 2 }?.let { (pr, pg) ->
            if (l.profiles.any { p -> p.id == pr && p.pages.any { it.id == pg } }) return PageRef(pr, pg)
        }
        fun find(pred: (Tile) -> Boolean): PageRef? {
            for (p in l.profiles) for (pg in p.pages) if (pg.tiles.any { t -> pred(t) || t.items.any(pred) }) return PageRef(p.id, pg.id)
            return null
        }
        return when (kind) {
            RuleKind.Claude -> find { it.info == "sessions" }
            RuleKind.Music -> l.profiles.flatMap { p -> p.pages.map { p to it } }
                .filter { (_, pg) -> pg.tiles.any { it.info == "lyrics" } }
                .maxByOrNull { (_, pg) -> pg.tiles.filter { it.info == "lyrics" }.maxOf { it.w * it.h } }
                ?.let { (p, pg) -> PageRef(p.id, pg.id) }
            RuleKind.Game -> l.profiles.firstOrNull { it.id == "games" }?.pages?.firstOrNull()?.let { PageRef("games", it.id) }
                ?: find { it.action?.optString("target")?.let { t -> t.startsWith("steam://") || t.startsWith("com.epicgames") || t.startsWith("uplay://") } == true }
        }
    }

    fun pageName(l: Layout, r: PageRef): String {
        val p = l.profiles.firstOrNull { it.id == r.profile } ?: return ""
        val pg = p.pages.firstOrNull { it.id == r.page } ?: return p.name
        return if (p.pages.size > 1) "${p.name} · ${pg.name}" else p.name
    }
}
