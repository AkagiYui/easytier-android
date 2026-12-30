package io.github.akagiyui.easytier

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.akagiyui.easytier.engine.Native
import io.github.akagiyui.easytier.engine.OperationFailed
import io.github.akagiyui.easytier.model.*
import java.io.DataInputStream
import java.net.*
import java.util.UUID
import java.util.concurrent.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeTest {
    private val loop = InetAddress.getByName("127.0.0.1")
    private val used = mutableSetOf<Int>()

    private fun port(): Int {
        while (true) {
            val p = ServerSocket(0, 1, loop).use { it.localPort }
            if (used.add(p)) return p
        }
    }

    private val key = UUID.randomUUID().toString()
    private val listener = port()

    private fun node(n: Int): Network {
        val invite =
            if (n == 1) "listeners = [\"tcp://127.0.0.1:$listener\"]"
            else "listeners = []\npeer = [{uri=\"tcp://127.0.0.1:$listener\"}]"
        val cfg =
            Native.parse(
                """
            instance_name = "node-$n"
            hostname = "node-$n"
            ipv4 = "192.0.2.$n/24"
            dhcp = false
            stun_servers = []
            stun_servers_v6 = []
            tcp_stun_servers = []
            $invite
            [network_identity]
            network_name = "android-test"
            network_secret = "$key"
            [flags]
            bind_device = false
            disable_p2p = true
            disable_upnp = true
            enable_ipv6 = false
            disable_tcp_hole_punching = true
            disable_udp_hole_punching = true
        """
                    .trimIndent(),
            )
        return Network(json = cfg.toString(), port = port(), minBattery = 0)
    }

    private fun status() =
        Native.request("status", JSONObject().put("detail", true))
            .array("rows")
            .objects()
            .map(Running::decode)

    private fun waitFor(predicate: (List<Running>) -> Boolean) {
        repeat(60) {
            if (predicate(status())) return
            Thread.sleep(250)
        }
        fail("state=" + status().map { it.status to it.count })
    }

    @After
    fun close() {
        Native.request("clear")
    }

    @Test
    fun importExportAndErrorsHaveNoSecrets() {
        val p = node(1)
        val roundTrip = Native.parse(Native.format(p.config))
        assertEquals(p.name, roundTrip.label())
        assertEquals(key, roundTrip.obj("network_identity").str("network_secret"))
        for (text in
            listOf(
                "ipv4 = '999.0.0.1/24'",
                "ipv6 = 'fd00:gggg::1'",
                "invalid = [$key",
                "credential_file = '$key'",
                "[flags]\nenable_encryption = false",
            )) {
            val error = assertThrows(OperationFailed::class.java) { Native.parse(text) }
            assertFalse(error.message!!.contains(key))
        }
    }

    @Test
    fun simultaneousNetworksAndLiveTelemetry() {
        val a = node(1)
        val b = node(2)
        Native.start(a, Mode.PROXY)
        waitFor { it.singleOrNull()?.status == "Running" }
        Native.start(b, Mode.PROXY)
        waitFor {
            it.size == 2 && it.all { p -> p.count == 1 && p.peers.single().links.isNotEmpty() }
        }
        assertTrue(status().all { it.ip.startsWith("192.0.2.") && it.peers.single().direct })
        Native.stop(a.id)
        waitFor { it.singleOrNull()?.id == b.id }
        Native.stop(b.id)
        assertTrue(status().isEmpty())
    }

    private fun auth(p: Network, wrong: Boolean = false): Socket {
        val socket = Socket(loop, p.port)
        socket.soTimeout = 7000
        val out = socket.getOutputStream()
        val input = DataInputStream(socket.getInputStream())
        out.write(byteArrayOf(5, 2, 0, 2))
        assertEquals(5, input.read())
        assertEquals(2, input.read())
        val user = "easytier".toByteArray()
        val pass = (if (wrong) UUID.randomUUID().toString() else p.proxyPassword).toByteArray()
        out.write(
            byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(pass.size.toByte()) + pass,
        )
        assertEquals(1, input.read())
        assertEquals(if (wrong) 1 else 0, input.read())
        return socket
    }

    private fun dest(port: Int) =
        byteArrayOf(1, 192.toByte(), 0, 2, 1, (port shr 8).toByte(), port.toByte())

    private fun request(s: Socket, cmd: Int, target: ByteArray): Int {
        s.getOutputStream().write(byteArrayOf(5, cmd.toByte(), 0) + target)
        val result = ByteArray(10)
        DataInputStream(s.getInputStream()).readFully(result)
        assertEquals("SOCKS reply", 0, result[1].toInt())
        return (result[8].toInt() and 255) * 256 + (result[9].toInt() and 255)
    }

    @Test
    fun authenticatedSocksAndLoopbackPolicy() {
        ServerSocket(0, 2, loop).use { allowed ->
            ServerSocket(0, 2, loop).use { blocked ->
                DatagramSocket(0, loop).use { udp ->
                    val a =
                        node(1)
                            .copy(
                                inboundTcp = allowed.localPort.toString(),
                                inboundUdp = udp.localPort.toString(),
                            )
                    val b = node(2)
                    Native.start(a, Mode.PROXY)
                    Native.start(b, Mode.PROXY)
                    waitFor { it.size == 2 && it.all { p -> p.count == 1 } }
                    auth(b, true).close()
                    Socket(loop, b.port).use { s ->
                        s.soTimeout = 1500
                        s.getOutputStream().write(byteArrayOf(5, 1, 0))
                        assertEquals(5, s.getInputStream().read())
                        assertEquals(255, s.getInputStream().read())
                    }
                    allowed.soTimeout = 6000
                    auth(b).use { s ->
                        request(s, 1, dest(allowed.localPort))
                        s.getOutputStream().write(41)
                        allowed.accept().use { remote ->
                            remote.soTimeout = 3000
                            assertEquals(41, remote.getInputStream().read())
                            remote.getOutputStream().write(42)
                            assertEquals(42, s.getInputStream().read())
                        }
                    }
                    auth(b).use { s ->
                        s.getOutputStream().write(byteArrayOf(5, 1, 0) + dest(blocked.localPort))
                        blocked.soTimeout = 1200
                        assertThrows(SocketTimeoutException::class.java) {
                            blocked.accept().close()
                        }
                    }
                    DatagramSocket(0, loop).use { blockedUdp ->
                        auth(b).use { s ->
                            val relay = request(s, 3, byteArrayOf(1, 0, 0, 0, 0, 0, 0))
                            DatagramSocket(0, loop).use { origin ->
                                val buf =
                                    byteArrayOf(0, 0, 0) +
                                        dest(blockedUdp.localPort) +
                                        byteArrayOf(99)
                                origin.send(DatagramPacket(buf, buf.size, loop, relay))
                                blockedUdp.soTimeout = 900
                                assertThrows(SocketTimeoutException::class.java) {
                                    blockedUdp.receive(DatagramPacket(ByteArray(50), 50))
                                }
                            }
                        }
                    }
                    auth(b).use { s ->
                        val relay = request(s, 3, byteArrayOf(1, 0, 0, 0, 0, 0, 0))
                        DatagramSocket(0, loop).use { origin ->
                            val buf =
                                byteArrayOf(0, 0, 0) + dest(udp.localPort) + byteArrayOf(80, 81)
                            origin.send(DatagramPacket(buf, buf.size, loop, relay))
                            val packet = DatagramPacket(ByteArray(100), 100)
                            udp.soTimeout = 5000
                            udp.receive(packet)
                            assertEquals(2, packet.length)
                            udp.send(packet)
                            packet.length = 100
                            origin.soTimeout = 5000
                            origin.receive(packet)
                            assertArrayEquals(buf, packet.data.copyOf(packet.length))
                        }
                    }
                }
            }
        }
    }
}
