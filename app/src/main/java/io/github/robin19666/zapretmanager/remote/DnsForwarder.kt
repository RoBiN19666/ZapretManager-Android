package io.github.robin19666.zapretmanager.remote

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

/**
 * Маленький DNS-форвардер с failover для sing-box.
 *
 * В sing-box 1.14 нет автоматического перебора DNS-серверов: `dns.final`
 * выбирает один, а если он не ответил — запрос просто падает. Форвардер слушает
 * 127.0.0.1:<случайный порт> и по очереди пробует несколько upstream'ов
 * (по умолчанию из настройки «DNS для VPN», иначе из `vpnDns`).
 *
 * Это только UDP и только локальный адрес: системный DNS и трафик приложений
 * идут мимо, наружу форвардер не открыт.
 */
internal class DnsForwarder(private val upstreams: List<InetSocketAddress>) {
    private val socket = DatagramSocket(InetSocketAddress("127.0.0.1", 0))
    private var thread: Thread? = null

    val port: Int get() = socket.localPort

    fun start() {
        if (thread?.isAlive == true) return
        thread = Thread({ loop() }, "zm-dns-forwarder").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        runCatching { socket.close() }
        thread?.interrupt()
        thread = null
    }

    private fun loop() {
        val buffer = ByteArray(4_096)
        while (!socket.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: Exception) {
                break
            }
            if (packet.length < 12) continue
            val query = packet.data.copyOf(packet.length)
            val response = resolve(query) ?: servfail(query)
            runCatching {
                socket.send(DatagramPacket(response, response.size, packet.address, packet.port))
            }
        }
    }

    private fun resolve(query: ByteArray): ByteArray? {
        for (upstream in upstreams) {
            val client = runCatching {
                DatagramSocket().apply {
                    soTimeout = 1_500
                    connect(upstream)
                }
            }.getOrNull() ?: continue
            try {
                client.send(DatagramPacket(query, query.size))
                val response = DatagramPacket(ByteArray(4_096), 4_096)
                client.receive(response)
                val data = response.data.copyOf(response.length)
                if (matches(query, data)) return data
            } catch (_: Exception) {
                // Таймаут/битый ответ — пробуем следующий upstream.
            } finally {
                runCatching { client.close() }
            }
        }
        return null
    }

    private fun matches(query: ByteArray, response: ByteArray): Boolean =
        response.size >= 12 &&
            response[0] == query[0] &&
            response[1] == query[1] &&
            (response[2].toInt() and 0x80) != 0

    /** SERVFAIL, чтобы клиент не ждал свой таймаут, если все upstream'ы молчат. */
    private fun servfail(query: ByteArray): ByteArray {
        val response = query.copyOf()
        response[2] = (response[2].toInt() or 0x80).toByte()
        response[3] = ((response[3].toInt() and 0xF0) or 0x02).toByte()
        for (index in 6..11) response[index] = 0
        return response
    }

    companion object {
        /**
         * `remote` — отдельная настройка DNS для sing-box, `vpn` — системный
         * `vpnDns`. Пустой `remote` означает «взять из vpnDns».
         */
        fun upstreams(remote: String, vpn: String): List<InetSocketAddress> {
            val source = remote.ifBlank { vpn }
            val result = LinkedHashSet<InetSocketAddress>()
            source.split(',', ';', ' ', '\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { token -> parse(token)?.let { result += it } }
            if (result.isEmpty()) {
                result += InetSocketAddress("1.1.1.1", 53)
                result += InetSocketAddress("8.8.8.8", 53)
            }
            return result.toList()
        }

        private fun parse(token: String): InetSocketAddress? {
            val host: String
            val port: Int
            if (token.startsWith("[")) {
                val end = token.indexOf(']')
                if (end <= 0) return null
                host = token.substring(1, end)
                port = token.substring(end + 1).removePrefix(":").toIntOrNull() ?: 53
            } else if (token.count { it == ':' } > 1) {
                // IPv6-литерал без порта.
                host = token
                port = 53
            } else {
                val separator = token.lastIndexOf(':')
                if (separator > 0) {
                    host = token.substring(0, separator)
                    port = token.substring(separator + 1).toIntOrNull() ?: 53
                } else {
                    host = token
                    port = 53
                }
            }
            if (host.isBlank() || port !in 1..65535) return null
            val address = runCatching { InetSocketAddress(host, port) }.getOrNull() ?: return null
            return address.takeUnless { it.isUnresolved }
        }
    }
}
