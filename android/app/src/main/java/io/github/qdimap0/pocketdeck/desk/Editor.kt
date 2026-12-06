package io.github.qdimap0.pocketdeck.desk

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.qdimap0.pocketdeck.L
import io.github.qdimap0.pocketdeck.media.NowPlayingRepository
import io.github.qdimap0.pocketdeck.spotify.SpotifyAccount
import io.github.qdimap0.pocketdeck.spotify.SpotifyAuth
import io.github.qdimap0.pocketdeck.spotify.SpotifyConfig
import io.github.qdimap0.pocketdeck.ui.SpotifySetupDialog
import org.json.JSONArray
import org.json.JSONObject

private val DialogBg = Color(0xF2141419)

/** Big scrollable dialog for the landscape phone screen. */
@Composable
fun DeskDialog(title: String, onDismiss: () -> Unit, actions: @Composable () -> Unit = {}, content: LazyListScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.fillMaxWidth(0.86f).fillMaxHeight(0.92f).clip(RoundedCornerShape(28.dp)).background(DialogBg)
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(28.dp)).padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                actions()
                TextButton(onClick = onDismiss) { Text(L.tr("Закрыть", "Close")) }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

@Composable
private fun SectionTitle(text: String) = Text(text, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))

@Composable
private fun SwitchRow(title: String, sub: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 15.sp)
            sub?.let { Text(it, color = Muted, fontSize = 12.sp) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choice(options: List<Pair<String, String>>, selected: String?, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (id, label) -> FilterChip(selected = id == selected, onClick = { onSelect(id) }, label = { Text(label) }) }
    }
}

