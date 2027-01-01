package com.inkreader.tts

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal const val VOICE_MARKER = "INKREADER_VOICE_V1"
internal const val DISCOVERY_PORT = 37261
internal val VOICE_PORTS = listOf(37262, 18762, 28762, 8762)

/** A physical, numeric IPv4 subnet. No DNS, public addresses, or VPN interfaces. */
internal data class VoiceSubnet(val host: String, val prefix: Int, val name: String = "") {
    private val value = ipv4Number(host)
    private val mask = if (prefix in 1..32) (0xffffffffL shl (32 - prefix)) and 0xffffffffL else 0
    val usable: Boolean get() = value != null && prefix in 1..30 && VoiceAddress.valid(host) && !host.startsWith("127.")
    fun contains(other: String): Boolean {
        val ip = ipv4Number(other) ?: return false
        return usable && VoiceAddress.valid(other) && (ip and mask) == (value!! and mask)
    }
    fun broadcast(): String? = if (usable) ipv4String((value!! and mask) or (mask xor 0xffffffffL)) else null
    /** Directed broadcast covers the real subnet; active fallback is limited to its local /24 or smaller. */
    fun peers(): List<String> {
        if (!usable) return emptyList()
        val p = maxOf(prefix, 24)
        val m = (0xffffffffL shl (32 - p)) and 0xffffffffL
        val first = value!! and m
        val last = first or (m xor 0xffffffffL)
        return ((first + 1) until last).map(::ipv4String).filter { it != host && VoiceAddress.valid(it) }
    }
}
internal fun ipv4Number(host: String): Long? {
    val p = host.split('.')
    if (p.size != 4) return null
    var n = 0L
    for (s in p) {
        if (s.isEmpty() || s.length > 3 || (s.length > 1 && s[0] == '0') || s.any { it !in '0'..'9' }) return null
        val v = s.toIntOrNull() ?: return null
        if (v !in 0..255) return null
        n = (n shl 8) or v.toLong()
    }
    return n
}
internal fun ipv4String(n: Long): String = (3 downTo 0).joinToString(".") { ((n shr (it * 8)) and 255).toString() }
internal fun physicalVoiceInterface(name: String): Boolean {
    val n = name.lowercase()
    return listOf("wlan", "swlan", "ap", "softap", "eth", "wifi", "p2p", "br", "usb", "rndis").any(n::startsWith)
}
internal fun voiceLocateProof(key: String, nonce: String, id: String, host: String, port: Int): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key.toByteArray(Charsets.US_ASCII), "HmacSHA256"))
    return mac.doFinal("$VOICE_MARKER:locate-v2:$nonce:$id:$host:$port".toByteArray(Charsets.US_ASCII))
        .joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) }
}
internal fun validLocateProof(body: JSONObject, expectedId: String?, key: String, nonce: String, host: String, port: Int): String? {
    val id = body.optString("id")
    val proof = body.optString("proof")
    if (body.optString("service") != VOICE_MARKER || body.optString("nonce") != nonce ||
        body.optString("host") != host || body.optInt("port") != port || body.optInt("version") != 2 ||
        !id.matches(Regex("[a-f0-9]{32}")) || (expectedId != null && id != expectedId) ||
        !proof.matches(Regex("[a-f0-9]{64}"))) return null
    return id.takeIf { MessageDigest.isEqual(proof.toByteArray(Charsets.US_ASCII),
        voiceLocateProof(key, nonce, id, host, port).toByteArray(Charsets.US_ASCII)) }
}
internal data class VoiceEndpoint(val host: String, val port: Int, val id: String = "", val modern: Boolean = false)
internal data class VoiceLanState(val subnets: List<VoiceSubnet>, val vpn: Boolean, val defaultHandle: Long,
                                  val routes: Map<String, Network>) {
    val fingerprint: String get() = "$defaultHandle/$vpn/" + subnets.sortedWith(compareBy({it.name},{it.host},{it.prefix}))
        .joinToString("|") { "${it.name}:${it.host}/${it.prefix}" }
    fun currentHost(host: String): Boolean = host.startsWith("127.") || subnets.any { it.contains(host) }
}
internal sealed interface LocateResult {
    data class Verified(val endpoint: VoiceEndpoint): LocateResult
    data object Rejected: LocateResult
}

/** Network-scoped LAN discovery. Binding a Wi-Fi Network is explicitly disabled whenever a VPN is visible.
 * Default sockets respect VPN/lockdown policy; no VPN protect(), bypass, or route configuration changes.
 */
