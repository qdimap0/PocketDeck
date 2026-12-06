package io.github.qdimap0.pocketdeck.desk

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import io.github.qdimap0.pocketdeck.L
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

sealed interface LinkStatus {
    data object NotPaired : LinkStatus
    data object Searching : LinkStatus
    data class Connected(val host: String, val usb: Boolean, val pc: String, val agentId: String) : LinkStatus
    /** The last paired PC revoked this phone: back to pairing. */
    data class Revoked(val pc: String) : LinkStatus
}

data class FoundPc(val host: String, val pc: String, val id: String)

/** One paired PC. [name] is the phone-side label («Дом», «Работа»); every PC has its own token. */
data class PcLink(
    val agentId: String,
    val deviceId: String,
    val token: String,
    val name: String,
    val hosts: List<String> = emptyList(),
    val manualHost: String = "",
    val wolMac: String? = null,
    val wolBcast: String? = null,
    val lastUsed: Long = 0,
) {
    fun json(): JSONObject = JSONObject()
        .put("agent", agentId).put("device", deviceId).put("token", token).put("name", name)
        .put("hosts", JSONArray(hosts)).put("manual", manualHost)
        .put("wol_mac", wolMac ?: JSONObject.NULL).put("wol_bcast", wolBcast ?: JSONObject.NULL)
        .put("last", lastUsed)

    companion object {
        fun from(o: JSONObject): PcLink? {
            val agent = o.str("agent") ?: return null
            return PcLink(
                agentId = agent,
                deviceId = o.str("device") ?: return null,
                token = o.str("token") ?: return null,
                name = o.str("name") ?: L.tr("ПК", "PC"),
                hosts = o.optJSONArray("hosts")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } } ?: emptyList(),
                manualHost = o.optString("manual"),
                wolMac = o.str("wol_mac"),
                wolBcast = o.str("wol_bcast"),
                lastUsed = o.optLong("last"),
            )
        }
    }
}

/** Paired PCs, stored in app-private preferences, never logged. */
class LinkPrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("desk_link", Context.MODE_PRIVATE)
    private val lock = Any()

    init {
        migrateSinglePc()
    }

    val paired: Boolean get() = pcs.isNotEmpty()

    var pcs: List<PcLink>
        get() = synchronized(lock) {
            val a = runCatching { JSONArray(sp.getString("pcs", "[]")) }.getOrNull() ?: JSONArray()
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(PcLink::from) }
        }
        set(v) = synchronized(lock) { sp.edit().putString("pcs", JSONArray(v.distinctBy { it.agentId }.map { it.json() }).toString()).apply() }

    fun find(agentId: String?): PcLink? = pcs.firstOrNull { it.agentId == agentId }

    fun upsert(pc: PcLink) = synchronized(lock) { pcs = listOf(pc) + pcs.filter { it.agentId != pc.agentId } }

    fun update(agentId: String, f: (PcLink) -> PcLink) = synchronized(lock) {
        pcs = pcs.map { if (it.agentId == agentId) f(it) else it }
    }

    fun remove(agentId: String) = synchronized(lock) { pcs = pcs.filter { it.agentId != agentId } }

    /** PCs in the order to try: most recently used first. */
    fun byRecent(): List<PcLink> = pcs.sortedByDescending { it.lastUsed }

    /** Versions before multi-PC kept one pairing in flat keys: it becomes «Дом». */
    private fun migrateSinglePc() {
        if (sp.contains("pcs")) return
        val agent = sp.getString("agent", null)
        val device = sp.getString("device", null)
        val token = sp.getString("token", null)
        val list = if (agent != null && device != null && token != null) listOf(
            PcLink(
                agentId = agent, deviceId = device, token = token, name = L.tr("Дом", "Home"),
                hosts = sp.getString("hosts", "").orEmpty().split(',').filter { it.isNotBlank() },
                manualHost = sp.getString("manual", "").orEmpty(),
                wolMac = sp.getString("wol_mac", null), wolBcast = sp.getString("wol_bcast", null),
                lastUsed = System.currentTimeMillis(),
            ),
        ) else emptyList()
        sp.edit().putString("pcs", JSONArray(list.map { it.json() }).toString())
            .remove("agent").remove("device").remove("token").remove("pc").remove("hosts").remove("manual")
            .remove("wol_mac").remove("wol_bcast").apply()
    }
}

