package io.github.robin19666.zapretmanager.remote

import android.content.Context
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.core.LogBus
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

/**
 * Локальный SOCKS5-роутер для режима «на каждое соединение».
 *
 * hev подключается к 127.0.0.1:2081. Для выбранных сервисов роутер сначала
 * открывает соединение через byedpi (1080). Если byedpi принимает CONNECT, но не
 * отдаёт ни байта за [FALLBACK_MS], соединение переоткрывается через sing-box
 * (2080). UDP идёт в remote для выбранных сервисов и в byedpi для остального.
 *
 * Это не магическая проверка «сайт открылся»: детектор ловит именно молчащий
 * транспорт (типичный TSPU-блок), а не TLS-алерт, который уже успел прийти.
 */
object SmartProxy {
    const val PORT = 2081
    private const val DEFAULT_BYEDPI_PORT = 1080
    private const val DEFAULT_REMOTE_PORT = SingBoxConfig.LISTEN_PORT
    private const val FALLBACK_MS = 1_200L
    private const val FAIL_CACHE_MS = 10 * 60 * 1000L
    private const val MAX_BUFFER = 32 * 1024

    private enum class Mode { AUTO, STATIC, ALL }
    private enum class Route { BYEDPI, REMOTE, AUTO }

    private data class Target(val host: String, val port: Int)
    private data class UdpTarget(val host: String, val port: Int, val data: ByteArray)

    private data class Config(val mode: Mode, val suffixes: List<String>) {
        fun selected(host: String): Boolean {
            val lower = host.lowercase()
            return suffixes.any { lower == it || lower.endsWith(".$it") }
        }

        fun tcpRoute(host: String): Route = when {
            mode == Mode.ALL -> Route.REMOTE
            selected(host) -> if (mode == Mode.AUTO) Route.AUTO else Route.REMOTE
            else -> Route.BYEDPI
        }

        fun udpRemote(host: String, port: Int): Boolean = when {
            port == 53 -> false
            mode == Mode.ALL -> true
            selected(host) -> true
            else -> false
        }

        companion object {
            fun from(context: Context, settings: AppSettings): Config {
                val domains = SingBoxConfig.selectedDomains(context, settings)
                val mode = when {
                    settings.remoteVpnAllTraffic -> Mode.ALL
                    settings.remoteVpnPerConnection -> Mode.AUTO
                    settings.remoteVpnAuto -> Mode.AUTO
                    else -> Mode.STATIC
                }
                return Config(mode, domains)
            }
        }
    }

    @Volatile private var running = false
    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var config = Config(Mode.STATIC, emptyList())
    private val failedUntil = ConcurrentHashMap<String, Long>()
    private var byedpiPort = DEFAULT_BYEDPI_PORT
    private var remotePort = DEFAULT_REMOTE_PORT

