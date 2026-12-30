package io.github.akagiyui.easytier

import io.github.akagiyui.easytier.engine.OperationFailed
import io.github.akagiyui.easytier.engine.inspectProxy
import io.github.akagiyui.easytier.model.Uplink
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ProxyTest {
    private fun mock(auth: Boolean, udp: Boolean) {
        val pool = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 4000
                val test = if (auth) "test-value" else ""
                val config = Uplink("org.example.channel", server.localPort, test, test)
                val task = pool.submit {
                    server.accept().use { client ->
                        client.soTimeout = 4000
                        val input = DataInputStream(client.getInputStream())
                        val output = client.getOutputStream()
                        val method = if (auth) 2 else 0
                        assertEquals(5, input.readUnsignedByte())
                        assertEquals(1, input.readUnsignedByte())
                        assertEquals(method, input.readUnsignedByte())
                        output.write(byteArrayOf(5, method.toByte()))
                        if (auth) {
                            assertEquals(1, input.readUnsignedByte())
                            repeat(2) {
                                val value = ByteArray(input.readUnsignedByte())
                                input.readFully(value)
                                assertEquals(test, value.decodeToString())
                            }
                            output.write(byteArrayOf(1, 0))
                        }
                        val request = ByteArray(10)
                        input.readFully(request)
                        assertArrayEquals(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0), request)
                        output.write(byteArrayOf(5, if (udp) 0 else 7, 0, 1, 127, 0, 0, 1, 31, 100))
                        // On a refusal the client may close with an unread response body.
                        if (udp) assertEquals(-1, input.read())
                    }
                }
                if (udp) assertTrue(inspectProxy(config).contains("通过"))
                else assertThrows(OperationFailed::class.java) { inspectProxy(config) }
                task.get(5, TimeUnit.SECONDS)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun noAuthentication() {
        mock(false, true)
    }

    @Test
    fun authenticated() {
        mock(true, true)
    }

    @Test
    fun udpNotSupported() {
        mock(false, false)
    }
}