internal class VoiceLanDiscovery(context: Context) {
    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    @Suppress("DEPRECATION")
    fun snapshot(): VoiceLanState {
        val networks = runCatching { cm?.allNetworks?.toList().orEmpty() }.getOrDefault(emptyList())
        val active = runCatching { cm?.activeNetwork }.getOrNull()
        val vpn = (networks + listOfNotNull(active)).distinct().any {
            runCatching { cm?.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }.getOrDefault(false)
        }
        val subnets = linkedMapOf<String, VoiceSubnet>()
        val routes = linkedMapOf<String, Network>()
        for (network in networks) {
            val cap = runCatching { cm?.getNetworkCapabilities(network) }.getOrNull() ?: continue
            if (cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !(cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) continue
            val props = runCatching { cm?.getLinkProperties(network) }.getOrNull() ?: continue
            val name = props.interfaceName ?: "wifi"
            props.linkAddresses.forEach { link ->
                val host = (link.address as? Inet4Address)?.hostAddress ?: return@forEach
                val subnet = VoiceSubnet(host, link.prefixLength, name)
                if (subnet.usable) {
                    subnets["$host/${link.prefixLength}"] = subnet
                    if (!vpn && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) routes[host] = network
                }
            }
        }
        // The hotspot's serving interface is frequently absent from ConnectivityManager.allNetworks.
        runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }.getOrDefault(emptyList()).forEach { nic ->
            if (!runCatching { nic.isUp && !nic.isLoopback && physicalVoiceInterface(nic.name) }.getOrDefault(false)) return@forEach
            nic.interfaceAddresses.forEach linkLoop@{ link ->
                val host = (link.address as? Inet4Address)?.hostAddress ?: return@linkLoop
                val subnet = VoiceSubnet(host, link.networkPrefixLength.toInt(), nic.name)
                if (subnet.usable) subnets.putIfAbsent("$host/${subnet.prefix}", subnet)
            }
        }
        return VoiceLanState(subnets.values.take(4), vpn, active?.networkHandle ?: -1L, routes)
    }

    fun open(url: URL, state: VoiceLanState = snapshot()): HttpURLConnection {
        val route = if (!state.vpn) state.subnets.firstNotNullOfOrNull { s ->
            state.routes[s.host]?.takeIf { s.contains(url.host) }
        } else null
        return ((route?.let { runCatching { it.openConnection(url, Proxy.NO_PROXY) }.getOrNull() }
            ?: url.openConnection(Proxy.NO_PROXY)) as HttpURLConnection).apply {
            instanceFollowRedirects = false
            useCaches = false
        }
    }

    fun locate(endpoint: VoiceEndpoint, key: String, id: String?, state: VoiceLanState,
               quick: Boolean = false): LocateResult {
        if (!VoiceAddress.valid(endpoint.host) || endpoint.port !in 1..65535) return LocateResult.Rejected
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val path = "/v1/locate?nonce=$nonce" + (id?.let { "&id=$it" } ?: "")
        val c = runCatching { open(URL("http://${endpoint.host}:${endpoint.port}$path"), state) }.getOrNull()
            ?: return LocateResult.Rejected
        try {
            c.connectTimeout = if (quick) 260 else 1000
            c.readTimeout = if (quick) 350 else 1200
            // Deliberately NO Authorization header on discovery: only verify HMAC possession.
            val status = c.responseCode
            if (status != 200) return LocateResult.Rejected
            val raw = c.inputStream.use { input ->
                val b = ByteArray(2048); var n = 0
                while (n < b.size) { val got = input.read(b, n, b.size - n); if (got < 0) break; n += got }
                if (n == b.size) return LocateResult.Rejected
                String(b, 0, n, Charsets.UTF_8)
            }
            val match = validLocateProof(JSONObject(raw), id, key, nonce, endpoint.host, endpoint.port)
                ?: return LocateResult.Rejected
            return LocateResult.Verified(endpoint.copy(id = match, modern = true))
        } catch (_: Exception) { return LocateResult.Rejected }
        finally { c.disconnect() }
    }

