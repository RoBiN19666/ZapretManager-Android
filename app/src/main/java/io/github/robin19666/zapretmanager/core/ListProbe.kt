package io.github.robin19666.zapretmanager.core

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Проверка нескольких доменов из списка через текущий туннель.
 *
 * Проверяем TCP 443 и TLS-рукопожатие, а не HTTP-код: у произвольных сайтов
 * часто бывают 403, редиректы и CDN-заглушки, которые не означают блокировку.
 * TLS с правильным SNI — более честный признак, что DPI пропускает домен.
 */
object ListProbe {
    private const val DEFAULT_LIMIT = 6
    private const val TIMEOUT_MS = 5_000

    suspend fun check(
        context: Context,
        listId: String,
        socksPort: Int?,
        limit: Int = DEFAULT_LIMIT,
    ): List<SiteCheck> = withContext(Dispatchers.IO) {
        val hosts = SiteLists.load(context, listId)
            .map { it.removePrefix("*.").trim() }
            .filter { it.isNotBlank() && it.contains('.') }
            .distinct()
            .take(limit.coerceIn(1, 12))
        if (hosts.isEmpty()) return@withContext emptyList()
        val proxy = if (socksPort != null && socksPort > 0) {
            Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
        } else {
            Proxy.NO_PROXY
        }
        coroutineScope {
            hosts.map { host ->
                async { probe(host, proxy) }
            }.awaitAll()
        }
    }

    private fun probe(host: String, proxy: Proxy): SiteCheck {
        val started = System.currentTimeMillis()
        var socket: Socket? = null
        var ssl: SSLSocket? = null
        return try {
            socket = Socket(proxy)
            val address = if (proxy == Proxy.NO_PROXY) {
                InetSocketAddress(host, 443)
            } else {
                InetSocketAddress.createUnresolved(host, 443)
            }
            try {
                socket.connect(address, TIMEOUT_MS)
            } catch (_: IllegalArgumentException) {
                // Некоторые реализации не принимают unresolved-адрес в SOCKS.
                runCatching { socket.close() }
                socket = Socket(proxy)
                socket.connect(InetSocketAddress(host, 443), TIMEOUT_MS)
            }
            socket.soTimeout = TIMEOUT_MS
            ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, host, 443, true) as SSLSocket
            ssl.soTimeout = TIMEOUT_MS
            ssl.startHandshake()
            SiteCheck(
                name = host,
                host = host,
                ok = true,
                millis = System.currentTimeMillis() - started,
                detail = "TLS OK",
            )
        } catch (t: Throwable) {
            SiteCheck(
                name = host,
                host = host,
                ok = false,
                millis = System.currentTimeMillis() - started,
                detail = t.message?.take(60) ?: t.javaClass.simpleName,
            )
        } finally {
            runCatching { ssl?.close() }
            runCatching { socket?.close() }
        }
    }
}
