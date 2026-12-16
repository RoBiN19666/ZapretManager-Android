package io.github.robin19666.zapretmanager.remote

import android.content.Context
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.Ports
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/**
 * Пинг профиля.
 *
 * Для TCP-транспортов это проверка доступности server:port, как раньше.
 * Hysteria2 и QUIC работают поверх UDP, поэтому TCP-проба к ним неприменима.
 * Для них поднимается временный sing-box с этим outbound'ом и замеряется
 * реальный HTTPS-запрос через него к тому же адресу, что проверяет
 * балансировка, — проверяются и сервер, и авторизация, и выход в сеть.
 */
object RemoteVpnPing {
    private const val BINARY = "libsingbox.so"
    private const val PROCESS_START_TIMEOUT_MS = 8_000L
    private const val REQUEST_TIMEOUT_MS = 5_000
    private const val MAX_PARALLEL_PROCESSES = 2
    private val processSlots = Semaphore(MAX_PARALLEL_PROCESSES)

    fun tcp(profile: RemoteVpnProfile, timeoutMs: Int = 1_800): Long? {
        if (profile.usesQuic) return null
        val started = System.nanoTime()
        return runCatching {
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(
                    InetSocketAddress(SingBoxConfig.normalizeServerHost(profile.server), profile.port),
                    timeoutMs,
                )
            }
            (System.nanoTime() - started) / 1_000_000
        }.getOrNull()
    }

    /**
     * Задержка в мс или null. Для QUIC/Hysteria2 замер идёт через временный
     * sing-box; для TCP-профилей — прямым TCP-соединением, как раньше.
     */
    fun measure(context: Context, settings: AppSettings, profile: RemoteVpnProfile): Long? {
        if (!profile.supportedBySingBox) return null
        if (!profile.usesQuic) return tcp(profile)
        return tunnel(context, settings, profile)
    }

    private fun tunnel(
        context: Context,
        settings: AppSettings,
        profile: RemoteVpnProfile,
    ): Long? {
        val binary = File(context.applicationInfo.nativeLibraryDir, BINARY)
        if (!binary.isFile) return null
        if (!binary.canExecute()) runCatching { binary.setExecutable(true) }
        if (!binary.canExecute()) return null

        val host = SingBoxConfig.normalizeServerHost(profile.server)
        val resolved = if (SingBoxConfig.isNumericHost(host)) {
            emptyMap()
        } else {
            val ip = resolveIpv4(host) ?: return null
            mapOf(host to ip)
        }

        try {
            processSlots.acquire()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        }
        var process: Process? = null
        var reader: Thread? = null
        val dir = File(context.cacheDir, "vpn-ping").apply { mkdirs() }
        val configFile = File(dir, "ping-${UUID.randomUUID()}.json")
        return try {
            val port = Ports.freePort()
            val config = SingBoxConfig.buildPing(
                settings = settings,
                profiles = listOf(profile),
                ports = mapOf(profile.id to port),
                resolvedServers = resolved,
            ) ?: return null
            configFile.writeText(config)

            val builder = ProcessBuilder(binary.absolutePath, "run", "-c", configFile.absolutePath)
                .directory(context.filesDir)
                .redirectErrorStream(true)
            builder.environment()["TMPDIR"] = context.cacheDir.absolutePath
            val p = builder.start()
            process = p
            reader = Thread({
                runCatching { p.inputStream.bufferedReader().forEachLine { } }
            }, "zm-singbox-ping").apply {
                isDaemon = true
                start()
            }

            val deadline = System.currentTimeMillis() + PROCESS_START_TIMEOUT_MS
            while (System.currentTimeMillis() < deadline) {
                if (!p.isAlive) break
                if (Ports.isListening(port)) {
                    return probeThroughSocks(port)
                }
                Thread.sleep(50)
            }
            LogBus.w("VPN", "Пинг ${profile.name}: временный sing-box не открыл порт")
            null
        } catch (it: Throwable) {
            LogBus.w("VPN", "Пинг ${profile.name}: ${it.javaClass.simpleName}: ${it.message}")
            null
        } finally {
            process?.let { p ->
                runCatching { p.destroy() }
                runCatching { p.waitFor(300, TimeUnit.MILLISECONDS) }
                if (p.isAlive) runCatching { p.destroyForcibly() }
            }
            reader?.interrupt()
            runCatching { configFile.delete() }
            processSlots.release()
        }
    }

    private fun resolveIpv4(host: String): String? = runCatching {
        val addresses = InetAddress.getAllByName(host)
        (addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull())?.hostAddress
    }.getOrNull()

    /**
     * Замер HTTPS-запроса через локальный SOCKS временного sing-box. Проверка
     * совпадает с HEALTH_TEST_URL у балансировки, а не только с TCP-коннектом.
     */
    private fun probeThroughSocks(port: Int): Long? = runCatching {
        val connection = URL(SingBoxConfig.HEALTH_TEST_URL).openConnection(
            Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)),
        ) as HttpsURLConnection
        try {
            connection.connectTimeout = REQUEST_TIMEOUT_MS
            connection.readTimeout = REQUEST_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.requestMethod = "HEAD"
            connection.setRequestProperty("User-Agent", "ZapretManager-Android")
            val started = System.nanoTime()
            connection.responseCode
            (System.nanoTime() - started) / 1_000_000
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}
