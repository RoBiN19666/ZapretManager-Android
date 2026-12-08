package io.github.robin19666.zapretmanager.remote

import android.content.Context
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.Ports
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Процесс sing-box в режиме локального SOCKS-роутера.
 *
 * Бинарник лежит в nativeLibraryDir как libsingbox.so (Android распаковывает его
 * из APK). VPN не поднимается: sing-box слушает 127.0.0.1:2080, поэтому его можно
 * использовать из текущего VpnService/hev без второго VPN-интерфейса.
 */
object RemoteVpn {
    private const val BINARY = "libsingbox.so"
    private const val CONFIG_DIR = "remote-vpn"
    private var process: Process? = null
    private var logThread: Thread? = null

    fun available(context: Context): Boolean = binary(context)?.isFile == true

    fun startFromSettings(context: Context, settings: AppSettings): Boolean {
        if (!settings.remoteVpnEnabled) return false
        val profiles = RemoteVpnStore.profiles(settings.remoteVpnProfiles)
        if (profiles.isEmpty()) {
            LogBus.w("VPN", "Remote VPN включён, но профилей нет")
            return false
        }
        val config = SingBoxConfig.build(context, settings, profiles) ?: return false
        return start(context, config)
    }

    fun startRemoteOnly(context: Context, settings: AppSettings): Boolean {
        if (!settings.remoteVpnEnabled) return false
        val profiles = RemoteVpnStore.profiles(settings.remoteVpnProfiles)
        if (profiles.isEmpty()) return false
        val config = SingBoxConfig.buildRemoteOnly(context, settings, profiles) ?: return false
        return start(context, config)
    }

    fun start(context: Context, configJson: String): Boolean {
        stop()
        val binary = binary(context) ?: run {
            LogBus.w("VPN", "libsingbox.so нет для этой ABI")
            return false
        }
        val dir = File(context.filesDir, CONFIG_DIR).apply { mkdirs() }
        val config = File(dir, "config.json")
        runCatching { config.writeText(configJson) }.onFailure {
            LogBus.e("VPN", "Не удалось записать конфиг: ${it.message}")
            return false
        }
        return runCatching {
            val builder = ProcessBuilder(binary.absolutePath, "run", "-c", config.absolutePath)
                .directory(context.filesDir)
                .redirectErrorStream(true)
            builder.environment()["TMPDIR"] = context.cacheDir.absolutePath
            val p = builder.start()
            process = p
            logThread = Thread({
                runCatching {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        if (line.isNotBlank()) LogBus.d("VPN", line.take(300))
                    }
                }
            }, "zm-singbox-log").apply {
                isDaemon = true
                start()
            }
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline) {
                if (!p.isAlive) break
                if (Ports.isListening(SingBoxConfig.LISTEN_PORT)) {
                    LogBus.i("VPN", "sing-box слушает ${SingBoxConfig.LISTEN_PORT}")
                    return@runCatching true
                }
                Thread.sleep(150)
            }
            val reason = if (!p.isAlive) "процесс завершился" else "порт не открылся"
            LogBus.e("VPN", "sing-box не запустился: $reason")
            stop()
            false
        }.getOrElse {
            LogBus.e("VPN", "Ошибка запуска sing-box: ${it.message}")
            stop()
            false
        }
    }

    fun isRunning(): Boolean =
        process?.isAlive == true && Ports.isListening(SingBoxConfig.LISTEN_PORT)

    fun stop() {
        val p = process
        process = null
        if (p != null) {
            runCatching { p.destroy() }
            runCatching { p.waitFor(1, java.util.concurrent.TimeUnit.SECONDS) }
            if (p.isAlive) runCatching { p.destroyForcibly() }
        }
        logThread = null
    }

    /** Для экрана настроек: короткий статус без раскрытия секретов. */
    fun status(context: Context, settings: AppSettings): String = when {
        !available(context) -> "недоступен для этой ABI"
        !settings.remoteVpnEnabled -> "выключен"
        RemoteVpnStore.profiles(settings.remoteVpnProfiles).isEmpty() -> "нет профилей"
        isRunning() -> "работает, порт ${SingBoxConfig.LISTEN_PORT}"
        else -> "остановлен"
    }

    private fun binary(context: Context): File? {
        val file = File(context.applicationInfo.nativeLibraryDir, BINARY)
        if (!file.isFile) return null
        if (!file.canExecute()) file.setExecutable(true)
        return file.takeIf { it.canExecute() }
    }

    /** Проверка, что через порт действительно можно установить TCP-соединение. */
    fun probeLocalPort(): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(
                InetSocketAddress("127.0.0.1", SingBoxConfig.LISTEN_PORT),
                700,
            )
        }
        true
    }.getOrDefault(false)
}