@Composable
private fun PickCard(title: String, sub: String? = null, image: ImageBitmap? = null, vector: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.06f)).clickable(onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
            when {
                image != null -> Image(image, null, Modifier.size(40.dp), contentScale = ContentScale.Crop)
                vector != null -> Icon(vector, null, tint = Color.White, modifier = Modifier.size(24.dp))
                else -> Text(title.take(1), color = Color.White)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            sub?.let { Text(it, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

// ------------------------------------------------------------------ settings

@Composable
fun SettingsDialog(vm: DeskViewModel, status: LinkStatus, onDismiss: () -> Unit, onAddPc: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val account by SpotifyAuth.account.collectAsStateWithLifecycle()
    var spotifySetup by remember { mutableStateOf(false) }
    if (spotifySetup) SpotifySetupDialog(onDismiss = { spotifySetup = false }) { id -> SpotifyAuth.setClientId(id); spotifySetup = false }
    val s by vm.settings.collectAsStateWithLifecycle()
    val pcs by vm.link.pcs.collectAsStateWithLifecycle()
    /** (agentId, "name" | "ip") being edited, with the text field value. */
    var edit by remember { mutableStateOf<Pair<String, String>?>(null) }
    var text by remember { mutableStateOf("") }
    val pickWallpaper = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(vm::setWallpaper) }
    DeskDialog(L.tr("Настройки стола", "Desk settings"), onDismiss) {
        item {
            val c = status as? LinkStatus.Connected
            Text(
                if (c != null) L.tr("Подключено к «${c.pc}» по ${if (c.usb) "USB" else "Wi-Fi (${c.host})"}", "Connected to \"${c.pc}\" via ${if (c.usb) "USB" else "Wi-Fi (${c.host})"}") else L.tr("Ищу ПК…", "Looking for PC…"),
                color = if (c != null) Green else Yellow, fontSize = 14.sp,
            )
        }
        item { SectionTitle(L.tr("Компьютеры", "Computers")) }
        item { Text(L.tr("Подключаюсь сам к тому, что нашёлся в этой сети (если несколько — к последнему). Плитки и профили хранятся на каждом ПК свои.", "Connects automatically to the PC found on this network (the last one if several). Each PC keeps its own tiles and profiles."), color = Muted, fontSize = 12.sp) }
        items(pcs, key = { it.agentId }) { pc ->
            val current = (status as? LinkStatus.Connected)?.agentId == pc.agentId
            Column(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = if (current) 0.14f else 0.05f)).padding(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(pc.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        val c = status as? LinkStatus.Connected
                        Text(
                            when {
                                current && c != null -> L.tr("подключён по ${if (c.usb) "USB" else "Wi-Fi"}", "connected via ${if (c.usb) "USB" else "Wi-Fi"}")
                                pc.hosts.isNotEmpty() -> L.tr("был по адресу ${pc.hosts.first()}", "last seen at ${pc.hosts.first()}")
                                else -> L.tr("не подключался по Wi-Fi", "never connected via Wi-Fi")
                            },
                            color = if (current) Green else Muted, fontSize = 12.sp,
                        )
                    }
                    if (!current) TextButton(onClick = { vm.link.choose(pc.agentId) }) { Text(L.tr("Подключить", "Connect")) }
                }
                Row {
                    TextButton(onClick = { edit = pc.agentId to "name"; text = pc.name }) { Text(L.tr("Имя", "Name")) }
                    TextButton(onClick = { edit = pc.agentId to "ip"; text = pc.manualHost }) { Text(L.tr("IP вручную", "Manual IP")) }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { vm.link.unpair(pc.agentId); if (pcs.size <= 1) onDismiss() }) { Text(L.tr("Забыть", "Forget"), color = Red) }
                }
                if (edit?.first == pc.agentId) {
                    val isName = edit?.second == "name"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(text, { text = it }, label = { Text(if (isName) L.tr("Название (Дом, Работа…)", "Name (Home, Work…)") else L.tr("IP ПК (запасной вариант)", "PC IP (fallback)")) }, singleLine = true, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            if (isName) vm.link.rename(pc.agentId, text) else vm.link.setManualHost(pc.agentId, text)
                            edit = null
                        }) { Text(L.tr("Сохранить", "Save")) }
                    }
                }
            }
        }
        item { TextButton(onClick = { onDismiss(); onAddPc() }) { Text(L.tr("+ Добавить ПК", "+ Add PC")) } }
        item { SwitchRow(L.tr("Демо-режим", "Demo mode"), L.tr("Выдуманный ПК и данные — посмотреть, как всё выглядит, без агента", "A made-up PC and readings — see how it looks without the agent"), vm.demo) { v -> vm.setDemo(v) } }
        item { SectionTitle(L.tr("Язык / Language", "Language / Язык")) }
        item {
            Choice(listOf("system" to L.tr("Как в системе", "System"), "ru" to "Русский", "en" to "English"), L.mode) { m ->
                if (m != L.mode) { L.mode = m; (context as? android.app.Activity)?.recreate() }
            }
        }
        item { SectionTitle("Spotify") }
        item {
            when (val acc = account) {
                is SpotifyAccount.LoggedIn -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L.tr("Аккаунт: ", "Account: ") + acc.displayName, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { SpotifyAuth.logout() }) { Text(L.tr("Выйти", "Log out")) }
                }
                SpotifyAccount.NotConfigured -> PickCard(L.tr("Подключить Spotify", "Connect Spotify"), L.tr("Нужен свой Client ID — покажу, как получить", "Needs your own Client ID — shows how to get one")) { spotifySetup = true }
                else -> PickCard(L.tr("Войти в Spotify", "Log in to Spotify"), L.tr("Лирика и обложка для музыки, которая играет на ПК", "Lyrics and cover art for music playing on the PC")) { SpotifyAuth.startLogin(context) }
            }
        }
        if (account !is SpotifyAccount.NotConfigured) item {
            TextButton(onClick = { spotifySetup = true }) { Text("Client ID: " + SpotifyConfig.clientId.take(6) + "…  " + L.tr("(изменить)", "(change)")) }
        }
        item {
            val granted = remember { NowPlayingRepository.hasPermission(context) }
            if (!granted) PickCard(
                L.tr("Лирика для музыки на телефоне", "Lyrics for music on the phone"),
                L.tr("Нужен доступ к уведомлениям: так видно, что играет", "Needs notification access to see what is playing"),
            ) { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        item { SwitchRow(L.tr("Музыка (Spotify)", "Music (Spotify)"), L.tr("Плитка лирики и обложка на фоне. Выключи, если не пользуешься", "Lyrics tile and album art background. Turn off if unused"), s.showMusic) { v -> vm.updateSettings { copy(showMusic = v) } } }
        item { SwitchRow(L.tr("Размытие под плитками", "Blur behind tiles"), L.tr("Настоящее стекло (Haze). Красивее, но тяжелее при свайпах", "Real glass (Haze). Prettier, but heavier when swiping"), !s.simpleGlass) { v -> vm.updateSettings { copy(simpleGlass = !v) } } }
        item { SwitchRow(L.tr("Параллакс по гироскопу", "Gyroscope parallax"), null, s.parallax) { v -> vm.updateSettings { copy(parallax = v) } } }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L.tr("Обои вместо обложки", "Wallpaper instead of album art"), color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { pickWallpaper.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text(L.tr("Выбрать", "Choose")) }
                if (s.useWallpaper) TextButton(onClick = { vm.updateSettings { copy(useWallpaper = false) } }) { Text(L.tr("Убрать", "Remove")) }
            }
        }
        item { SectionTitle(L.tr("Автопереключение страниц", "Auto page switching")) }
        item { SwitchRow(L.tr("Переключать страницы само", "Switch pages automatically"), L.tr("С обратным отсчётом «Остаться / Перейти»; пока трогаешь экран — отсчёт стоит", "With a \"Stay / Go\" countdown; paused while you touch the screen"), s.rules) { v -> vm.updateSettings { copy(rules = v) } } }
        if (s.rules) {
            val l = vm.layout.value
            val pages = l?.profiles?.flatMap { p -> p.pages.map { pg -> "${p.id}/${pg.id}" to (if (p.pages.size > 1) "${p.name} · ${pg.name}" else p.name) } }.orEmpty()
            RuleKind.entries.forEach { k ->
                item {
                    val on = when (k) { RuleKind.Claude -> s.ruleClaude; RuleKind.Game -> s.ruleGame; RuleKind.Music -> s.ruleMusic }
                    SwitchRow(k.label, when (k) {
                        RuleKind.Claude -> L.tr("→ страница с плиткой «Сессии Claude Code»", "→ page with the \"Claude Code sessions\" tile")
                        RuleKind.Game -> L.tr("игра из библиотеки на переднем плане → игровая страница", "library game in foreground → gaming page")
                        RuleKind.Music -> L.tr("музыка на телефоне или в Spotify и т.п. на ПК → страница с лирикой", "music on the phone or Spotify etc. on the PC → lyrics page")
                    }, on) { v -> vm.updateSettings { when (k) { RuleKind.Claude -> copy(ruleClaude = v); RuleKind.Game -> copy(ruleGame = v); RuleKind.Music -> copy(ruleMusic = v) } } }
                }
                if (pages.isNotEmpty()) item {
                    var sel by remember { mutableStateOf(vm.ruleTarget(k)) }
                    Choice(listOf("" to L.tr("авто", "auto")) + pages, sel) { v -> sel = v; vm.setRuleTarget(k, v) }
                }
            }
            item { Choice(listOf(3, 5, 10, 15).map { "$it" to L.tr("отсчёт $it с", "countdown $it s") }, s.ruleDelay.toString()) { v -> vm.updateSettings { copy(ruleDelay = v.toInt()) } } }
            item { Text(L.tr("«Нет активности N минут → ночные часы» — в разделе «Защита экрана» ниже.", "\"No activity for N minutes → night clock\" is under \"Screen protection\" below."), color = Muted, fontSize = 12.sp) }
        }
        item { SectionTitle(L.tr("Уведомления и батарея", "Notifications & battery")) }
        item { SwitchRow(L.tr("Уведомления от ПК", "PC notifications"), L.tr("Claude Code закончил / ждёт ответа, POST /api/notify от твоих скриптов", "Claude Code finished / awaiting reply, POST /api/notify from your scripts"), s.notifications) { v -> vm.updateSettings { copy(notifications = v) } } }
        item { SwitchRow(L.tr("Предупреждать о батарее", "Battery warnings"), L.tr("Если телефон долго держится на 100% или греется выше 40 °C", "If the phone stays at 100% for long or heats above 40 °C"), s.batteryWarn) { v -> vm.updateSettings { copy(batteryWarn = v) } } }
        item { Text(L.tr("Телефон всё время на зарядке: включи в HyperOS «Настройки → Батарея → Защита батареи / Оптимизированная зарядка», чтобы он не стоял на 100%.", "Phone always on charge: in HyperOS enable \"Settings → Battery → Battery protection / Optimized charging\" so it doesn't sit at 100%."), color = Muted, fontSize = 12.sp) }
        item { SectionTitle(L.tr("Экран", "Screen")) }
        item { SwitchRow(L.tr("Не гасить экран", "Keep screen on"), L.tr("Всегда, пока открыт PocketDeck. Выключи — будет не гаснуть только на зарядке", "Always while PocketDeck is open. Turn off to keep it on only while charging"), s.keepOn) { v -> vm.updateSettings { copy(keepOn = v) } } }
        item { SectionTitle(L.tr("Защита экрана (AMOLED)", "Screen protection (AMOLED)")) }
        item { SwitchRow(L.tr("Без касаний — ночной режим", "Night mode when idle"), L.tr("Часы на чёрном или затемнение. Интерфейс и так сдвигается на 2 px каждые 2 минуты", "Clock on black or dimming. The UI already shifts by 2 px every 2 minutes"), s.idleEnabled) { v -> vm.updateSettings { copy(idleEnabled = v) } } }
        item {
            Choice(listOf(1, 2, 5, 10, 15, 30).map { "$it" to L.tr("$it мин", "$it min") }, s.idleMinutes.toString()) { v -> vm.updateSettings { copy(idleMinutes = v.toInt()) } }
        }
        item {
            Choice(listOf("night" to L.tr("Ночные часы", "Night clock"), "dim" to L.tr("Просто затемнить", "Just dim")), if (s.nightClock) "night" else "dim") { v ->
                vm.updateSettings { copy(nightClock = v == "night") }
            }
        }
    }
}