    fun start(
        context: Context,
        settings: AppSettings,
        byedpiPort: Int = DEFAULT_BYEDPI_PORT,
        remotePort: Int = DEFAULT_REMOTE_PORT,
        listenPort: Int = PORT,
    ): Boolean {
        stop()
        this.byedpiPort = byedpiPort
        this.remotePort = remotePort
        config = Config.from(context, settings)
        return runCatching {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("127.0.0.1", listenPort))
            server = socket
            running = true
            acceptThread = Thread({ acceptLoop(socket) }, "zm-smart-proxy").apply {
                isDaemon = true
                start()
            }
            LogBus.i("VPN", "per-connection роутер слушает $PORT")
            true
        }.getOrElse {
            LogBus.e("VPN", "per-connection роутер не запустился: ${it.message}")
            stop()
            false
        }
    }

    fun isRunning(): Boolean = running && server?.isClosed == false

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
        acceptThread = null
        failedUntil.clear()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running) {
            val client = runCatching { socket.accept() }.getOrNull() ?: break
            Thread({ runCatching { handle(client) }.onFailure { closeQuietly(client) } }, "zm-proxy-client")
                .apply { isDaemon = true }
                .start()
        }
    }

    private fun handle(client: Socket) {
        client.tcpNoDelay = true
        client.soTimeout = 10_000
        val input = DataInputStream(client.getInputStream())
        val output = DataOutputStream(client.getOutputStream())
        if (!clientHandshake(input, output)) return closeQuietly(client)
        val request = readRequest(input) ?: run {
            reply(output, 7)
            return closeQuietly(client)
        }
        val (cmd, target) = request
        when (cmd) {
            1 -> handleConnect(client, output, target)
            3 -> handleUdp(client, input, output)
            else -> {
                reply(output, 7)
                closeQuietly(client)
            }
        }
    }

    private fun handleConnect(client: Socket, output: DataOutputStream, target: Target) {
        val host = target.host.lowercase()
        when (config.tcpRoute(target.host)) {
            Route.REMOTE -> openAndRelay(client, output, remotePort, target)
            Route.BYEDPI -> openAndRelay(client, output, byedpiPort, target)
            Route.AUTO -> {
                if ((failedUntil[host] ?: 0L) > System.currentTimeMillis()) {
                    openAndRelay(client, output, remotePort, target)
                    return
                }
                val fast = connectUpstream(byedpiPort, target)
                if (fast == null) {
                    failedUntil[host] = System.currentTimeMillis() + FAIL_CACHE_MS
                    openAndRelay(client, output, remotePort, target)
                } else {
                    reply(output, 0)
                    autoRelay(client, fast, target)
                }
            }
        }
    }

    private fun openAndRelay(client: Socket, output: DataOutputStream, port: Int, target: Target) {
        val upstream = connectUpstream(port, target)
        if (upstream == null) {
            reply(output, 5)
            closeQuietly(client)
        } else {
            reply(output, 0)
            relay(client, upstream)
        }
    }

    // ---- SOCKS5 -------------------------------------------------------------

    private fun clientHandshake(input: DataInputStream, output: DataOutputStream): Boolean {
        if (input.readUnsignedByte() != 5) return false
        val count = input.readUnsignedByte()
        var noAuth = false
        repeat(count) { if (input.readUnsignedByte() == 0) noAuth = true }
        if (!noAuth) {
            output.write(byteArrayOf(5, 0xFF.toByte()))
            output.flush()
            return false
        }
        output.write(byteArrayOf(5, 0))
        output.flush()
        return true
    }

    private fun readRequest(input: DataInputStream): Pair<Int, Target>? {
        if (input.readUnsignedByte() != 5) return null
        val cmd = input.readUnsignedByte()
        input.readUnsignedByte()
        val target = readTarget(input) ?: return null
        return cmd to target
    }

    private fun readTarget(input: DataInputStream): Target? {
        return when (val type = input.readUnsignedByte()) {
            1 -> {
                val address = ByteArray(4)
                input.readFully(address)
                Target(InetAddress.getByAddress(address).hostAddress.orEmpty(), input.readUnsignedShort())
            }
            3 -> {
                val length = input.readUnsignedByte()
                val address = ByteArray(length)
                input.readFully(address)
                Target(String(address, Charsets.UTF_8), input.readUnsignedShort())
            }
            4 -> {
                val address = ByteArray(16)
                input.readFully(address)
                Target(InetAddress.getByAddress(address).hostAddress.orEmpty(), input.readUnsignedShort())
            }
            else -> {
                LogBus.w("VPN", "SOCKS5: неизвестный ATYP $type")
                null
            }
        }
    }

    private fun reply(output: DataOutputStream, code: Int, port: Int = 0) {
        output.write(byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0))
        output.write((port ushr 8) and 0xFF)
        output.write(port and 0xFF)
        output.flush()
    }

    private fun replyUdp(output: DataOutputStream, port: Int) {
        output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1))
        output.write((port ushr 8) and 0xFF)
        output.write(port and 0xFF)
        output.flush()
    }

    private fun connectUpstream(port: Int, target: Target): Socket? {
        val socket = Socket()
        return runCatching {
            socket.connect(InetSocketAddress("127.0.0.1", port), 1_500)
            socket.soTimeout = 3_000
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            output.write(byteArrayOf(5, 1, 0))
            output.flush()
            if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != 0) {
                socket.close()
                return null
            }
            output.write(byteArrayOf(5, 1, 0, 3, target.host.length.toByte()))
            output.write(target.host.toByteArray(Charsets.UTF_8))
            output.write((target.port ushr 8) and 0xFF)
            output.write(target.port and 0xFF)
            output.flush()
            if (input.readUnsignedByte() != 5) {
                socket.close()
                return null
            }
            if (input.readUnsignedByte() != 0) {
                socket.close()
                return null
            }
            input.readUnsignedByte()
            when (input.readUnsignedByte()) {
                1 -> input.skipBytes(4)
                3 -> input.skipBytes(input.readUnsignedByte())
                4 -> input.skipBytes(16)
                else -> {
                    socket.close()
                    return null
                }
            }
            input.readUnsignedShort()
            socket.soTimeout = 0
            socket
        }.getOrElse {
            closeQuietly(socket)
            null
        }
    }

    private fun relay(client: Socket, upstream: Socket, first: ByteArray? = null) {
        if (first != null && first.isNotEmpty()) {
            runCatching { client.getOutputStream().write(first) }
        }
        Thread({ copy(client, upstream) }, "zm-proxy-up").apply { isDaemon = true; start() }
        Thread({ copy(upstream, client) }, "zm-proxy-down").apply { isDaemon = true; start() }
    }

    private fun copy(from: Socket, to: Socket) {
        val buffer = ByteArray(16 * 1024)
        try {
            val input = from.getInputStream()
            val output = to.getOutputStream()
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (_: IOException) {
        } finally {
            closeQuietly(from)
            closeQuietly(to)
        }
    }

    // ---- per-connection AUTO ------------------------------------------------

    private fun autoRelay(client: Socket, fast: Socket, target: Target) {
        try {
            fast.soTimeout = FALLBACK_MS.toInt()
            client.soTimeout = 30
            val pending = ByteArrayOutputStream()
            var first: ByteArray? = null
            var commitFast = false
            val deadline = System.currentTimeMillis() + FALLBACK_MS
            val buffer = ByteArray(16 * 1024)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val read = client.getInputStream().read(buffer)
                    if (read < 0) {
                        closeQuietly(fast)
                        closeQuietly(client)
                        return
                    }
                    if (read > 0) {
                        pending.write(buffer, 0, read)
                        if (pending.size() >= MAX_BUFFER) {
                            commitFast = true
                            break
                        }
                    }
                } catch (_: SocketTimeoutException) {
                }
                try {
                    val read = fast.getInputStream().read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        first = buffer.copyOf(read)
                        break
                    }
                } catch (_: SocketTimeoutException) {
                }
                Thread.sleep(8)
            }
            fast.soTimeout = 0
            client.soTimeout = 0
            if (first != null || commitFast) {
                failedUntil.remove(target.host.lowercase())
                if (pending.size() > 0) fast.getOutputStream().write(pending.toByteArray())
                relay(client, fast, first)
            } else {
                closeQuietly(fast)
                failedUntil[target.host.lowercase()] = System.currentTimeMillis() + FAIL_CACHE_MS
                val remote = connectUpstream(remotePort, target)
                if (remote == null) {
                    closeQuietly(client)
                } else {
                    if (pending.size() > 0) remote.getOutputStream().write(pending.toByteArray())
                    relay(client, remote)
                }
            }
        } catch (_: Exception) {
            closeQuietly(fast)
            closeQuietly(client)
        }
    }

    // ---- UDP ----------------------------------------------------------------

    private fun handleUdp(client: Socket, input: DataInputStream, output: DataOutputStream) {
        val udp = DatagramSocket(InetSocketAddress("127.0.0.1", 0))
        udp.soTimeout = 500
        replyUdp(output, udp.localPort)
        var clientAddress: InetSocketAddress? = null
        val relays = HashMap<Int, UdpRelay>()
        val buffer = ByteArray(65_535)
        try {
            while (running && !client.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    udp.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                clientAddress = InetSocketAddress(packet.address, packet.port)
                val target = parseUdp(packet.data, packet.length) ?: continue
                val remote = config.udpRemote(target.host, target.port)
                val port = if (remote) remotePort else byedpiPort
                val relay = relays[port] ?: runCatching {
                    UdpRelay(port, udp) { clientAddress }
                }.getOrNull()?.also { relays[port] = it } ?: continue
                relay.send(target)
            }
        } finally {
            relays.values.forEach { it.close() }
            runCatching { udp.close() }
            closeQuietly(client)
        }
    }

    private fun parseUdp(data: ByteArray, length: Int): UdpTarget? {
        if (length < 4) return null
        if (data[0].toInt() != 0 || data[1].toInt() != 0 || data[2].toInt() != 0) return null
        var index = 3
        val host = when (data[index++].toInt() and 0xFF) {
            1 -> {
                if (index + 4 > length) return null
                val address = data.copyOfRange(index, index + 4)
                index += 4
                InetAddress.getByAddress(address).hostAddress.orEmpty()
            }
            3 -> {
                if (index >= length) return null
                val size = data[index++].toInt() and 0xFF
                if (index + size > length) return null
                val address = String(data, index, size, Charsets.UTF_8)
                index += size
                address
            }
            4 -> {
                if (index + 16 > length) return null
                val address = data.copyOfRange(index, index + 16)
                index += 16
                InetAddress.getByAddress(address).hostAddress.orEmpty()
            }
            else -> return null
        }
        if (index + 2 > length) return null
        val port = ((data[index].toInt() and 0xFF) shl 8) or (data[index + 1].toInt() and 0xFF)
        index += 2
        return UdpTarget(host, port, data.copyOfRange(index, length))
    }

    private fun encodeUdp(host: String, port: Int, payload: ByteArray): ByteArray {
        val name = host.toByteArray(Charsets.UTF_8)
        val out = ByteArray(4 + 1 + name.size + 2 + payload.size)
        out[0] = 0
        out[1] = 0
        out[2] = 0
        out[3] = 3
        out[4] = name.size.toByte()
        name.copyInto(out, 5)
        val offset = 5 + name.size
        out[offset] = ((port ushr 8) and 0xFF).toByte()
        out[offset + 1] = (port and 0xFF).toByte()
        payload.copyInto(out, offset + 2)
        return out
    }

    private class UdpRelay(
        private val upstreamPort: Int,
        private val clientUdp: DatagramSocket,
        private val clientAddress: () -> InetSocketAddress?,
    ) {
        private val control = Socket()
        private val socket = DatagramSocket()
        private val relay: InetSocketAddress

        init {
            control.connect(InetSocketAddress("127.0.0.1", upstreamPort), 1_500)
            control.soTimeout = 2_000
            val input = DataInputStream(control.getInputStream())
            val output = DataOutputStream(control.getOutputStream())
            output.write(byteArrayOf(5, 1, 0))
            output.flush()
            input.readUnsignedByte()
            input.readUnsignedByte()
            output.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0))
            output.flush()
            input.readUnsignedByte()
            if (input.readUnsignedByte() != 0) error("UDP ASSOCIATE rejected")
            input.readUnsignedByte()
            val host = when (input.readUnsignedByte()) {
                1 -> {
                    val address = ByteArray(4)
                    input.readFully(address)
                    InetAddress.getByAddress(address).hostAddress.orEmpty()
                }
                3 -> {
                    val length = input.readUnsignedByte()
                    val address = ByteArray(length)
                    input.readFully(address)
                    String(address, Charsets.UTF_8)
                }
                4 -> {
                    val address = ByteArray(16)
                    input.readFully(address)
                    InetAddress.getByAddress(address).hostAddress.orEmpty()
                }
                else -> error("bad UDP relay address")
            }
            val port = input.readUnsignedShort()
            relay = InetSocketAddress(
                if (host == "0.0.0.0" || host == "::" || host.isBlank()) "127.0.0.1" else host,
                port,
            )
            control.soTimeout = 0
            Thread({ receiveLoop() }, "zm-udp-$upstreamPort").apply { isDaemon = true; start() }
        }

        fun send(target: UdpTarget) {
            val packet = encodeUdp(target.host, target.port, target.data)
            socket.send(DatagramPacket(packet, packet.size, relay))
        }

        private fun receiveLoop() {
            val buffer = ByteArray(65_535)
            try {
                while (running) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val target = parseUdpStatic(packet.data, packet.length) ?: continue
                    val address = clientAddress() ?: continue
                    val response = encodeUdp(target.host, target.port, target.data)
                    clientUdp.send(DatagramPacket(response, response.size, address))
                }
            } catch (_: Exception) {
            }
        }

        fun close() {
            runCatching { control.close() }
            runCatching { socket.close() }
        }
    }

    private fun parseUdpStatic(data: ByteArray, length: Int): UdpTarget? {
        if (length < 4) return null
        var index = 3
        val host = when (data[index++].toInt() and 0xFF) {
            1 -> {
                if (index + 4 > length) return null
                val address = data.copyOfRange(index, index + 4)
                index += 4
                InetAddress.getByAddress(address).hostAddress.orEmpty()
            }
            3 -> {
                if (index >= length) return null
                val size = data[index++].toInt() and 0xFF
                if (index + size > length) return null
                val address = String(data, index, size, Charsets.UTF_8)
                index += size
                address
            }
            4 -> {
                if (index + 16 > length) return null
                val address = data.copyOfRange(index, index + 16)
                index += 16
                InetAddress.getByAddress(address).hostAddress.orEmpty()
            }
            else -> return null
        }
        if (index + 2 > length) return null
        val port = ((data[index].toInt() and 0xFF) shl 8) or (data[index + 1].toInt() and 0xFF)
        index += 2
        return UdpTarget(host, port, data.copyOfRange(index, length))
    }

    private fun closeQuietly(socket: Socket?) {
        runCatching { socket?.close() }
    }
}
