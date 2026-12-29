package dev.spoticast.app.bridge

import dev.spoticast.app.runtime.LogStore
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loopback TCP DNS resolver for our LD_PRELOAD compatibility shim
 * (libspoticast_compat.so). Android lacks /etc/resolv.conf, so glibc cannot
 * resolve DNS natively without delegating to InetAddress.getAllByName().
 *
 * Protocol:
 *   Request : "<hostname>\n"
 *   Response: zero or more lines of "4 <ipv4>\n" or "6 <ipv6>\n", terminated by "\n"
 */
class DnsBridgeServer : Closeable {
    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val executor = Executors.newCachedThreadPool()
    private val running = AtomicBoolean(true)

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
            val host = reader.readLine()?.trim().orEmpty()
            if (host.isNotEmpty()) {
                val results = runCatching { InetAddress.getAllByName(host) }.getOrNull()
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

    override fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
        executor.shutdownNow()
    }
}
