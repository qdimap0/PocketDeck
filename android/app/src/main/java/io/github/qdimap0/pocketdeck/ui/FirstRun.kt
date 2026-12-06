package io.github.qdimap0.pocketdeck.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.qdimap0.pocketdeck.L
import io.github.qdimap0.pocketdeck.spotify.SpotifyAuth

/**
 * First start: language, then what the app does and the optional Spotify setup.
 * [onDone] gets true when the language changed (the caller recreates the screen).
 */
@Composable
fun FirstRunDialog(onDone: (languageChanged: Boolean) -> Unit) {
    val start = remember { L.mode }
    var mode by remember { mutableStateOf(start) }
    var spotify by remember { mutableStateOf(false) }
    val ru = when (mode) { "ru" -> true; "en" -> false; else -> L.ru }
    fun t(r: String, e: String) = if (ru) r else e
    if (spotify) {
        SpotifySetupDialog(onDismiss = { spotify = false }) { id -> SpotifyAuth.setClientId(id); spotify = false }
        return
    }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(t("Добро пожаловать", "Welcome")) },
        text = {
            Column {
                Text(t("Язык", "Language"), fontSize = 13.sp)
                Row {
                    listOf("system" to t("Как в системе", "System"), "ru" to "Русский", "en" to "English").forEach { (k, n) ->
                        FilterChip(selected = mode == k, onClick = { mode = k }, label = { Text(n) }, modifier = Modifier)
                        Spacer(Modifier.height(0.dp))
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(t(
                    "• PocketDeck — сенсорная панель для ПК: плитки, метрики, микшер, сессии Claude Code.\n" +
                        "• На ПК нужен агент PocketDeck Agent, подключение по QR-коду или кабелю USB.\n" +
                        "• Spotify не обязателен: лирика работает и для музыки на телефоне. Для музыки с ПК нужен свой Spotify Client ID.",
                    "• PocketDeck is a touch panel for your PC: tiles, metrics, mixer, Claude Code sessions.\n" +
                        "• The PC needs PocketDeck Agent; pair by QR code or USB cable.\n" +
                        "• Spotify is optional: lyrics also work for music on the phone. Music on the PC needs your own Spotify Client ID.",
                ), fontSize = 14.sp)
                TextButton(onClick = { L.mode = mode; spotify = true }) { Text(t("Настроить Spotify…", "Set up Spotify…")) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                L.mode = mode
                L.firstRunDone = true
                onDone(mode != start)
            }) { Text(t("Готово", "Done")) }
        },
    )
}
