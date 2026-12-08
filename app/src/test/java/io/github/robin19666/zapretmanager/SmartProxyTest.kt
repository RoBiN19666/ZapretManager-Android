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
    fun fallsBackToRemoteWhenByedpiAcceptsButStaysSilent() {
        fakeSocks(31080, delayMs = 5_000, response = null)
        fakeSocks(32080, delayMs = 0, response = "REMOTE".toByteArray())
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
