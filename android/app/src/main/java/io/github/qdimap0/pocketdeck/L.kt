package io.github.qdimap0.pocketdeck

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

/**
 * App language: Russian or English, by the system language unless picked in the first-run setup /
 * settings. Every user-visible string goes through [tr]. A change applies after the screen is
 * recreated (the setup and settings do that).
 */
object L {
    private var sp: SharedPreferences? = null
    @Volatile private var cached: Boolean? = null

    fun init(context: Context) {
        if (sp != null) return
        sp = context.applicationContext.getSharedPreferences("app_lang", Context.MODE_PRIVATE)
        // Installs from before the setup existed already have settings: don't show it to them.
        if (sp?.contains(K_DONE) == false) {
            val old = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val desk = context.applicationContext.getSharedPreferences("desk_link", Context.MODE_PRIVATE)
            if (old.all.isNotEmpty() || desk.all.isNotEmpty()) sp?.edit()?.putBoolean(K_DONE, true)?.apply()
        }
    }

    /** "system" | "ru" | "en" */
    var mode: String
        get() = sp?.getString(K_MODE, "system") ?: "system"
        set(v) { sp?.edit()?.putString(K_MODE, v)?.apply(); cached = null }

    val ru: Boolean
        get() = cached ?: when (mode) {
            "ru" -> true
            "en" -> false
            else -> Locale.getDefault().language == "ru"
        }.also { cached = it }

    val locale: Locale get() = if (ru) Locale.forLanguageTag("ru") else Locale.ENGLISH

    fun tr(ru: String, en: String): String = if (this.ru) ru else en

    var firstRunDone: Boolean
        get() = sp?.getBoolean(K_DONE, false) ?: true
        set(v) { sp?.edit()?.putBoolean(K_DONE, v)?.apply() }

    private const val K_MODE = "mode"
    private const val K_DONE = "first_run_done"
}
