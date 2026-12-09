package io.github.robin19666.zapretmanager.remote

import java.net.InetSocketAddress
import java.net.Socket

/**
 * TCP-пинг профиля: проверяет, что server:port вообще принимает соединение.
 * Это не проверка авторизации/Reality — только доступность транспорта.
 */
object RemoteVpnPing {
    fun tcp(profile: RemoteVpnProfile, timeoutMs: Int = 1_800): Long? {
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
}