// ------------------------------------------------------------------ add tile

@Composable
fun AddTileDialog(vm: DeskViewModel, icons: Map<String, ImageBitmap>, audioApps: List<AppVolume>, onDismiss: () -> Unit, onAdd: (Tile) -> Unit) {
    val games by vm.games.collectAsStateWithLifecycle()
    val apps by vm.apps.collectAsStateWithLifecycle()
    var tab by remember { mutableStateOf("games") }
    var query by remember { mutableStateOf("") }
    var keys by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { if (games.isEmpty() || apps.isEmpty()) vm.requestPcLists() }
    LaunchedEffect(games, tab) { if (tab == "games") games.forEach { vm.icons.request(it.icon) } }

    fun tile(type: String, title: String, w: Int = 1, h: Int = 1, icon: IconRef? = null, action: JSONObject? = null,
             info: String? = null, toggle: String? = null, volume: String? = null) =
        Tile("", 0, 0, w, h, type, title, icon = icon, action = action, info = info, toggle = toggle, volumeTarget = volume)
    fun launch(target: String) = JSONObject().put("kind", "launch").put("target", target).put("args", "")

    DeskDialog(L.tr("Добавить плитку", "Add tile"), onDismiss) {
        item {
            Choice(listOf("games" to L.tr("Игры", "Games"), "apps" to L.tr("Приложения", "Apps"), "info" to L.tr("Инфо", "Info"), "audio" to L.tr("Звук", "Sound"), "action" to L.tr("Действие", "Action"), "system" to L.tr("Система", "System")), tab) { tab = it }
        }
        when (tab) {
            "games" -> {
                if (games.isEmpty()) item { Text(L.tr("Получаю список игр с ПК…", "Getting game list from PC…"), color = Muted) }
                items(games, key = { it.target }) { g ->
                    PickCard(g.name, g.source, image = g.icon?.let { icons[it.key] }) {
                        onAdd(tile("button", g.name, 1, 2, icon = g.icon, action = launch(g.target)))
                    }
                }
            }
            "apps" -> {
                item { OutlinedTextField(query, { query = it }, label = { Text(L.tr("Поиск", "Search")) }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
                val list = apps.filter { query.isBlank() || it.name.contains(query, ignoreCase = true) }.take(60)
                items(list, key = { it.target }) { a ->
                    LaunchedEffect(a.target) { vm.icons.request(a.icon) }
                    PickCard(a.name, a.target.substringAfterLast('\\'), image = a.icon?.let { icons[it.key] }) {
                        onAdd(tile("button", a.name, icon = a.icon, action = launch(a.target)))
                    }
                }
            }
            "info" -> {
                val infos = listOf(
                    Triple("headset", L.tr("Наушники", "Headphones"), 1 to 1), Triple("mouse", L.tr("Мышь", "Mouse"), 1 to 1), Triple("cpu", L.tr("CPU (2×1 — с графиком)", "CPU (2×1 — with graph)"), 2 to 1),
                    Triple("gpu", L.tr("GPU (2×1 — с графиком)", "GPU (2×1 — with graph)"), 2 to 1), Triple("ram", "RAM", 1 to 1), Triple("claude", L.tr("Лимиты Claude", "Claude limits"), 1 to 1),
                    Triple("clock", L.tr("Часы", "Clock"), 2 to 1), Triple("lyrics", L.tr("Лирика", "Lyrics"), 2 to 2),
                    Triple("sessions", L.tr("Сессии Claude Code", "Claude Code sessions"), 2 to 2), Triple("phone", L.tr("Батарея телефона", "Phone battery"), 1 to 1),
                    Triple("net", L.tr("Сеть: скорость и пинг", "Network: speed & ping"), 1 to 1), Triple("procs", L.tr("Топ процессов", "Top processes"), 2 to 2),
                )
                // Battery devices this PC actually has (HID dongles and Bluetooth).
                items(vm.link.state.value?.devs.orEmpty(), key = { it.id }) { d ->
                    PickCard(L.tr("Заряд: ${d.name}", "Battery: ${d.name}"), "1×1", vector = if (d.kind == "mouse") DeskIcons.Mouse else DeskIcons.Headphones) {
                        onAdd(tile("info", d.name, info = "battery").copy(device = d.id))
                    }
                }
                items(infos) { (kind, title, size) ->
                    PickCard(title, "${size.first}×${size.second}", vector = DeskIcons.Chart) { onAdd(tile("info", title.substringBefore(" ("), size.first, size.second, info = kind)) }
                }
                val commands = vm.layout.value?.commands.orEmpty()
                item { SectionTitle(L.tr("Команды PowerShell (задаются на ПК в layout.json → \"commands\")", "PowerShell commands (set on the PC in layout.json → \"commands\")")) }
                if (commands.isEmpty()) item { Text(L.tr("На ПК пока нет команд", "No commands on the PC yet"), color = Muted, fontSize = 12.sp) }
                items(commands, key = { "cmd" + it.id }) { c ->
                    PickCard(L.tr("Команда: ${c.title}", "Command: ${c.title}"), L.tr("каждые ${c.every} с · 2×1", "every ${c.every} s · 2×1"), vector = DeskIcons.Bolt) {
                        onAdd(tile("info", c.title, 2, 1, info = "command").copy(command = c.id))
                    }
                }
                item {
                    PickCard(L.tr("Smart Stack: CPU · GPU · RAM · Сеть", "Smart Stack: CPU · GPU · RAM · Network"), L.tr("несколько плиток в одной ячейке, листай вверх-вниз", "several tiles in one cell, swipe up/down"), vector = DeskIcons.Chart) {
                        val kids = listOf("cpu" to "CPU", "gpu" to "GPU", "ram" to "RAM", "net" to L.tr("Сеть", "Network")).map { (k, n) -> tile("info", n, info = k).copy(id = newId("t")) }
                        onAdd(tile("stack", L.tr("Стек", "Stack"), 1, 1).copy(items = kids))
                    }
                }
            }
            "audio" -> {
                item { PickCard(L.tr("Микрофон вкл/выкл", "Mic on/off"), vector = DeskIcons.Mic) { onAdd(tile("toggle", L.tr("Микрофон", "Mic"), toggle = "mic")) } }
                item { PickCard(L.tr("Звук вкл/выкл", "Sound on/off"), vector = DeskIcons.Mute) { onAdd(tile("toggle", L.tr("Звук", "Sound"), toggle = "mute")) } }
                item { PickCard("Push-to-talk", L.tr("держишь — микрофон включён, отпустил или пропала связь — выключен", "hold — mic on; release or lose connection — off"), vector = DeskIcons.Mic) { onAdd(tile("toggle", L.tr("Говорить", "Talk"), toggle = "ptt")) } }
                item { PickCard(L.tr("Диктовка", "Dictation"), L.tr("говоришь в телефон — текст печатается в активное окно ПК", "speak into the phone — text is typed into the active PC window"), vector = DeskIcons.Mic) {
                    onAdd(tile("button", L.tr("Диктовка", "Dictation"), icon = IconRef.builtin("keyboard"), action = JSONObject().put("kind", "dictate")))
                } }
                item { PickCard(L.tr("Громкость (ползунок)", "Volume (slider)"), "2×1", vector = DeskIcons.VolumeUp) { onAdd(tile("volume", L.tr("Громкость", "Volume"), 2, 1, volume = "master")) } }
                item { PickCard(L.tr("Микшер: все программы", "Mixer: all apps"), "2×2", vector = DeskIcons.VolumeUp) { onAdd(tile("volume", L.tr("Микшер", "Mixer"), 2, 2, volume = "apps")) } }
                items(audioApps, key = { it.id }) { a ->
                    PickCard(L.tr("Громкость: ${a.name}", "Volume: ${a.name}"), a.id, vector = DeskIcons.VolumeDown) { onAdd(tile("volume", a.name, 2, 1, volume = a.id)) }
                }
            }
            "action" -> {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(keys, { keys = it }, label = { Text(L.tr("Хоткей, например ctrl+shift+m", "Hotkey, e.g. ctrl+shift+m")) }, singleLine = true, modifier = Modifier.weight(1f))
                        TextButton(enabled = keys.isNotBlank(), onClick = {
                            onAdd(tile("button", keys, icon = IconRef.builtin("keyboard"), action = JSONObject().put("kind", "hotkey").put("keys", keys.trim())))
                        }) { Text(L.tr("Добавить", "Add")) }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(target, { target = it }, label = { Text(L.tr("Программа, папка или ссылка на ПК", "Program, folder or link on the PC")) }, singleLine = true, modifier = Modifier.weight(1f))
                        TextButton(enabled = target.isNotBlank(), onClick = {
                            val t = target.trim()
                            val icon = if (t.startsWith("http")) IconRef.builtin("globe") else IconRef("path", path = t)
                            onAdd(tile("button", t.substringAfterLast('\\').substringAfterLast('/').ifBlank { t }, icon = icon, action = launch(t)))
                        }) { Text(L.tr("Добавить", "Add")) }
                    }
                }
                item { Text(L.tr("Новые пути запуска ПК покажет на подтверждение при первом нажатии.", "The PC will ask you to confirm new launch paths on first tap."), color = Muted, fontSize = 12.sp) }
                val media = listOf("playpause" to L.tr("Пауза / воспроизведение", "Play / pause"), "prev" to L.tr("Предыдущий", "Previous"), "next" to L.tr("Следующий", "Next"), "volup" to L.tr("Громче", "Volume up"), "voldown" to L.tr("Тише", "Volume down"), "mute" to L.tr("Без звука", "Mute"))
                items(media) { (a, title) ->
                    PickCard(title, vector = DeskIcons.builtin[a] ?: DeskIcons.PlayPause) {
                        onAdd(tile("button", title, icon = IconRef.builtin(a), action = JSONObject().put("kind", "media").put("action", a)).copy(showLabel = false))
                    }
                }
                item {
                    PickCard(L.tr("Макрос (цепочка действий)", "Macro (chain of actions)"), L.tr("шаги настраиваются в редакторе плитки", "steps are set in the tile editor"), vector = DeskIcons.Bolt) {
                        onAdd(tile("button", L.tr("Макрос", "Macro"), icon = IconRef.builtin("bolt"), action = JSONObject().put("kind", "macro").put("steps", JSONArray())))
                    }
                }
            }
            "system" -> {
                item { PickCard(L.tr("Диспетчер задач", "Task Manager"), vector = DeskIcons.Chart) {
                    onAdd(tile("button", L.tr("Диспетчер", "Task Manager"), icon = IconRef("path", path = "C:\\Windows\\System32\\Taskmgr.exe"), action = JSONObject().put("kind", "hotkey").put("keys", "ctrl+shift+esc")))
                } }
                item { PickCard(L.tr("Рабочий стол", "Desktop"), vector = DeskIcons.Monitor) {
                    onAdd(tile("button", L.tr("Рабочий стол", "Desktop"), icon = IconRef("res", path = "C:\\Windows\\System32\\imageres.dll", id = 183), action = JSONObject().put("kind", "hotkey").put("keys", "win+d")))
                } }
                item { PickCard(L.tr("Скриншот ПК", "PC screenshot"), L.tr("в Pictures\\Screenshots", "to Pictures\\Screenshots"), vector = DeskIcons.Camera) {
                    onAdd(tile("button", L.tr("Скриншот", "Screenshot"), icon = IconRef.builtin("camera"), action = JSONObject().put("kind", "screenshot")))
                } }
                listOf("lock" to L.tr("Заблокировать", "Lock"), "sleep" to L.tr("Сон", "Sleep"), "shutdown" to L.tr("Выключить", "Shut down")).forEach { (w, title) ->
                    item { PickCard(title, L.tr("с подтверждением на телефоне", "with confirmation on the phone"), vector = if (w == "lock") DeskIcons.builtin["lock"] else if (w == "sleep") DeskIcons.Moon else DeskIcons.Power) {
                        onAdd(tile("button", title, icon = IconRef.builtin(if (w == "lock") "lock" else if (w == "sleep") "moon" else "power"), action = JSONObject().put("kind", "power").put("what", w)))
                    } }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ tile editor

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TileEditorDialog(vm: DeskViewModel, tile: Tile, icons: Map<String, ImageBitmap>, sizes: List<Pair<Int, Int>> = emptyList(), onDismiss: () -> Unit, onSave: (Tile) -> Unit, onDelete: () -> Unit) {
    var t by remember { mutableStateOf(tile) }
    var iconPicker by remember { mutableStateOf<String?>(null) } // "builtin" | "apps"
    val apps by vm.apps.collectAsStateWithLifecycle()
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.uploadIcon(it) { ref -> if (ref != null) { t = t.copy(icon = ref); vm.icons.request(ref) } } }
    }
    DeskDialog(L.tr("Плитка", "Tile"), onDismiss, actions = {
        TextButton(onClick = onDelete) { Text(L.tr("Удалить", "Delete"), color = Red) }
        TextButton(onClick = { onSave(t) }) { Text(L.tr("Сохранить", "Save")) }
    }) {
        item { OutlinedTextField(t.title, { t = t.copy(title = it) }, label = { Text(L.tr("Название", "Name")) }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        if (sizes.size > 1) {
            // Fallback for the corner handle in edit mode.
            item { SectionTitle(L.tr("Размер (клетки)", "Size (cells)")) }
            item { Choice(sizes.map { (w, h) -> "${w}x$h" to "$w×$h" }, "${t.w}x${t.h}") { v -> val (w, h) = v.split('x').map(String::toInt); t = t.copy(w = w, h = h) } }
        }
        item { SwitchRow(L.tr("Показывать подпись", "Show label"), null, t.showLabel) { t = t.copy(showLabel = it) } }
        item { SwitchRow(L.tr("Стекло (размытие)", "Glass (blur)"), L.tr("Выключи для плотной цветной плитки", "Turn off for a solid color tile"), t.glass) { t = t.copy(glass = it) } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TileColors.forEach { hex ->
                    val c = parseColor(hex)
                    Box(
                        Modifier.size(32.dp).clip(CircleShape).background(c ?: Color.White.copy(alpha = 0.12f))
                            .border(if (t.color == hex) 3.dp else 1.dp, Color.White.copy(alpha = if (t.color == hex) 1f else 0.3f), CircleShape)
                            .clickable { t = t.copy(color = hex) },
                        contentAlignment = Alignment.Center,
                    ) {}
                }
            }
        }
        item { SectionTitle(L.tr("Размер", "Size")) }
        item { Choice(listOf("1x1", "2x1", "1x2", "2x2", "3x2", "3x3").map { it to it.replace('x', '×') }, "${t.w}x${t.h}") {
            val (w, h) = it.split('x').map(String::toInt); t = t.copy(w = w, h = h)
        } }
        if (t.type == "button" || t.type == "toggle") {
            item { SectionTitle(L.tr("Иконка", "Icon")) }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
                        val img = t.icon?.takeIf { it.remote }?.let { icons[it.key] }
                        val vec = t.icon?.takeIf { !it.remote }?.name?.let { DeskIcons.builtin[it] }
                        when {
                            img != null -> Image(img, null, Modifier.size(48.dp), contentScale = ContentScale.Fit)
                            vec != null -> Icon(vec, null, tint = Color.White, modifier = Modifier.size(32.dp))
                            else -> Text("—", color = Muted)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallChip(L.tr("Из программы ПК", "From PC app")) { iconPicker = "apps"; if (apps.isEmpty()) vm.requestPcLists() }
                        SmallChip(L.tr("Встроенные", "Built-in")) { iconPicker = "builtin" }
                        SmallChip(L.tr("Из галереи", "From gallery")) { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                        t.action?.optString("target")?.takeIf { it.isNotBlank() && !it.startsWith("http") && !it.contains("://") }?.let { target ->
                            SmallChip(L.tr("Иконка цели", "Target's icon")) { val r = IconRef("path", path = target); t = t.copy(icon = r); vm.icons.request(r) }
                        }
                        SmallChip(L.tr("Без иконки", "No icon")) { t = t.copy(icon = null) }
                    }
                }
            }
            when (iconPicker) {
                "builtin" -> item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        DeskIcons.builtin.forEach { (name, vec) ->
                            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.07f))
                                .clickable { t = t.copy(icon = IconRef.builtin(name)); iconPicker = null }, contentAlignment = Alignment.Center) {
                                Icon(vec, name, tint = Color.White, modifier = Modifier.size(24.dp))
                            }
                        }
                    }
                }
                "apps" -> items(apps.take(80), key = { "ic_" + it.target }) { a ->
                    LaunchedEffect(a.target) { vm.icons.request(a.icon) }
                    PickCard(a.name, image = a.icon?.let { icons[it.key] }) { t = t.copy(icon = a.icon); iconPicker = null }
                }
            }
        }
        if (t.type == "button") actionEditor(t.action) { t = t.copy(action = it) }
        if (t.type == "stack") {
            item { SectionTitle(L.tr("Что в стеке", "Stack contents")) }
            item {
                val all = listOf("cpu" to "CPU", "gpu" to "GPU", "ram" to "RAM", "net" to L.tr("Сеть", "Network"), "clock" to L.tr("Часы", "Clock"), "claude" to "Claude", "phone" to L.tr("Телефон", "Phone"), "sessions" to L.tr("Сессии", "Sessions"))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    all.forEach { (k, n) ->
                        val on = t.items.any { it.info == k }
                        FilterChip(selected = on, onClick = {
                            t = t.copy(items = if (on) t.items.filter { it.info != k } else t.items + Tile(newId("t"), 0, 0, 1, 1, "info", n, info = k))
                        }, label = { Text(n) })
                    }
                }
            }
        }
        if (t.type == "volume") {
            item { SectionTitle(L.tr("Что регулирует", "Controls")) }
            item { Choice(listOf("master" to L.tr("Общая громкость", "Master volume"), "apps" to L.tr("Микшер (все программы)", "Mixer (all apps)")), t.volumeTarget) { t = t.copy(volumeTarget = it) } }
        }
        if (t.type == "volume" || t.type == "stack" || (t.type == "info" && t.info in setOf("cpu", "gpu", "ram"))) {
            item { SectionTitle(L.tr("Ориентация", "Orientation")) }
            item { Choice(listOf("auto" to L.tr("Авто", "Auto"), "h" to L.tr("Горизонтально", "Horizontal"), "v" to L.tr("Вертикально", "Vertical")), t.orientation) { t = t.copy(orientation = it) } }
            item { Text(L.tr("Авто: высокая плитка — вертикально, широкая — горизонтально.", "Auto: a tall tile is vertical, a wide one horizontal."), color = Muted, fontSize = 12.sp) }
        }
        if (t.type == "info") {
            item { SectionTitle(L.tr("Показывать", "Show")) }
            item { Choice(listOf("headset" to L.tr("Наушники", "Headphones"), "mouse" to L.tr("Мышь", "Mouse"), "battery" to L.tr("Заряд устройства", "Device battery"), "cpu" to "CPU", "gpu" to "GPU", "ram" to "RAM", "claude" to "Claude", "clock" to L.tr("Часы", "Clock"), "lyrics" to L.tr("Лирика", "Lyrics"),
                "sessions" to L.tr("Сессии Claude", "Claude sessions"), "phone" to L.tr("Телефон", "Phone"), "net" to L.tr("Сеть", "Network"), "procs" to L.tr("Процессы", "Processes"), "command" to L.tr("Команда", "Command")), t.info) { t = t.copy(info = it) } }
            if (t.info == "command") {
                val commands = vm.layout.value?.commands.orEmpty()
                item { SectionTitle(L.tr("Команда (список задаётся на ПК)", "Command (list is set on the PC)")) }
                item {
                    if (commands.isEmpty()) Text(L.tr("В layout.json на ПК нет \"commands\"", "No \"commands\" in layout.json on the PC"), color = Muted, fontSize = 13.sp)
                    else Choice(commands.map { it.id to it.title }, t.command) { id -> t = t.copy(command = id) }
                }
            }
            if (t.info == "battery") {
                val devs = vm.link.state.value?.devs.orEmpty()
                item { SectionTitle(L.tr("Устройство", "Device")) }
                item {
                    if (devs.isEmpty()) Text(L.tr("ПК пока не нашёл устройств с зарядом", "The PC hasn't found any battery devices yet"), color = Muted, fontSize = 13.sp)
                    else Choice(devs.map { it.id to it.name }, t.device) { id -> t = t.copy(device = id, title = devs.first { it.id == id }.name) }
                }
            }
        }
    }
}

