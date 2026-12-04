package edu.aub.helpagent.helpers

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import edu.aub.helpagent.core.coordinator.IncidentCoordinator
import edu.aub.helpagent.core.events.Event
import edu.aub.helpagent.core.model.TaskStatus
import edu.aub.helpagent.core.ports.HelperHub
import edu.aub.helpagent.core.ports.HelperSessionStart
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoWSD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.IOException
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * M6: LocalOnlyHotspot + embedded HTTP/WebSocket server (NanoHTTPD) on the hotspot interface.
 * Helpers open http://<phone-ip>:8080/ (QR #2) after joining the Wi-Fi (QR #1, WIFI: config).
 * The page only ever receives a task title: no observations, no location, no patient details.
 *
 * The listening socket is on a local interface only. Android still requires the INTERNET permission to open any socket, which is why the manifest declares it.
 */
class AndroidHelperHub(
    private val context: Context,
    private val coordinator: () -> IncidentCoordinator,
    /** This phone's own number, for the "text JOIN to me" code. */
    private val ownNumber: () -> String = { "" },
    policy: () -> edu.aub.helpagent.core.data.Policy = { edu.aub.helpagent.core.data.Policy() },
    /** The incident record: who joined and which task each helper holds. */
    state: () -> edu.aub.helpagent.core.model.IncidentState,
) : HelperHub {

    /** Either channel may be missing: [smsQr] when texting is not possible, the Wi-Fi fields until the hotspot is started. */
    data class SessionUi(
        val wanted: Int, val smsQr: Bitmap? = null, val smsNumber: String = "", val smsProblem: String? = null,
        val ssid: String = "", val passphrase: String = "", val url: String = "", val wifiQr: Bitmap? = null, val urlQr: Bitmap? = null,
    )

    /** Text messages: any distance, no app, no Wi-Fi; needs mobile signal. The preferred channel. */
    val sms = SmsHelperChannel(context, policy, state) { coordinator().submit(it) }

    private val _session = MutableStateFlow<SessionUi?>(null)
    val session: StateFlow<SessionUi?> = _session
    private val _status = MutableStateFlow("idle")
    val status: StateFlow<String> = _status

    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var server: HelperServer? = null
    private val assignments = ConcurrentHashMap<String, Pair<String?, String?>>() // helperId -> (taskId, title)
    private val lastSeen = ConcurrentHashMap<String, Long>()
    private var wanted = 0
    private val heartbeatHandler = Handler(Looper.getMainLooper())

    override fun isRunning() = server != null || _session.value != null

    /**
     * Opens a helper session. Text messages are used when this phone can send and receive them
     * and knows its own number; the Wi-Fi hotspot is the fallback (started here when texting is
     * not possible, or later from the screen when there is no signal).
     */
    override fun start(): HelperSessionStart? {
        _session.value?.let { return HelperSessionStart(it.ssid.ifEmpty { "sms" }, it.passphrase, it.url.ifEmpty { "sms:" + it.smsNumber }) }
        val number = ownNumber().trim()
        val problem = when {
            !sms.canSend() || !sms.canReceive() -> "Allow the app to send and read text messages to use this."
            number.filter { it.isDigit() }.length < 7 -> "Enter this phone's number in Settings to use this."
            else -> null
        }
        // Listen even when the code cannot be shown: someone can still be told to text JOIN to this phone.
        sms.start()
        if (problem == null) {
            _session.value = SessionUi(wanted, smsQr = qr(edu.aub.helpagent.core.helpers.SmsHelperProtocol.joinQr(number)), smsNumber = number)
            _status.value = "waiting for texts"
            return HelperSessionStart("sms", "", "sms:$number")
        }
        _session.value = SessionUi(wanted, smsProblem = problem)
        return startWifi() ?: HelperSessionStart("sms", "", "sms:")
    }

    /** The hotspot + web page channel: works with no signal, but only within Wi-Fi range. */
    fun startWifi(): HelperSessionStart? {
        if (server != null) _session.value?.let { return HelperSessionStart(it.ssid, it.passphrase, it.url) }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            _status.value = "location permission required for hotspot"; return null
        }
        // Start the server first (works even if the hotspot fails: helpers can join an existing LAN).
        val srv = HelperServer(PORT, ::onJoin, ::onUpdate, ::onHeartbeat, ::assignmentFor, { wanted }, context)
        try { srv.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) } catch (e: IOException) { _status.value = "server failed: ${e.message}"; return null }
        server = srv
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = Object()
        var result: HelperSessionStart? = null
        var failed: String? = null
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = r
                    @Suppress("DEPRECATION")
                    val cfg = r.wifiConfiguration
                    val ssid = (if (android.os.Build.VERSION.SDK_INT >= 30) r.softApConfiguration.ssid else cfg?.SSID)?.trim('"') ?: "HelpAgent"
                    val pass = (if (android.os.Build.VERSION.SDK_INT >= 30) r.softApConfiguration.passphrase else cfg?.preSharedKey) ?: ""
                    val ip = hotspotIp() ?: "192.168.43.1"
                    val url = "http://$ip:$PORT/"
                    publish(ssid, pass, url)
                    synchronized(lock) { result = HelperSessionStart(ssid, pass, url); lock.notifyAll() }
                }
                override fun onFailed(reason: Int) { synchronized(lock) { failed = "hotspot failed ($reason)"; lock.notifyAll() } }
                override fun onStopped() { _status.value = "hotspot stopped" }
            }, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            failed = "hotspot error: ${e.message}"
        }
        synchronized(lock) { if (result == null && failed == null) lock.wait(8000) }
        if (result == null) {
            // Fall back: keep the server, publish current LAN IP so helpers on the same Wi-Fi can still join.
            val ip = anyLocalIp()
            if (ip != null) {
                val url = "http://$ip:$PORT/"
                publish("(join the same Wi-Fi)", "", url)
                _status.value = failed ?: "hotspot unavailable; using current network"
                result = HelperSessionStart("existing-wifi", "", url)
            } else {
                _status.value = failed ?: "hotspot unavailable"
                srv.stop(); server = null
            }
        } else _status.value = "running"
        heartbeatHandler.postDelayed(::sweep, 20_000)
        return result
    }

    private fun publish(ssid: String, pass: String, url: String) {
        val wifiQr = qr(if (pass.isEmpty()) url else "WIFI:T:WPA;S:$ssid;P:$pass;;")
        _session.value = (_session.value ?: SessionUi(wanted)).copy(ssid = ssid, passphrase = pass, url = url, wifiQr = wifiQr, urlQr = qr(url))
    }

    override fun stop() {
        heartbeatHandler.removeCallbacksAndMessages(null)
        runCatching { server?.stop() }; server = null
        runCatching { reservation?.close() }; reservation = null
        sms.stop()
        _session.value = null; _status.value = "stopped"
    }

    override fun pushAssignment(helperId: String, taskId: String?, taskTitle: String?) {
        if (edu.aub.helpagent.core.helpers.SmsHelperProtocol.isSmsHelper(helperId)) { sms.pushAssignment(helperId, taskId, taskTitle); return }
        assignments[helperId] = taskId to taskTitle
        server?.push(helperId, JSONObject().put("type", "assignment").put("taskId", taskId).put("title", taskTitle ?: "No task yet").toString())
    }

    override fun announceWanted(n: Int) {
        wanted = n
        _session.value = _session.value?.copy(wanted = n)
        server?.broadcast(JSONObject().put("type", "wanted").put("n", n).toString())
    }

    private fun assignmentFor(helperId: String): Pair<String?, String?>? = assignments[helperId]

    private fun onJoin(helperId: String, name: String) {
        lastSeen[helperId] = System.currentTimeMillis()
        coordinator().submit(Event.HelperJoined(helperId, name))
    }

    private fun onUpdate(helperId: String, taskId: String?, status: String) {
        lastSeen[helperId] = System.currentTimeMillis()
        val st = when (status.lowercase()) { "accept", "accepted" -> TaskStatus.IN_PROGRESS; "done" -> TaskStatus.DONE; "cant", "blocked" -> TaskStatus.BLOCKED; else -> TaskStatus.UNKNOWN }
        coordinator().submit(Event.HelperUpdate(helperId, taskId, st))
    }

    private fun onHeartbeat(helperId: String) { lastSeen[helperId] = System.currentTimeMillis() }

    private fun sweep() {
        val now = System.currentTimeMillis()
        lastSeen.entries.filter { now - it.value > HEARTBEAT_TIMEOUT_MS }.forEach { (id, _) ->
            lastSeen.remove(id); assignments.remove(id)
            coordinator().submit(Event.HelperLeft(id))
        }
        if (server != null) heartbeatHandler.postDelayed(::sweep, 20_000)
    }

    private fun hotspotIp(): String? = ipOf { it.contains("ap") || it.contains("swlan") || it.contains("wlan1") } ?: anyLocalIp()
    private fun anyLocalIp(): String? = ipOf { it.startsWith("wlan") || it.startsWith("ap") || it.startsWith("swlan") }

    private fun ipOf(pred: (String) -> Boolean): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && pred(it.name) }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }.getOrNull()

    companion object {
        const val PORT = 8080
        const val HEARTBEAT_TIMEOUT_MS = 60_000L

        fun qr(content: String, size: Int = 512): Bitmap {
            val m = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
            for (x in 0 until size) for (y in 0 until size) bmp.setPixel(x, y, if (m[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
            return bmp
        }
    }
}

/** HTTP: GET / -> helper page. WS /ws: {type:join,name} {type:update,taskId,status} {type:heartbeat}. */
class HelperServer(
    port: Int,
    private val onJoin: (String, String) -> Unit,
    private val onUpdate: (String, String?, String) -> Unit,
    private val onHeartbeat: (String) -> Unit,
    private val assignmentFor: (String) -> Pair<String?, String?>?,
    private val wanted: () -> Int,
    private val context: Context,
) : NanoWSD(port) {
    private val sockets = ConcurrentHashMap<String, HelperSocket>()
    private var counter = 0

    override fun serveHttp(session: IHTTPSession): Response {
        val page = runCatching { context.assets.open("helper.html").bufferedReader().readText() }.getOrElse { "<h1>HelpAgent</h1><p>page missing</p>" }
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page)
    }

    override fun openWebSocket(handshake: IHTTPSession): WebSocket {
        val id = "h-" + (++counter)
        return HelperSocket(handshake, id).also { sockets[id] = it }
    }

    fun push(helperId: String, json: String) { runCatching { sockets[helperId]?.send(json) } }
    fun broadcast(json: String) { sockets.values.forEach { runCatching { it.send(json) } } }

    inner class HelperSocket(handshake: IHTTPSession, private val id: String) : WebSocket(handshake) {
        override fun onOpen() {
            runCatching { send(JSONObject().put("type", "hello").put("helperId", id).put("wanted", wanted()).toString()) }
        }
        override fun onClose(code: WebSocketFrame.CloseCode?, reason: String?, initiatedByRemote: Boolean) { sockets.remove(id) }
        override fun onMessage(message: WebSocketFrame) {
            val msg = runCatching { JSONObject(message.textPayload) }.getOrNull() ?: return
            when (msg.optString("type")) {
                "join" -> {
                    onJoin(id, msg.optString("name").ifBlank { "Helper" }.take(30))
                    assignmentFor(id)?.let { (t, title) -> runCatching { send(JSONObject().put("type", "assignment").put("taskId", t).put("title", title).toString()) } }
                }
                "update" -> onUpdate(id, msg.optString("taskId").takeIf { it.isNotBlank() }, msg.optString("status"))
                "heartbeat" -> onHeartbeat(id)
            }
        }
        override fun onPong(pong: WebSocketFrame?) {}
        override fun onException(exception: IOException?) { Log.w("HelpAgent", "ws error", exception) }
    }
}