/**
 * Link to the PC agents. Each attempt: USB (127.0.0.1 via adb reverse; the agent's id says which PC
 * it is) → LAN discovery (a paired PC found in this network; several → the one used last) → known
 * addresses. A PC picked by hand in the settings is preferred for a while. While on Wi-Fi it probes
 * USB every 10 s and moves there without dropping the screen. If this Wi-Fi hides devices from each
 * other (client isolation), it says so and USB takes over as soon as a cable is plugged in.
 * Auth: HMAC(token, nonce) — a token never goes over the network after pairing.
 */
class AgentLink(context: Context, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    val prefs = LinkPrefs(app)

    private val _status = MutableStateFlow<LinkStatus>(if (prefs.paired) LinkStatus.Searching else LinkStatus.NotPaired)
    val status: StateFlow<LinkStatus> = _status.asStateFlow()
    private val _state = MutableStateFlow<DeskState?>(null)
    val state: StateFlow<DeskState?> = _state.asStateFlow()
    private val _layout = MutableStateFlow<Layout?>(null)
    val layout: StateFlow<Layout?> = _layout.asStateFlow()
    private val _pcs = MutableStateFlow(prefs.pcs)
    /** Paired PCs (for the settings list). */
    val pcs: StateFlow<List<PcLink>> = _pcs.asStateFlow()
    private val _canWake = MutableStateFlow(false)
    /** True once the PC to wake told us its MAC: the desk can then offer "Разбудить ПК". */
    val canWake: StateFlow<Boolean> = _canWake.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    /** Connection hint for the top bar (Wi-Fi isolation, USB fallback, a revoked PC). */
    val notice: StateFlow<String?> = _notice.asStateFlow()
    private val _events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 64)
    val events: SharedFlow<JSONObject> = _events.asSharedFlow()

    private val http = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    @Volatile private var active: Conn? = null
    private var job: Job? = null
    /** PC chosen by hand and when: only that one is tried for [WANTED_STRICT_MS]. */
    @Volatile private var wanted: String? = null
    @Volatile private var wantedAt = 0L
    /** Last PC picked by hand this session: a USB cable to another PC doesn't steal the link from it. */
    @Volatile private var pinned: String? = null
    /** Consecutive failed search rounds while on Wi-Fi (isolation hint). */
    private var wifiFails = 0

    private val deviceName: String
        get() = Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL

    init {
        refreshPcs()
    }

    private fun refreshPcs() {
        _pcs.value = prefs.pcs
        _canWake.value = wakeTarget()?.wolMac != null
    }

    /** Demo mode (made-up PC, see Demo.kt): no network at all. */
    @Volatile var demo = false

    private suspend fun runDemo() {
        _status.value = LinkStatus.Connected("demo", usb = false, pc = Demo.PC, agentId = Demo.AGENT_ID)
        _layout.value = Demo.layout()
        val t0 = SystemClock.elapsedRealtime()
        while (scope.isActive) {
            _state.value = Demo.state((SystemClock.elapsedRealtime() - t0) / 1000 + 100)
            delay(1_500)
        }
    }

    fun switchDemo(on: Boolean) {
        stop()
        demo = on
        _layout.value = null
        _state.value = null
        _status.value = if (on || prefs.paired) LinkStatus.Searching else LinkStatus.NotPaired
        start()
    }

    fun start() {
        if (demo) {
            if (job?.isActive == true) return
            job = scope.launch { runDemo() }
            return
        }
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) { loop() }
    }

    fun stop() {
        job?.cancel()
        job = null
        active?.ws?.cancel()
        active = null
        if (prefs.paired) _status.value = LinkStatus.Searching
    }

    fun send(o: JSONObject): Boolean {
        if (demo) {
            if (o.optString("t") == "procs") _events.tryEmit(Demo.procs())
            return true
        }
        return active?.ws?.send(o.toString()) == true
    }

    /** Connect to this PC now (settings → list of PCs). */
    fun choose(agentId: String) {
        wanted = agentId
        pinned = agentId
        wantedAt = SystemClock.elapsedRealtime()
        prefs.update(agentId) { it.copy(lastUsed = System.currentTimeMillis()) }
        refreshPcs()
        val cur = active
        if (cur != null && cur.agentId != agentId) {
            active = null
            cur.ws?.close(1000, "switch")
            _layout.value = null
            _state.value = null
            _status.value = LinkStatus.Searching
        }
    }

    fun rename(agentId: String, name: String) {
        val n = name.trim().take(40).ifBlank { return }
        prefs.update(agentId) { it.copy(name = n) }
        refreshPcs()
        (status.value as? LinkStatus.Connected)?.takeIf { it.agentId == agentId }?.let { _status.value = it.copy(pc = n) }
    }

    fun setManualHost(agentId: String, host: String) {
        prefs.update(agentId) { it.copy(manualHost = host.trim()) }
        refreshPcs()
    }

    /** Forget one PC (the PC keeps its own entry until revoked in its tray menu). */
    fun unpair(agentId: String) {
        prefs.remove(agentId)
        refreshPcs()
        if (active?.agentId == agentId) {
            active?.ws?.cancel()
            active = null
            _layout.value = null
            _state.value = null
        }
        _status.value = if (prefs.paired) LinkStatus.Searching else LinkStatus.NotPaired
    }

    fun consumeNotice() { _notice.value = null }

    // ------------------------------------------------------------------ connection loop

    private suspend fun loop() {
        var attempt = 0
        var lastUsbProbe = 0L
        while (scope.isActive) {
            if (!prefs.paired) {
                if (_status.value !is LinkStatus.Revoked) _status.value = LinkStatus.NotPaired
                delay(1_000)
                continue
            }
            val cur = active
            if (cur == null) {
                _status.value = LinkStatus.Searching
                val ok = connectAny()
                attempt++
                if (!ok) {
                    if (onWifi()) wifiFails++ else wifiFails = 0
                    if (wifiFails >= 3) _notice.value = ISOLATION_HINT
                    delay(if (attempt < 5) 1_500 else 4_000)
                }
                continue
            }
            attempt = 0
            if (SystemClock.elapsedRealtime() - cur.lastMessage > 6_000) {
                cur.ws?.cancel() // agent pushes every 1.5 s; silence = dead link
            } else if (!cur.usb && SystemClock.elapsedRealtime() - lastUsbProbe > 10_000) {
                lastUsbProbe = SystemClock.elapsedRealtime()
                if (tcpOpen("127.0.0.1", PORT, 300)) {
                    authenticate("127.0.0.1", pinned)?.let { usb -> switchTo(usb) }
                }
            } else if (wanted != null && wanted != cur.agentId && strictWanted()) {
                connectAny() // a different PC was picked by hand
            }
            delay(1_000)
        }
    }

    private fun strictWanted() = SystemClock.elapsedRealtime() - wantedAt < WANTED_STRICT_MS

    private suspend fun connectAny(): Boolean {
        val only = wanted?.takeIf { strictWanted() }
        // 1. USB: whichever paired PC the cable goes to.
        if (tcpOpen("127.0.0.1", PORT, 300)) {
            authenticate("127.0.0.1", only)?.let { switchTo(it); return true }
        }
        // 2. A paired PC that answers discovery in this network; several → last used.
        val order = prefs.byRecent().map { it.agentId }.let { ids -> if (only != null) listOf(only) else ids }
        val found = discover().filter { it.id in order }.sortedBy { order.indexOf(it.id) }
        for (f in found) {
            authenticate(f.host, f.id)?.let { switchTo(it); return true }
        }
        // 3. Addresses that worked before (discovery can be blocked while unicast works).
        for (id in order) {
            val pc = prefs.find(id) ?: continue
            for (h in (pc.hosts + listOfNotNull(pc.manualHost.takeIf { it.isNotBlank() })).distinct()) {
                if (found.any { it.host == h }) continue
                if (!tcpOpen(h, PORT, 700)) continue
                authenticate(h, id)?.let { switchTo(it); return true }
            }
        }
        return false
    }

    private fun switchTo(c: Conn) {
        val old = active
        active = c
        val pc = prefs.find(c.agentId)
        if (old?.agentId != c.agentId) {
            // Layout and tiles belong to each PC: never show the previous PC's screen.
            _layout.value = null
            _state.value = null
        }
        _status.value = LinkStatus.Connected(c.host, c.usb, pc?.name ?: c.pcName, c.agentId)
        prefs.update(c.agentId) {
            it.copy(
                lastUsed = System.currentTimeMillis(),
                hosts = if (c.usb) it.hosts else (listOf(c.host) + it.hosts).distinct().take(6),
            )
        }
        if (wanted == c.agentId) wanted = null
        refreshPcs()
        _notice.value = when {
            c.usb && wifiFails >= 3 -> USB_FALLBACK_NOTE
            c.usb -> _notice.value?.takeIf { it == USB_FALLBACK_NOTE }
            else -> null
        }
        wifiFails = 0
        old?.ws?.close(1000, "switch")
        c.authed = true
        // Messages that raced in before the switch.
        while (true) {
            val m = c.inbox.tryReceive().getOrNull() ?: break
            dispatch(c, m)
        }
        send(JSONObject().put("t", "layout.get"))
    }

    /** Opens [host] and logs in as the paired PC it turns out to be ([expect] = only this one). */
    private suspend fun authenticate(host: String, expect: String?): Conn? {
        val c = open(host)
        val hello = c.next(setOf("hello"), 3_000)
        val id = hello?.optString("id")
        val pc = prefs.find(id)
        val token = pc?.token?.let(::unhex)
        if (hello == null || pc == null || token == null || (expect != null && id != expect)) {
            c.ws?.cancel()
            return null
        }
        c.agentId = pc.agentId
        c.pcName = hello.optString("pc", pc.name)
        c.usb = hello.optBoolean("usb")
        val mac = hmac(token, unhex(hello.optString("nonce")) ?: ByteArray(0))
        c.ws?.send(JSONObject().put("t", "auth").put("device", pc.deviceId).put("mac", hex(mac)).toString())
        val r = c.next(setOf("authed", "auth.failed"), 3_000)
        if (r?.optString("t") != "authed") {
            c.ws?.cancel()
            if (r?.optString("t") == "auth.failed") revoked(pc)
            return null
        }
        return c
    }

    /** This phone was revoked on that PC: forget it, keep the others. */
    private fun revoked(pc: PcLink) {
        prefs.remove(pc.agentId)
        refreshPcs()
        if (prefs.paired) {
            _notice.value = L.tr("ПК «${pc.name}» отозвал доступ этого телефона", "PC “${pc.name}” revoked this phone's access")
            _status.value = LinkStatus.Searching
        } else {
            _status.value = LinkStatus.Revoked(pc.name)
        }
    }

    private fun onWifi(): Boolean = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }.getOrDefault(false)

    // ------------------------------------------------------------------ pairing (adds a PC, keeps the others)

    /** cldesk://pair?v=2&h=ip1,ip2&p=47800&k=<key>&id=<agent>&n=<pc> */
    suspend fun pairQr(payload: String): String? = withContext(Dispatchers.IO) {
        val uri = Uri.parse(payload)
        if (uri.scheme != "cldesk" || uri.host != "pair") return@withContext L.tr("Это не QR-код панели", "This is not a desk panel QR code")
        val key = uri.getQueryParameter("k")?.let(::unhex) ?: return@withContext L.tr("В QR нет ключа", "The QR code has no key")
        val agent = uri.getQueryParameter("id").orEmpty()
        val hosts = listOf("127.0.0.1") + uri.getQueryParameter("h").orEmpty().split(',').filter { it.isNotBlank() }
        var lastError = L.tr("ПК не найден: телефон должен быть в той же сети или подключён по USB", "PC not found: the phone must be on the same network or connected via USB")
        for (h in hosts) {
            if (!tcpOpen(h, PORT, if (h == "127.0.0.1") 300 else 1_000)) continue
            val c = open(h)
            val hello = c.next(setOf("hello"), 3_000)
            if (hello == null || (agent.isNotBlank() && hello.optString("id") != agent)) {
                c.ws?.cancel()
                continue
            }
            val cnonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
            c.ws?.send(JSONObject().put("t", "pair").put("key", hex(key)).put("cnonce", hex(cnonce)).put("name", deviceName).toString())
            val r = c.next(setOf("paired", "pair.failed"), 4_000)
            c.ws?.close(1000, null)
            if (r?.optString("t") == "paired") {
                val nonce = unhex(hello.optString("nonce")) ?: ByteArray(0)
                save(hello, r.optString("device"), hmac(key, nonce + cnonce), h)
                return@withContext null
            }
            lastError = r?.optString("reason")?.takeIf { it.isNotBlank() } ?: L.tr("ПК не ответил", "PC did not respond")
        }
        lastError
    }

    /** Manual pairing with the 6-digit code shown on the PC. */
    suspend fun pairCode(host: String, code: String): String? = withContext(Dispatchers.IO) {
        if (!tcpOpen(host, PORT, 1_500)) return@withContext L.tr("Нет связи с $host:$PORT", "Can't reach $host:$PORT")
        val c = open(host)
        val hello = c.next(setOf("hello"), 3_000) ?: return@withContext L.tr("ПК не ответил", "PC did not respond").also { c.ws?.cancel() }
        c.ws?.send(JSONObject().put("t", "pair").put("code", code.filter(Char::isDigit)).put("name", deviceName).toString())
        val r = c.next(setOf("paired", "pair.failed"), 4_000)
        c.ws?.close(1000, null)
        if (r?.optString("t") != "paired") return@withContext r?.optString("reason") ?: L.tr("ПК не ответил", "PC did not respond")
        val token = unhex(r.optString("token")) ?: return@withContext L.tr("ПК не прислал ключ", "PC did not send a key")
        save(hello, r.optString("device"), token, host)
        null
    }

    private fun save(hello: JSONObject, device: String, token: ByteArray, host: String) {
        val id = hello.optString("id")
        val old = prefs.find(id)
        prefs.upsert(
            PcLink(
                agentId = id, deviceId = device, token = hex(token),
                // Re-pairing keeps the label the user gave; a new PC starts with its own name.
                name = old?.name ?: hello.optString("pc", L.tr("ПК", "PC")).ifBlank { L.tr("ПК", "PC") },
                hosts = if (host != "127.0.0.1") (listOf(host) + old?.hosts.orEmpty()).distinct() else old?.hosts.orEmpty(),
                manualHost = old?.manualHost.orEmpty(),
                wolMac = old?.wolMac, wolBcast = old?.wolBcast,
                lastUsed = System.currentTimeMillis(),
            ),
        )
        refreshPcs()
        // Use the PC we just paired with.
        wanted = id
        pinned = id
        wantedAt = SystemClock.elapsedRealtime()
        active?.takeIf { it.agentId != id }?.let { cur ->
            active = null
            cur.ws?.close(1000, "switch")
        }
        _status.value = LinkStatus.Searching
    }

    /** UDP broadcast on the LAN; agents answer with their name and id. */
    suspend fun discover(): List<FoundPc> = withContext(Dispatchers.IO) {
        val found = mutableListOf<FoundPc>()
        runCatching {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 300
                val msg = "CLDESK_DISCOVER".toByteArray()
                val targets = mutableSetOf(InetAddress.getByName("255.255.255.255"))
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }.forEach { ni ->
                    ni.interfaceAddresses.mapNotNullTo(targets) { it.broadcast }
                }
                targets.forEach { runCatching { sock.send(DatagramPacket(msg, msg.size, it, DISCOVERY_PORT)) } }
                val end = SystemClock.elapsedRealtime() + 1_500
                val buf = ByteArray(512)
                while (SystemClock.elapsedRealtime() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(p)
                    } catch (_: Exception) {
                        continue
                    }
                    val o = runCatching { JSONObject(String(p.data, 0, p.length)) }.getOrNull() ?: continue
                    if (o.optString("t") != "cldesk") continue
                    val host = p.address.hostAddress ?: continue
                    if (found.none { it.host == host }) found += FoundPc(host, o.optString("pc"), o.optString("id"))
                }
            }
        }
        found
    }

    // ------------------------------------------------------------------ plumbing

    private inner class Conn(val host: String) : WebSocketListener() {
        val inbox = Channel<JSONObject>(Channel.UNLIMITED)
        @Volatile var ws: WebSocket? = null
        @Volatile var authed = false
        @Volatile var usb = host == "127.0.0.1"
        @Volatile var agentId = ""
        @Volatile var pcName = ""
        @Volatile var lastMessage = SystemClock.elapsedRealtime()
        val closed = CompletableDeferred<Unit>()

        override fun onMessage(webSocket: WebSocket, text: String) {
            lastMessage = SystemClock.elapsedRealtime()
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return
            if (authed) dispatch(this, o) else inbox.trySend(o)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = gone()
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = gone()

        private fun gone() {
            closed.complete(Unit)
            inbox.close()
            if (active === this) {
                active = null
                if (prefs.paired) _status.value = LinkStatus.Searching
            }
        }

        suspend fun next(types: Set<String>, timeoutMs: Long): JSONObject? = withTimeoutOrNull(timeoutMs) {
            for (m in inbox) if (m.optString("t") in types) return@withTimeoutOrNull m
            null
        }
    }

    /** PC to wake: the connected one, else the one picked by hand, else the last used. */
    private fun wakeTarget(): PcLink? =
        prefs.find(active?.agentId) ?: prefs.find(wanted) ?: prefs.byRecent().firstOrNull()

    /**
     * Wake-on-LAN: magic packet (6×FF + 16×MAC) to the PC's subnet broadcast and 255.255.255.255,
     * ports 9 and 7, three times. Works when the phone is on the same network as the PC.
     */
    suspend fun wake(): Boolean = withContext(Dispatchers.IO) {
        val pc = wakeTarget()
        val mac = pc?.wolMac?.split(':')?.mapNotNull { it.toIntOrNull(16)?.toByte() }?.takeIf { it.size == 6 }
            ?: return@withContext false
        val payload = ByteArray(6) { 0xFF.toByte() } + ByteArray(96) { mac[it % 6] }
        val targets = listOfNotNull(pc.wolBcast, "255.255.255.255").distinct()
            .mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
        var sent = false
        runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true
                repeat(3) {
                    for (a in targets) for (port in intArrayOf(9, 7)) {
                        if (runCatching { s.send(DatagramPacket(payload, payload.size, a, port)) }.isSuccess) sent = true
                    }
                    delay(200)
                }
            }
        }
        sent
    }

    /** Name of the PC [wake] would wake (for the button). */
    fun wakeName(): String? = wakeTarget()?.name

    private fun open(host: String): Conn {
        val c = Conn(host)
        c.ws = http.newWebSocket(Request.Builder().url("ws://$host:$PORT").build(), c)
        return c
    }

    private fun dispatch(c: Conn, o: JSONObject) {
        if (c !== active) return
        when (o.optString("t")) {
            "state" -> _state.value = runCatching { StateJson.parse(o) }.getOrNull()
            "layout" -> o.optJSONObject("layout")?.let { _layout.value = runCatching { Layout.from(it) }.getOrNull() }
            "wol" -> {
                val mac = o.optString("mac").uppercase()
                if (Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}").matches(mac)) {
                    prefs.update(c.agentId) { it.copy(wolMac = mac, wolBcast = o.optString("bcast").ifBlank { null }) }
                    refreshPcs()
                }
            }
            "revoked" -> {
                prefs.find(c.agentId)?.let(::revoked)
                c.ws?.cancel()
            }
            else -> _events.tryEmit(o)
        }
    }

    private fun tcpOpen(host: String, port: Int, timeoutMs: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
        true
    }.getOrDefault(false)

    companion object {
        const val PORT = 47800
        const val DISCOVERY_PORT = 47801
        private const val WANTED_STRICT_MS = 15_000L
        val ISOLATION_HINT: String get() = L.tr(
            "ПК не виден в этой Wi-Fi сети — похоже, она изолирует устройства (часто в офисе). " +
                "Подключи телефон к ПК кабелем USB: соединение пойдёт через него само.",
            "The PC isn't visible on this Wi-Fi network — it seems to isolate devices (common in offices). " +
                "Connect the phone to the PC with a USB cable: the connection will go through it automatically.",
        )
        val USB_FALLBACK_NOTE: String get() = L.tr(
            "Подключено по USB: в этой Wi-Fi сети ПК не виден (изоляция клиентов)",
            "Connected via USB: the PC isn't visible on this Wi-Fi network (client isolation)",
        )

        fun hmac(key: ByteArray, msg: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(msg)

        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

        fun unhex(s: String): ByteArray? = runCatching {
            if (s.length % 2 != 0) return null
            ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }.getOrNull()
    }
}