private fun LazyListScope.actionEditor(action: JSONObject?, onChange: (JSONObject) -> Unit) {
    val a = action ?: JSONObject().put("kind", "hotkey").put("keys", "")
    val kind = a.optString("kind")
    item { SectionTitle(L.tr("Действие", "Action")) }
    item {
        Choice(listOf("launch" to L.tr("Запуск", "Launch"), "hotkey" to L.tr("Хоткей", "Hotkey"), "media" to L.tr("Медиа", "Media"), "macro" to L.tr("Макрос", "Macro"), "power" to L.tr("Питание", "Power"), "screenshot" to L.tr("Скриншот", "Screenshot")), kind) { k ->
            onChange(when (k) {
                "launch" -> JSONObject().put("kind", "launch").put("target", a.optString("target")).put("args", "")
                "hotkey" -> JSONObject().put("kind", "hotkey").put("keys", a.optString("keys"))
                "media" -> JSONObject().put("kind", "media").put("action", "playpause")
                "macro" -> JSONObject().put("kind", "macro").put("steps", JSONArray())
                "power" -> JSONObject().put("kind", "power").put("what", "lock")
                else -> JSONObject().put("kind", "screenshot")
            })
        }
    }
    when (kind) {
        "launch" -> {
            item { OutlinedTextField(a.optString("target"), { onChange(JSONObject(a.toString()).put("target", it)) }, label = { Text(L.tr("Путь, ярлык, папка или ссылка", "Path, shortcut, folder or link")) }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
            item { OutlinedTextField(a.optString("args"), { onChange(JSONObject(a.toString()).put("args", it)) }, label = { Text(L.tr("Аргументы", "Arguments")) }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        }
        "hotkey" -> item { OutlinedTextField(a.optString("keys"), { onChange(JSONObject(a.toString()).put("keys", it)) }, label = { Text(L.tr("Комбинация (ctrl, shift, alt, win + клавиша)", "Combination (ctrl, shift, alt, win + key)")) }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        "media" -> item { Choice(listOf("playpause" to L.tr("Пауза", "Pause"), "prev" to L.tr("Назад", "Previous"), "next" to L.tr("Вперёд", "Next"), "volup" to L.tr("Громче", "Volume up"), "voldown" to L.tr("Тише", "Volume down"), "mute" to L.tr("Без звука", "Mute")), a.optString("action")) { onChange(JSONObject(a.toString()).put("action", it)) } }
        "power" -> item { Choice(listOf("lock" to L.tr("Блокировка", "Lock"), "sleep" to L.tr("Сон", "Sleep"), "shutdown" to L.tr("Выключение", "Shut down")), a.optString("what")) { onChange(JSONObject(a.toString()).put("what", it)) } }
        "macro" -> {
            val steps = a.optJSONArray("steps") ?: JSONArray()
            fun set(list: List<JSONObject>) = onChange(JSONObject(a.toString()).put("steps", JSONArray(list)))
            val list = steps.objects()
            list.forEachIndexed { i, st ->
                item(key = "step$i") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}.", color = Muted, modifier = Modifier.width(24.dp))
                        val (label, field) = when (st.optString("kind")) {
                            "wait" -> L.tr("Пауза, мс", "Pause, ms") to "ms"
                            "hotkey" -> L.tr("Хоткей", "Hotkey") to "keys"
                            "launch" -> L.tr("Запуск", "Launch") to "target"
                            else -> L.tr("Медиа", "Media") to "action"
                        }
                        OutlinedTextField(st.opt(field)?.toString().orEmpty(), { v ->
                            set(list.mapIndexed { j, o -> if (j != i) o else JSONObject(o.toString()).put(field, if (field == "ms") v.toIntOrNull() ?: 0 else v) })
                        }, label = { Text(label) }, singleLine = true, modifier = Modifier.weight(1f))
                        TextButton(onClick = { set(list.filterIndexed { j, _ -> j != i }) }) { Text("×", fontSize = 18.sp) }
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallChip(L.tr("+ хоткей", "+ hotkey")) { set(list + JSONObject().put("kind", "hotkey").put("keys", "")) }
                    SmallChip(L.tr("+ запуск", "+ launch")) { set(list + JSONObject().put("kind", "launch").put("target", "").put("args", "")) }
                    SmallChip(L.tr("+ медиа", "+ media")) { set(list + JSONObject().put("kind", "media").put("action", "playpause")) }
                    SmallChip(L.tr("+ пауза", "+ pause")) { set(list + JSONObject().put("kind", "wait").put("ms", 500)) }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ page & profile

@Composable
fun PageDialog(page: Page, canDelete: Boolean, onDismiss: () -> Unit, onSave: (String, Int, Int) -> Unit, onDelete: () -> Unit) {
    var name by remember { mutableStateOf(page.name) }
    var size by remember { mutableStateOf("${page.cols}x${page.rows}") }
    DeskDialog(L.tr("Страница", "Page"), onDismiss, actions = {
        if (canDelete) TextButton(onClick = onDelete) { Text(L.tr("Удалить", "Delete"), color = Red) }
        TextButton(onClick = { val (c, r) = size.split('x').map(String::toInt); onSave(name, c, r) }) { Text(L.tr("Сохранить", "Save")) }
    }) {
        item { OutlinedTextField(name, { name = it }, label = { Text(L.tr("Название", "Name")) }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { SectionTitle(L.tr("Сетка (колонки × ряды)", "Grid (columns × rows)")) }
        item { Choice(listOf("3x2", "4x2", "4x3", "5x3", "6x3", "6x4").map { it to it.replace('x', '×') }, size) { size = it } }
        item { Text(L.tr("Плитки, которые не влезут в меньшую сетку, удалятся.", "Tiles that don't fit a smaller grid will be removed."), color = Muted, fontSize = 12.sp) }
    }
}

@Composable
fun ProfileDialog(profile: Profile, autoSwitch: Boolean, canDelete: Boolean, fg: String?, onDismiss: () -> Unit, onSave: (String, List<String>, Boolean) -> Unit, onDelete: () -> Unit) {
    var name by remember { mutableStateOf(profile.name) }
    var match by remember { mutableStateOf(profile.match.joinToString(", ")) }
    var auto by remember { mutableStateOf(autoSwitch) }
    DeskDialog(L.tr("Профиль", "Profile"), onDismiss, actions = {
        if (canDelete) TextButton(onClick = onDelete) { Text(L.tr("Удалить", "Delete"), color = Red) }
        TextButton(onClick = { onSave(name, match.split(',', ' ').map { it.trim().lowercase() }.filter { it.isNotBlank() }, auto) }) { Text(L.tr("Сохранить", "Save")) }
    }) {
        item { OutlinedTextField(name, { name = it }, label = { Text(L.tr("Название", "Name")) }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        item { SwitchRow(L.tr("Переключать профили по активному окну ПК", "Switch profiles by the active PC window"), L.tr("Общая настройка для всех профилей", "Shared setting for all profiles"), auto) { auto = it } }
        item { OutlinedTextField(match, { match = it }, label = { Text(L.tr("Программы для этого профиля (exe через запятую)", "Apps for this profile (exe, comma-separated)")) }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        fg?.let { exe -> item { Row(verticalAlignment = Alignment.CenterVertically) {
            Text(L.tr("Сейчас на ПК активно: $exe", "Active on the PC now: $exe"), color = Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { match = (match.split(',').map { it.trim() }.filter { it.isNotBlank() } + exe).distinct().joinToString(", ") }) { Text(L.tr("Добавить", "Add")) }
        } } }
    }
}
