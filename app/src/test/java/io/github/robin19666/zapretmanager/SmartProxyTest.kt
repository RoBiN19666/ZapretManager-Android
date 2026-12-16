package io.github.robin19666.zapretmanager

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.remote.SmartProxy
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru")
class SmartProxyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val stopped = AtomicBoolean(false)
    private val sockets = mutableListOf<ServerSocket>()

    @After
    fun tearDown() {
        stopped.set(true)
        SmartProxy.stop()
        sockets.forEach { runCatching { it.close() } }
    }

    @Test
    fun autoModeUsesPerConnectionRouterUnlessAllTraffic() {
        assertTrue(
            SmartProxy.usesRouter(
                AppSettings(remoteVpnEnabled = true, remoteVpnAuto = true, remoteVpnAllTraffic = false),
            ),
        )
        assertFalse(
            SmartProxy.usesRouter(
                AppSettings(remoteVpnEnabled = true, remoteVpnAuto = true, remoteVpnAllTraffic = true),
            ),
        )
        assertTrue(
            SmartProxy.usesRouter(
                AppSettings(remoteVpnEnabled = true, remoteVpnAuto = false, remoteVpnPerConnection = true),
            ),
        )
        assertFalse(
            SmartProxy.usesRouter(
                AppSettings(remoteVpnEnabled = true, remoteVpnAuto = false, remoteVpnPerConnection = false),
            ),
        )
    }

    @Test
    fun fallsBackToRemoteWhenByedpiAcceptsButStaysSilent() {
        fakeSocks(31080, delayMs = 5_000, response = null)
        fakeSocks(32080, delayMs = 0, response = "REMOTE".toByteArray())
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnServices = "YouTube",
            remoteVpnAuto = true,
        )
        assertTrue(
            SmartProxy.start(
                context,
                settings,
                byedpiPort = 31080,
                remotePort = 32080,
                listenPort = 32081,
            ),
        )
        val client = Socket()
        client.connect(InetSocketAddress("127.0.0.1", 32081), 2_000)
        client.soTimeout = 6_000
        val input = DataInputStream(client.getInputStream())
        val output = DataOutputStream(client.getOutputStream())
        output.write(byteArrayOf(5, 1, 0))
        output.flush()
        assertEquals(5, input.readUnsignedByte())
        assertEquals(0, input.readUnsignedByte())
        output.write(byteArrayOf(5, 1, 0, 3, 11))
        output.write("youtube.com".toByteArray())
        output.write(byteArrayOf(0, 443.toByte()))
        output.flush()
        assertEquals(5, input.readUnsignedByte())
        assertEquals(0, input.readUnsignedByte())
        input.skipBytes(8)
        val result = ByteArray(6)
        input.readFully(result)
        assertEquals("REMOTE", String(result))
        client.close()
    }

    @Test
    fun fallsBackToRemoteWhenByedpiResetsConnection() {
        fakeSocksReset(31084)
        fakeSocks(32084, delayMs = 0, response = "REMOTE".toByteArray())
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnServices = "YouTube",
            remoteVpnAuto = true,
            remoteVpnPerConnection = true,
        )
        assertTrue(
            SmartProxy.start(
                context,
                settings,
                byedpiPort = 31084,
                remotePort = 32084,
                listenPort = 32085,
            ),
        )
        val client = Socket()
        client.connect(InetSocketAddress("127.0.0.1", 32085), 2_000)
        client.soTimeout = 6_000
        val input = DataInputStream(client.getInputStream())
        val output = DataOutputStream(client.getOutputStream())
        output.write(byteArrayOf(5, 1, 0))
        output.flush()
        assertEquals(5, input.readUnsignedByte())
        assertEquals(0, input.readUnsignedByte())
        output.write(byteArrayOf(5, 1, 0, 3, 11))
        output.write("youtube.com".toByteArray())
        output.write(byteArrayOf(0, 443.toByte()))
        output.flush()
        assertEquals(5, input.readUnsignedByte())
        assertEquals(0, input.readUnsignedByte())
        input.skipBytes(8)
        val result = ByteArray(6)
        input.readFully(result)
        assertEquals("REMOTE", String(result))
        client.close()
    }

    @Test
    fun keepsByedpiWhenItAnswersFirst() {
        fakeSocks(31082, delayMs = 0, response = "BYEDPI".toByteArray())
        fakeSocks(32082, delayMs = 0, response = "REMOTE".toByteArray())
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnServices = "YouTube",
            remoteVpnAuto = true,
            remoteVpnPerConnection = true,
        )
        assertTrue(
            SmartProxy.start(
                context,
                settings,
                byedpiPort = 31082,
                remotePort = 32082,
                listenPort = 32083,
            ),
        )
        val client = Socket()
        client.connect(InetSocketAddress("127.0.0.1", 32083), 2_000)
        client.soTimeout = 6_000
        val input = DataInputStream(client.getInputStream())
        val output = DataOutputStream(client.getOutputStream())
        output.write(byteArrayOf(5, 1, 0))
        output.flush()
        input.readUnsignedByte()
        input.readUnsignedByte()
        output.write(byteArrayOf(5, 1, 0, 3, 11))
        output.write("youtube.com".toByteArray())
        output.write(byteArrayOf(0, 443.toByte()))
        output.flush()
        input.readUnsignedByte()
        input.readUnsignedByte()
        input.skipBytes(8)
        val result = ByteArray(6)
        input.readFully(result)
        assertEquals("BYEDPI", String(result))
        client.close()
    }

    @Test
    fun parsesSniAndHttpHost() {
        assertEquals(
            "www.youtube.com",
            SmartProxy.parseHttpHost(
                "GET / HTTP/1.1\r\nHost: www.youtube.com\r\n\r\n".toByteArray(),
            ),
        )

        val host = "youtube.com"
        val name = host.toByteArray()
        val listLength = name.size + 3
        val sniData = byteArrayOf(
            (listLength shr 8).toByte(), listLength.toByte(),
            0x00,
            (name.size shr 8).toByte(), name.size.toByte(),
        ) + name
        val extensions = byteArrayOf(
            0x00, 0x00,
            ((sniData.size shr 8) and 0xFF).toByte(), (sniData.size and 0xFF).toByte(),
        ) + sniData
        val body = byteArrayOf(
            0x03, 0x03,
        ) + ByteArray(32) + byteArrayOf(
            0x00,
            0x00, 0x02, 0x13, 0x01,
            0x01, 0x00,
            ((extensions.size shr 8) and 0xFF).toByte(), (extensions.size and 0xFF).toByte(),
        ) + extensions
        val handshake = byteArrayOf(
            0x01,
            ((body.size shr 16) and 0xFF).toByte(),
            ((body.size shr 8) and 0xFF).toByte(),
            (body.size and 0xFF).toByte(),
        ) + body
        val record = byteArrayOf(
            0x16, 0x03, 0x01,
            ((handshake.size shr 8) and 0xFF).toByte(), (handshake.size and 0xFF).toByte(),
        ) + handshake
        assertEquals(host, SmartProxy.parseSni(record))
    }

    @Test
    fun fallsBackToRemoteForIpTargetWhenHttpHostIsSelected() {
        fakeSocksReset(31086)
        fakeSocks(32086, delayMs = 0, response = "REMOTE".toByteArray())
        val settings = AppSettings(
            remoteVpnEnabled = true,
            remoteVpnServices = "YouTube",
            remoteVpnAuto = true,
            remoteVpnPerConnection = true,
        )
        assertTrue(
            SmartProxy.start(
                context,
                settings,
                byedpiPort = 31086,
                remotePort = 32086,
                listenPort = 32087,
            ),
        )
        val client = Socket()
        client.connect(InetSocketAddress("127.0.0.1", 32087), 2_000)
        client.soTimeout = 6_000
        val input = DataInputStream(client.getInputStream())
        val output = DataOutputStream(client.getOutputStream())
        output.write(byteArrayOf(5, 1, 0))
        output.flush()
        assertEquals(5, input.readUnsignedByte())
        assertEquals(0, input.readUnsignedByte())
        // SOCKS target — IP, как его отдаёт hev; домен достаём из Host.
        output.write(byteArrayOf(5, 1, 0, 1, 1, 2, 3, 4, 0, 80))
        output.flush()
        assertEquals(5, input.readUnsignedByte())
        assertEquals(0, input.readUnsignedByte())
        input.skipBytes(8)
        output.write("GET / HTTP/1.1\r\nHost: www.youtube.com\r\n\r\n".toByteArray())
        output.flush()
        val result = ByteArray(6)
        input.readFully(result)
        assertEquals("REMOTE", String(result))
        client.close()
    }

    private fun fakeSocksReset(port: Int) {
        val server = ServerSocket(port)
        sockets += server
        Thread({
            val socket = runCatching { server.accept() }.getOrNull() ?: return@Thread
            Thread({
                runCatching {
                    val input = DataInputStream(socket.getInputStream())
                    val output = DataOutputStream(socket.getOutputStream())
                    input.readUnsignedByte()
                    val methods = input.readUnsignedByte()
                    input.skipBytes(methods)
                    output.write(byteArrayOf(5, 0))
                    output.flush()
                    input.readUnsignedByte()
                    input.readUnsignedByte()
                    input.readUnsignedByte()
                    when (input.readUnsignedByte()) {
                        1 -> input.skipBytes(4)
                        3 -> input.skipBytes(input.readUnsignedByte())
                        4 -> input.skipBytes(16)
                    }
                    input.readUnsignedShort()
                    output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                    output.flush()
                    // RST, а не просто EOF: раньше это закрывало клиента без fallback.
                    socket.setSoLinger(true, 0)
                    socket.close()
                }.onFailure { runCatching { socket.close() } }
            }, "fake-socks-rst-$port").apply { isDaemon = true; start() }
        }, "fake-accept-rst-$port").apply { isDaemon = true; start() }
    }

    private fun fakeSocks(port: Int, delayMs: Long, response: ByteArray?) {
        val server = ServerSocket(port)
        sockets += server
        Thread({
            while (!stopped.get()) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                Thread({
                    runCatching {
                        val input = DataInputStream(socket.getInputStream())
                        val output = DataOutputStream(socket.getOutputStream())
                        input.readUnsignedByte()
                        val methods = input.readUnsignedByte()
                        input.skipBytes(methods)
                        output.write(byteArrayOf(5, 0))
                        output.flush()
                        input.readUnsignedByte()
                        input.readUnsignedByte()
                        input.readUnsignedByte()
                        when (input.readUnsignedByte()) {
                            1 -> input.skipBytes(4)
                            3 -> input.skipBytes(input.readUnsignedByte())
                            4 -> input.skipBytes(16)
                        }
                        input.readUnsignedShort()
                        output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                        output.flush()
                        Thread.sleep(delayMs)
                        if (response != null) {
                            output.write(response)
                            output.flush()
                        }
                    }.onFailure { runCatching { socket.close() } }
                }, "fake-socks-$port").apply { isDaemon = true; start() }
            }
        }, "fake-accept-$port").apply { isDaemon = true; start() }
    }
}
