package io.github.qdimap0.pocketdeck.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.qdimap0.pocketdeck.L
import io.github.qdimap0.pocketdeck.spotify.SpotifyConfig

/**
 * Own Spotify app for every user: in development mode Spotify lets in only the accounts added to
 * the app, so a shared Client ID can't work for everyone. Shows the steps and the redirect URI.
 */
@Composable
fun SpotifySetupDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    val context = LocalContext.current
    var id by remember { mutableStateOf(SpotifyConfig.clientId) }
    val valid = SpotifyConfig.isValidClientId(id)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.tr("Свой Spotify Client ID", "Your Spotify Client ID")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Step("1", L.tr("Открой Spotify Developer Dashboard и войди своим аккаунтом Spotify.", "Open the Spotify Developer Dashboard and sign in with your Spotify account."))
                TextButton(onClick = { open(context, SpotifyConfig.DASHBOARD_URL) }) { Text(L.tr("Открыть Dashboard", "Open Dashboard")) }
                Step("2", L.tr("Create app: любое имя и описание. В Redirect URIs добавь ровно этот адрес:", "Create app: any name and description. Add exactly this address to Redirect URIs:"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SelectionContainer(Modifier.weight(1f)) { Text(SpotifyConfig.REDIRECT_URI, fontFamily = FontFamily.Monospace, fontSize = 14.sp) }
                    TextButton(onClick = { copy(context, SpotifyConfig.REDIRECT_URI) }) { Text(L.tr("Скопировать", "Copy")) }
                }
                Step("3", L.tr("В «Which API/SDKs» отметь Web API, сохрани.", "Under \"Which API/SDKs\" tick Web API and save."))
                Step("4", L.tr("Settings → User Management: добавь свой e-mail Spotify (в режиме разработки пускают только добавленных).", "Settings → User Management: add your Spotify e-mail (development mode lets in only added users)."))
                Step("5", L.tr("Скопируй Client ID из Basic Information и вставь сюда:", "Copy the Client ID from Basic Information and paste it here:"))
                OutlinedTextField(
                    id, { id = it.trim() }, singleLine = true, label = { Text("Client ID") },
                    isError = id.isNotEmpty() && !valid, modifier = Modifier.fillMaxWidth(),
                )
                if (id.isNotEmpty() && !valid) Text(L.tr("Client ID — 32 символа 0-9 и a-f", "A Client ID is 32 characters 0-9 and a-f"), fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Text(
                    L.tr("Без Spotify лирика тоже работает, когда музыка играет на самом телефоне.", "Lyrics work without Spotify too when the music plays on this phone."),
                    fontSize = 12.sp,
                )
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = { onSave(id) }) { Text(L.tr("Сохранить", "Save")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.tr("Отмена", "Cancel")) } },
    )
}

@Composable
private fun Step(n: String, text: String) {
    Row(Modifier.padding4()) {
        Text("$n. ", fontWeight = FontWeight.Bold)
        Text(text)
    }
}

private fun Modifier.padding4() = this.then(Modifier.fillMaxWidth())

private fun open(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("redirect uri", text))
}
