package io.github.qdimap0.pocketdeck.desk

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.launch
import io.github.qdimap0.pocketdeck.L

/**
 * First run (or after "Отозвать"): connect to the PC by QR, by 6-digit code, or by IP.
 * With [onClose] it adds one more PC (settings → «Добавить ПК»); the others stay paired.
 */
@Composable
fun PairScreen(vm: DeskViewModel, revokedFrom: String?, onClose: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var found by remember { mutableStateOf<List<FoundPc>>(emptyList()) }
    var host by remember { mutableStateOf("127.0.0.1") }
    var code by remember { mutableStateOf("") }

    suspend fun refresh() {
        found = listOf(FoundPc("127.0.0.1", L.tr("USB-кабель", "USB cable"), "")) + vm.link.discover()
    }
    LaunchedEffect(Unit) { refresh() }

    fun scanQr() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { b ->
                val raw = b.rawValue ?: return@addOnSuccessListener
                busy = true
                scope.launch {
                    error = vm.link.pairQr(raw)
                    busy = false
                    if (error == null) onClose?.invoke()
                }
            }
            .addOnFailureListener { error = L.tr("Сканер QR недоступен: введи код вручную", "QR scanner unavailable: enter the code manually") }
    }

    Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(Color(0xFF1B2A3A), Color.Black), radius = 1800f))) {
        Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout).padding(28.dp), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.Center) {
                Text(if (onClose != null) L.tr("Новый ПК", "New PC") else "PocketDeck", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                if (revokedFrom != null) {
                    Text(L.tr("Доступ к ПК «$revokedFrom» отозван. Подключись заново.", "Access to PC “$revokedFrom” was revoked. Connect again."), color = Red, fontSize = 15.sp)
                    Spacer(Modifier.height(8.dp))
                }
                Text(L.tr("На ПК нажми значок заряда в трее → «Подключить телефон». Откроется окно с QR-кодом.", "On the PC, click the battery icon in the tray → “Connect phone”. A window with a QR code will open."), color = Muted, fontSize = 15.sp)
                Spacer(Modifier.height(20.dp))
                Button(onClick = ::scanQr, enabled = !busy) { Text(L.tr("Сканировать QR-код", "Scan QR code"), fontSize = 16.sp) }
                Spacer(Modifier.height(12.dp))
                if (busy) Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(L.tr("Подключаюсь…", "Connecting…"), color = Muted)
                }
                error?.let { Text(it, color = Yellow, fontSize = 14.sp) }
                if (onClose != null) {
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = onClose) { Text(L.tr("← Назад", "← Back")) }
                }
            }
            Column(
                Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(24.dp)).background(Color.White.copy(alpha = 0.06f))
                    .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(24.dp)).padding(18.dp).verticalScroll(rememberScrollState()),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L.tr("Или по коду", "Or by code"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { scope.launch { refresh() } }) { Text(L.tr("Искать ПК", "Find PCs")) }
                    TextButton(onClick = { vm.setDemo(true) }) { Text(L.tr("Посмотреть демо", "Try the demo")) }
                }
                found.forEach { f ->
                    val sel = f.host == host
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = if (sel) 0.16f else 0.04f)).clickable { host = f.host }.padding(10.dp),
                    ) {
                        Text(f.pc.ifBlank { L.tr("ПК", "PC") }, color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text(f.host, color = Muted, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(host, { host = it.trim() }, label = { Text(L.tr("Адрес ПК (если не нашёлся)", "PC address (if not found)")) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    code, { code = it.filter(Char::isDigit).take(6) }, label = { Text(L.tr("6-значный код с экрана ПК", "6-digit code from the PC screen")) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                Button(enabled = !busy && code.length == 6 && host.isNotBlank(), onClick = {
                    busy = true
                    scope.launch {
                        error = vm.link.pairCode(host, code)
                        busy = false
                        if (error == null) onClose?.invoke()
                    }
                }) { Text(L.tr("Подключить", "Connect")) }
            }
        }
    }
}
