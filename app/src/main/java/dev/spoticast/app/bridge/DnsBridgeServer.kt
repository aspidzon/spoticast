package dev.spoticast.app.bridge

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import dev.spoticast.app.runtime.LogStore
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class LocalInterfaceAddr(
    val ifName: String,
    val isIpv6: Boolean,
    val address: String,
    val prefixLength: Int,
    val isLoopback: Boolean,
)

/**
 * Pure filtering, sorting, and wire-formatting logic for local network interfaces
 * exposed to libspoticast_compat.so's getifaddrs() shim.
 */
object InterfaceBridgeProtocol {
    const val REQUEST_IFADDRS = "!IFADDRS"

    private val NON_LAN_PREFIXES = listOf(
        "lo",
        "p2p",
        "rmnet",
        "ccmni",
        "tun",
        "tap",
        "ppp",
        "dummy",
        "sit",
        "ip6tnl",
        "clat",
        "v4-",
        "r_rmnet",
    )

    private val SAFE_IFNAME_REGEX = Regex("[^A-Za-z0-9_.:-]")

    fun sanitizeIfName(raw: String?): String {
        val cleaned = raw?.trim().orEmpty().replace(SAFE_IFNAME_REGEX, "")
        return cleaned.ifEmpty { "wlan0" }.take(31)
    }

    fun isNonLanInterfaceName(name: String): Boolean {
        val lower = name.lowercase()
        return NON_LAN_PREFIXES.any { lower == it || lower.startsWith(it) }
    }

    fun isPreferredLanInterfaceName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith("wlan") ||
            lower.startsWith("eth") ||
            lower.startsWith("en") ||
            lower.startsWith("swlan") ||
            lower.startsWith("ap")
    }

    fun normalizeAndSort(rawLan: List<LocalInterfaceAddr>): List<LocalInterfaceAddr> {
        val seen = HashSet<String>()
        val lan = rawLan
            .filter { !it.isLoopback && it.address.isNotBlank() }
            .sortedWith(
                compareBy<LocalInterfaceAddr>(
                    { it.isIpv6 },
                    { !isPreferredLanInterfaceName(it.ifName) },
                    { it.isIpv6 && it.address.lowercase().startsWith("fe80:") },
                    { it.ifName },
                    { it.address },
                ),
            )
            .filter { seen.add("${it.isIpv6}|${it.address}") }

        return lan + listOf(
            LocalInterfaceAddr(
                ifName = "lo",
                isIpv6 = false,
                address = "127.0.0.1",
                prefixLength = 8,
                isLoopback = true,
            ),
            LocalInterfaceAddr(
                ifName = "lo",
                isIpv6 = true,
                address = "::1",
                prefixLength = 128,
                isLoopback = true,
            ),
        )
    }

    fun formatResponse(addrs: List<LocalInterfaceAddr>): String {
        val sb = StringBuilder()
        for (a in addrs) {
            val ver = if (a.isIpv6) "6" else "4"
            val kind = if (a.isLoopback) "lo" else "lan"
            val maxPrefix = if (a.isIpv6) 128 else 32
            val prefix = a.prefixLength.coerceIn(0, maxPrefix)
            sb.append(ver)
                .append(' ')
                .append(sanitizeIfName(a.ifName))
                .append(' ')
                .append(kind)
                .append(' ')
                .append(a.address)
                .append(' ')
                .append(prefix)
                .append('\n')
        }
        sb.append('\n')
        return sb.toString()
    }

    fun ipv4FromLittleEndianInt(ipInt: Int): String? {
        if (ipInt == 0) return null
        val b0 = ipInt and 0xFF
        val b1 = (ipInt ushr 8) and 0xFF
        val b2 = (ipInt ushr 16) and 0xFF
        val b3 = (ipInt ushr 24) and 0xFF
        // Ignore loopback 127.x.x.x and link-local 169.254.x.x
        if (b0 == 127 || (b0 == 169 && b1 == 254)) return null
        return "$b0.$b1.$b2.$b3"
    }
}