    fun discover(expectedId: String?, state: VoiceLanState): List<VoiceEndpoint> {
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val payload = JSONObject().put("service", VOICE_MARKER).put("nonce", nonce).put("version", 2).toString().toByteArray()
        val sendScopes: List<VoiceSubnet?> = if (state.subnets.isEmpty()) emptyList() else listOf(null) + state.subnets
        if (sendScopes.isEmpty()) return emptyList()
        val workers = Executors.newFixedThreadPool(sendScopes.size)
        try {
            val end = SystemClock.elapsedRealtime() + 2200
            val futures = sendScopes.map { subnet -> workers.submit<List<VoiceEndpoint>> {
                val found = linkedMapOf<Pair<String, Int>, VoiceEndpoint>()
                runCatching {
                    DatagramSocket(null).use { socket ->
                        socket.broadcast = true
                        socket.reuseAddress = true
                        val addr = subnet?.let { InetAddress.getByName(it.host) }
                        socket.bind(InetSocketAddress(addr, 0))
                        if (!state.vpn && subnet != null) state.routes[subnet.host]?.bindSocket(socket)
                        socket.soTimeout = 100
                        fun send(dst: String) {
                            runCatching { socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName(dst), DISCOVERY_PORT)) }
                        }
                        var remainingPackets = 96
                        fun listen(until: Long) {
                            while (remainingPackets > 0 && found.size < 6 && !Thread.currentThread().isInterrupted && SystemClock.elapsedRealtime() < until) {
                                try {
                                    val packet = DatagramPacket(ByteArray(2048), 2048)
                                    socket.receive(packet)
                                    remainingPackets--
                                    val host = packet.address.hostAddress ?: continue
                                    val body = JSONObject(String(packet.data, 0, packet.length, Charsets.UTF_8))
                                    val id = body.optString("id")
                                    val port = body.optInt("port")
                                    if (state.currentHost(host) && body.optString("service") == VOICE_MARKER &&
                                        body.optString("nonce") == nonce && port in 1..65535 && id.matches(Regex("[a-f0-9]{32}")) &&
                                        (expectedId == null || id == expectedId)) {
                                        if (body.optInt("discoveryVersion") < 2 || found.keys.any { it.first == host }) continue
                                        found[host to port] = VoiceEndpoint(host, port, id, modern = true)
                                        if (expectedId != null) return
                                    }
                                } catch (_: SocketTimeoutException) { }
                                catch (_: Exception) { }
                            }
                        }
                        if (subnet == null) {
                            send("255.255.255.255")
                            state.subnets.mapNotNull { it.broadcast() }.distinct().forEach(::send)
                        } else subnet.broadcast()?.let(::send)
                        listen(SystemClock.elapsedRealtime() + 350)
                        // If AP filters broadcast, use bounded direct UDP discovery within that local subnet.
                        // Only service marker + random nonce is transmitted; never the pairing code.
                        if (found.isEmpty() && subnet != null) {
                            val sendDeadline = SystemClock.elapsedRealtime() + 450
                            subnet.peers().forEachIndexed { i, peer ->
                                if (Thread.currentThread().isInterrupted || SystemClock.elapsedRealtime() > sendDeadline) return@forEachIndexed
                                send(peer)
                                if (i % 32 == 31) Thread.sleep(4)
                            }
                        }
                        if (found.isEmpty() || expectedId == null) listen(SystemClock.elapsedRealtime() + 900)
                    }
                }
                found.values.toList()
            } }
            return futures.flatMap { runCatching { it.get(maxOf(1L, end - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS) }.getOrDefault(emptyList()) }
                .distinctBy { it.host to it.port }.take(6)
        } finally { workers.shutdownNow() }
    }

    /** Last resort for LANs blocking UDP broadcasts AND directed UDP.
     * Probe only the current private subnet (not arbitrary IPs), in a bounded time window.
     * No Bearer/code is sent to any candidate until it proves possession of the existing key.
     */
    fun locateFallback(key: String, id: String?, state: VoiceLanState, savedHost: String, savedPort: Int): VoiceEndpoint? {
        val hosts = state.subnets.flatMap { it.peers() }.distinct().sortedBy { if (it == savedHost) 0 else 1 }.take(254)
        if (hosts.isEmpty()) return null
        val ports = listOf(savedPort, VOICE_PORTS.first()).filter { it in 1..65535 }.distinct()
        val scans = hosts.flatMap { host -> ports.map { port -> VoiceEndpoint(host, port) } }
        val workers = Executors.newFixedThreadPool(minOf(24, scans.size))
        val tasks = ExecutorCompletionService<VoiceEndpoint?>(workers)
        try {
            scans.forEach { ep -> tasks.submit { (locate(ep, key, id, state, quick = true) as? LocateResult.Verified)?.endpoint } }
            val end = SystemClock.elapsedRealtime() + 3400
            repeat(scans.size) {
                val remaining = end - SystemClock.elapsedRealtime()
                if (remaining <= 0) return null
                val result = tasks.poll(remaining, TimeUnit.MILLISECONDS) ?: return null
                runCatching { result.get() }.getOrNull()?.let { return it }
            }
            return null
        } finally { workers.shutdownNow() }
    }
}
