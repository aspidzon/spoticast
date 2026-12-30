package dev.spoticast.app

import dev.spoticast.app.bridge.DnsBridgeServer
import dev.spoticast.app.bridge.InterfaceBridgeProtocol
import dev.spoticast.app.bridge.LocalInterfaceAddr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Socket

class InterfaceBridgeTest {

    @Test
    fun normalizeAndSortPrioritizesLanIpv4AndAppendsLoopback() {
        val raw = listOf(
            LocalInterfaceAddr("wlan0", isIpv6 = true, address = "fe80::1", prefixLength = 64, isLoopback = false),
            LocalInterfaceAddr("br0", isIpv6 = false, address = "10.0.0.5", prefixLength = 24, isLoopback = false),
            LocalInterfaceAddr("wlan0", isIpv6 = false, address = "192.168.1.42", prefixLength = 24, isLoopback = false),
            LocalInterfaceAddr("wlan0", isIpv6 = false, address = "192.168.1.42", prefixLength = 24, isLoopback = false),
            LocalInterfaceAddr("wlan0", isIpv6 = true, address = "2001:db8::1", prefixLength = 64, isLoopback = false),
        )

        val sorted = InterfaceBridgeProtocol.normalizeAndSort(raw)
        assertEquals(6, sorted.size)
        assertEquals("192.168.1.42", sorted[0].address)
        assertEquals("wlan0", sorted[0].ifName)
        assertEquals("10.0.0.5", sorted[1].address)
        assertEquals("2001:db8::1", sorted[2].address)
        assertEquals("fe80::1", sorted[3].address)
        assertEquals("127.0.0.1", sorted[4].address)
        assertTrue(sorted[4].isLoopback)
        assertEquals("::1", sorted[5].address)
        assertTrue(sorted[5].isLoopback)
    }

    @Test
    fun formatResponseMatchesCompatShimWireFormat() {
        val addrs = InterfaceBridgeProtocol.normalizeAndSort(
            listOf(
                LocalInterfaceAddr("wlan0", isIpv6 = false, address = "192.168.0.15", prefixLength = 24, isLoopback = false),
            ),
        )

        val wire = InterfaceBridgeProtocol.formatResponse(addrs)
        assertEquals(
            "4 wlan0 lan 192.168.0.15 24\n" +
                "4 lo lo 127.0.0.1 8\n" +
                "6 lo lo ::1 128\n" +
                "\n",
            wire,
        )
    }

    @Test
    fun filtersNonLanInterfacesAndLinkLocalWifiInt() {
        assertTrue(InterfaceBridgeProtocol.isNonLanInterfaceName("p2p0"))
        assertTrue(InterfaceBridgeProtocol.isNonLanInterfaceName("rmnet_data0"))
        assertTrue(InterfaceBridgeProtocol.isNonLanInterfaceName("tun0"))
        assertFalse(InterfaceBridgeProtocol.isNonLanInterfaceName("wlan0"))
        assertFalse(InterfaceBridgeProtocol.isNonLanInterfaceName("eth0"))

        // 192.168.1.42 in little-endian int
        val lanInt = (42 shl 24) or (1 shl 16) or (168 shl 8) or 192
        assertEquals("192.168.1.42", InterfaceBridgeProtocol.ipv4FromLittleEndianInt(lanInt))

        // 169.254.10.20 (link-local APIPA) must be rejected
        val apipaInt = (20 shl 24) or (10 shl 16) or (254 shl 8) or 169
        assertNull(InterfaceBridgeProtocol.ipv4FromLittleEndianInt(apipaInt))

        // 127.0.0.1 (loopback) must be rejected
        val loInt = (1 shl 24) or 127
        assertNull(InterfaceBridgeProtocol.ipv4FromLittleEndianInt(loInt))
        assertNull(InterfaceBridgeProtocol.ipv4FromLittleEndianInt(0))
    }

    @Test
    fun dnsBridgeServesIfaddrsOverLoopbackTcp() {
        val fakeAddrs = InterfaceBridgeProtocol.normalizeAndSort(
            listOf(
                LocalInterfaceAddr("wlan0", isIpv6 = false, address = "192.168.50.23", prefixLength = 24, isLoopback = false),
            ),
        )
        val server = DnsBridgeServer(context = null, interfaceProvider = { fakeAddrs })
        server.start()
        try {
            Socket("127.0.0.1", server.port).use { sock ->
                sock.soTimeout = 3000
                val writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                writer.write("${InterfaceBridgeProtocol.REQUEST_IFADDRS}\n")
                writer.flush()

                val lines = mutableListOf<String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    lines.add(line)
                }

                assertEquals(
                    listOf(
                        "4 wlan0 lan 192.168.50.23 24",
                        "4 lo lo 127.0.0.1 8",
                        "6 lo lo ::1 128",
                    ),
                    lines,
                )
            }
        } finally {
            server.close()
        }
    }
}