/**
 * Loopback TCP bridge for our LD_PRELOAD compatibility shim (libspoticast_compat.so).
 *
 * 1) DNS resolution: Android lacks /etc/resolv.conf, so glibc cannot resolve DNS
 *    natively without delegating to InetAddress.getAllByName().
 *    Request : "<hostname>\n"
 *    Response: zero or more lines of "4 <ipv4>\n" or "6 <ipv6>\n", terminated by "\n"
 *
 * 2) Network interface enumeration: Android 13–16 SELinux blocks glibc's
 *    NETLINK_ROUTE-based getifaddrs() (EACCES), causing Soloist's mDNS responder
 *    to see zero local IPv4 addresses. We serve the active Wi-Fi/Ethernet addresses
 *    from Android's ConnectivityManager.getLinkProperties() (with NetworkInterface
 *    and WifiManager fallbacks).
 *    Request : "!IFADDRS\n"
 *    Response: zero or more lines of "<4|6> <ifname> <lan|lo> <ip> <prefix>\n",
 *              terminated by "\n"
 */
class DnsBridgeServer(
    context: Context? = null,
    private val interfaceProvider: (() -> List<LocalInterfaceAddr>)? = null,
) : Closeable {
    private val appContext = context?.applicationContext
    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val threadId = AtomicInteger(0)
    private val executor = ThreadPoolExecutor(
        0,
        6,
        30L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        ThreadFactory { r ->
            Thread(r, "spoticast-dns-${threadId.incrementAndGet()}").apply { isDaemon = true }
        },
        ThreadPoolExecutor.CallerRunsPolicy(),
    )
    private val running = AtomicBoolean(true)
    private val lastLoggedIfSummary = AtomicReference<String?>(null)
    @Volatile
    private var cachedIfAddrsWire: String? = null
    @Volatile
    private var cachedIfAddrsAtMs: Long = 0L

    val port: Int get() = serverSocket.localPort

    fun start() {
        executor.execute {
            LogStore.info("DnsBridge", "Escuchando en 127.0.0.1:$port")
            while (running.get()) {
                try {
                    val client = serverSocket.accept()
                    executor.execute { handleQuery(client) }
                } catch (_: SocketException) {
                    break
                } catch (e: Exception) {
                    if (running.get()) {
                        LogStore.warn("DnsBridge", "Error en DNS bridge: ${e.message}")
                    }
                }
            }
        }
    }

    private fun handleQuery(socket: Socket) {
        try {
            socket.soTimeout = 4000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            val req = reader.readLine()?.trim().orEmpty()
            if (req == InterfaceBridgeProtocol.REQUEST_IFADDRS) {
                val wire = if (interfaceProvider != null) {
                    val addrs = interfaceProvider.invoke()
                    logInterfaceSummaryIfChanged(addrs)
                    InterfaceBridgeProtocol.formatResponse(addrs)
                } else {
                    val now = System.currentTimeMillis()
                    val cached = cachedIfAddrsWire
                    if (cached != null && now - cachedIfAddrsAtMs < IFADDRS_CACHE_TTL_MS) {
                        cached
                    } else {
                        val addrs = collectLocalInterfaces()
                        logInterfaceSummaryIfChanged(addrs)
                        InterfaceBridgeProtocol.formatResponse(addrs).also {
                            cachedIfAddrsWire = it
                            cachedIfAddrsAtMs = now
                        }
                    }
                }
                writer.write(wire)
                writer.flush()
                return
            }
            if (req.isNotEmpty()) {
                val results = runCatching { InetAddress.getAllByName(req) }.getOrNull()
                results?.forEach { addr ->
                    val prefix = when (addr) {
                        is Inet4Address -> "4"
                        is Inet6Address -> "6"
                        else -> null
                    }
                    val ip = addr.hostAddress?.substringBefore('%')
                    if (prefix != null && !ip.isNullOrBlank()) {
                        writer.write("$prefix $ip\n")
                    }
                }
            }
            writer.write("\n")
            writer.flush()
        } catch (_: Exception) {
            // Silent per-query failure returns empty result to caller
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun logInterfaceSummaryIfChanged(addrs: List<LocalInterfaceAddr>) {
        val lanIpv4 = addrs.filter { !it.isLoopback && !it.isIpv6 }
        val summary = if (lanIpv4.isEmpty()) {
            "none"
        } else {
            lanIpv4.joinToString(", ") { "${it.ifName}=${it.address}/${it.prefixLength}" }
        }
        if (lastLoggedIfSummary.getAndSet(summary) != summary) {
            if (lanIpv4.isEmpty()) {
                LogStore.warn("DnsBridge", "getifaddrs: sin dirección IPv4 LAN disponible (¿Wi-Fi desconectado?)")
            } else {
                LogStore.info("DnsBridge", "getifaddrs -> $summary")
            }
        }
    }

    private fun collectLocalInterfaces(): List<LocalInterfaceAddr> {
        val lan = mutableListOf<LocalInterfaceAddr>()

        // 1. Primary: Android ConnectivityManager LinkProperties (Binder IPC, works on Android 8..16+)
        appContext?.let { ctx ->
            runCatching {
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return@runCatching
                val orderedNetworks = LinkedHashSet<Network>()
                cm.activeNetwork?.let { orderedNetworks.add(it) }
                @Suppress("DEPRECATION")
                cm.allNetworks.forEach { orderedNetworks.add(it) }

                for (net in orderedNetworks) {
                    val caps = cm.getNetworkCapabilities(net) ?: continue
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                    val isLan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (!isLan) continue

                    val lp = cm.getLinkProperties(net) ?: continue
                    val ifName = InterfaceBridgeProtocol.sanitizeIfName(lp.interfaceName)
                    for (linkAddr in lp.linkAddresses) {
                        val addr = linkAddr.address ?: continue
                        if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) continue
                        if (addr is Inet4Address && addr.isLinkLocalAddress) continue
                        val ip = addr.hostAddress?.substringBefore('%') ?: continue
                        lan.add(
                            LocalInterfaceAddr(
                                ifName = ifName,
                                isIpv6 = addr is Inet6Address,
                                address = ip,
                                prefixLength = linkAddr.prefixLength,
                                isLoopback = false,
                            ),
                        )
                    }
                }
            }
        }

        // 2. Fallback: Java NetworkInterface enumeration (for hotspot/tethering or non-CM setups)
        if (lan.none { !it.isIpv6 }) {
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                while (ifaces.hasMoreElements()) {
                    val ni = ifaces.nextElement()
                    val name = ni.name ?: continue
                    if (!ni.isUp || ni.isLoopback || ni.isPointToPoint || ni.isVirtual) continue
                    if (InterfaceBridgeProtocol.isNonLanInterfaceName(name)) continue
                    for (ia in ni.interfaceAddresses) {
                        val addr = ia.address ?: continue
                        if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) continue
                        if (addr is Inet4Address && addr.isLinkLocalAddress) continue
                        val ip = addr.hostAddress?.substringBefore('%') ?: continue
                        lan.add(
                            LocalInterfaceAddr(
                                ifName = InterfaceBridgeProtocol.sanitizeIfName(name),
                                isIpv6 = addr is Inet6Address,
                                address = ip,
                                prefixLength = ia.networkPrefixLength.toInt(),
                                isLoopback = false,
                            ),
                        )
                    }
                }
            }
        }

        // 3. Last-resort fallback: WifiManager legacy IPv4
        if (lan.none { !it.isIpv6 }) {
            appContext?.let { ctx ->
                runCatching {
                    val wm = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return@runCatching
                    @Suppress("DEPRECATION")
                    val ipStr = InterfaceBridgeProtocol.ipv4FromLittleEndianInt(wm.connectionInfo?.ipAddress ?: 0)
                    if (ipStr != null) {
                        lan.add(
                            LocalInterfaceAddr(
                                ifName = "wlan0",
                                isIpv6 = false,
                                address = ipStr,
                                prefixLength = 24,
                                isLoopback = false,
                            ),
                        )
                    }
                }
            }
        }

        return InterfaceBridgeProtocol.normalizeAndSort(lan)
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
        executor.shutdownNow()
    }

    companion object {
        private const val IFADDRS_CACHE_TTL_MS = 3_000L
    }
}
