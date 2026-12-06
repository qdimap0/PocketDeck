package io.github.qdimap0.pocketdeck.desk

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import io.github.qdimap0.pocketdeck.L

private val Panel = Color(0xF2181820)

@Composable
private fun BigButton(text: String, bg: Color, fg: Color = Color.White, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(18.dp)).background(bg).clickable(onClick = onClick).padding(horizontal = 22.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
}

/**
 * Claude Code asks for a permission. Dangerous commands need a second tap on «Разрешить».
 * The countdown is the PC's: when it runs out the prompt moves to the PC (as without the panel).
 */
@Composable
fun PermissionOverlay(r: PermRequest, timeout: Int, onDecide: (Boolean, Boolean) -> Unit, onLater: () -> Unit) {
    var armed by remember(r.id) { mutableStateOf(false) }
    val shownAt = remember(r.id) { SystemClock.elapsedRealtime() }
    var left by remember(r.id) { mutableIntStateOf(timeout) }
    LaunchedEffect(r.id) {
        // created is the PC clock; count from when we saw it, minus what had already passed.
        val already = ((System.currentTimeMillis() / 1000) - r.created).coerceIn(0, timeout.toLong()).toInt()
        while (true) {
            left = (timeout - already - ((SystemClock.elapsedRealtime() - shownAt) / 1000).toInt()).coerceAtLeast(0)
            if (left == 0) break
            delay(500)
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickable(enabled = false) {}, contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth(0.8f).clip(RoundedCornerShape(26.dp)).background(Panel)
                .border(1.5.dp, (if (r.danger) Red else Yellow).copy(alpha = 0.7f), RoundedCornerShape(26.dp)).padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Claude Code · ${r.project}", color = Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(if (left > 0) L.tr("$left с, потом решаешь на ПК", "$left s, then you decide on the PC") else L.tr("решение на ПК", "decide on the PC"), color = Muted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(6.dp))
            Text(L.tr("Разрешить «${r.tool}»?", "Allow “${r.tool}”?"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (r.danger) Text(L.tr("Опасная команда: нужно подтвердить дважды", "Dangerous command: confirm twice"), color = Red, fontSize = 13.sp)
            if (r.summary.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().heightIn(max = 130.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.07f)).verticalScroll(rememberScrollState()).padding(10.dp)) {
                    Text(r.summary, color = Color.White, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                BigButton(L.tr("Запретить", "Deny"), Color.White.copy(alpha = 0.12f)) { onDecide(false, false) }
                when {
                    !r.danger -> BigButton(L.tr("Разрешить", "Allow"), Green, Color.Black) { onDecide(true, false) }
                    !armed -> BigButton(L.tr("Разрешить…", "Allow…"), Red.copy(alpha = 0.6f)) { armed = true }
                    else -> BigButton(L.tr("Точно разрешить", "Really allow"), Red) { onDecide(true, true) }
                }
                Spacer(Modifier.weight(1f))
                Text(L.tr("Решу на ПК", "Decide on PC"), color = Muted, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onLater).padding(8.dp))
            }
        }
    }
}

/** Notifications from the PC, top right; each hides after 10 s or on tap. */
@Composable
fun NoticeStack(list: List<DeskNotice>, onDismiss: (Long) -> Unit, modifier: Modifier) {
    Column(modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        list.forEach { n ->
            LaunchedEffect(n.id) { delay(10_000); onDismiss(n.id) }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel)
                    .border(1.dp, (if (n.kind == "claude") Orange else Blue).copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                    .clickable { onDismiss(n.id) }.padding(12.dp),
            ) {
                Text(n.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                if (n.text.isNotBlank()) Text(n.text, color = Muted, fontSize = 12.sp, maxLines = 3)
            }
        }
    }
}

/**
 * Auto page switch with a countdown. The countdown stands still while the screen is being touched
 * ([lastTouch] = elapsedRealtime of the last touch).
 */
@Composable
fun SwitchCountdown(p: PendingSwitch, seconds: Int, lastTouch: LongArray, onGo: () -> Unit, onStay: () -> Unit, modifier: Modifier) {
    var left by remember(p) { mutableIntStateOf(seconds) }
    LaunchedEffect(p) {
        var ms = seconds * 1000L
        while (ms > 0) {
            delay(250)
            if (SystemClock.elapsedRealtime() - lastTouch[0] > 1_500) ms -= 250
            left = ((ms + 999) / 1000).toInt()
        }
        onGo()
    }
    Row(
        modifier.clip(RoundedCornerShape(20.dp)).background(Panel).border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(L.tr("${p.kind.label} → «${p.pageName}» через $left с", "${p.kind.label} → “${p.pageName}” in $left s"), color = Color.White, fontSize = 13.sp)
        Spacer(Modifier.width(12.dp))
        SmallChip(L.tr("Остаться", "Stay"), onStay)
        Spacer(Modifier.width(8.dp))
        SmallChip(L.tr("Перейти", "Go"), onGo)
    }
}
