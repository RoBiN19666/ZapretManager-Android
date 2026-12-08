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

    fun available(context: Context): Boolean =
        File(context.applicationInfo.nativeLibraryDir, BINARY).isFile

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
        val check = runCommand(binary.absolutePath, "check", "-c", config.absolutePath)
        if (!check.startsWith("exit=0")) {
            LogBus.e("VPN", "sing-box check не прошёл: ${check.take(900)}")
            return false
        }
        val portBusy = Ports.isListening(SingBoxConfig.LISTEN_PORT)
        if (portBusy) LogBus.w("VPN", "порт ${SingBoxConfig.LISTEN_PORT} уже занят до запуска")
        val output = StringBuilder()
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
                        if (line.isNotBlank()) {
                            if (output.length < 8_000) output.appendLine(line)
                            LogBus.d("VPN", line.take(300))
                        }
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
            val exit = runCatching { p.exitValue() }.getOrNull()
            val reason = if (!p.isAlive) "процесс завершился, exit=$exit" else "порт не открылся"
            LogBus.e("VPN", "sing-box не запустился: $reason")
            if (output.isNotBlank()) LogBus.e("VPN", "sing-box: ${output.toString().take(700)}")
            stop()
            false
        }.getOrElse {
            LogBus.e("VPN", "Ошибка запуска sing-box: ${it.javaClass.simpleName}: ${it.message}")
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

    /**
     * Диагностика для экрана: проверяет, что бинарник вообще запускается и что
     * сгенерированный конфиг проходит `sing-box check`. Секреты не печатаются.
     */
    fun diagnostics(context: Context, settings: AppSettings): String {
        val binary = File(context.applicationInfo.nativeLibraryDir, BINARY)
        val report = StringBuilder()
        report.appendLine("Файл: ${binary.absolutePath}")
        report.appendLine("Существует: ${binary.isFile}, размер: ${binary.length()}")
        report.appendLine("Исполняемый: ${binary.canExecute()}")
        report.appendLine("Порт ${SingBoxConfig.LISTEN_PORT}: ${Ports.isListening(SingBoxConfig.LISTEN_PORT)}")
        if (!binary.isFile) return report.toString()
        report.appendLine("--- sing-box version ---")
        report.appendLine(runCommand(binary.absolutePath, "version"))
        val profiles = RemoteVpnStore.profiles(settings.remoteVpnProfiles)
        if (profiles.isEmpty()) {
            report.appendLine("--- профилей нет ---")
            return report.toString()
        }
        val config = SingBoxConfig.buildRemoteOnly(context, settings, profiles)
        if (config == null) {
            report.appendLine("--- конфиг не собрался ---")
            return report.toString()
        }
        val file = File(context.cacheDir, "vpn-diagnostic.json")
        runCatching { file.writeText(config) }.onFailure {
            report.appendLine("Не записал diagnostic config: ${it.message}")
            return report.toString()
        }
        report.appendLine("--- sing-box check ---")
        report.appendLine(runCommand(binary.absolutePath, "check", "-c", file.absolutePath))
        runCatching { file.delete() }
        return report.toString()
    }

    private fun runCommand(vararg command: String): String = runCatching {
        val process = ProcessBuilder(*command)
            .redirectErrorStream(true)
            .start()
        val output = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { if (output.length < 4_000) output.appendLine(it) }
            }
        }.apply { isDaemon = true; start() }
        if (!process.waitFor(6, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return@runCatching "timeout"
        }
        reader.join(1_000)
        val code = process.exitValue()
        "exit=$code\n${output.toString().trim()}"
    }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }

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
        if (!file.canExecute()) {
            val changed = file.setExecutable(true)
            LogBus.w("VPN", "libsingbox.so не executable, setExecutable=$changed")
        }
        LogBus.i("VPN", "ядро: ${file.absolutePath}, ${file.length()} Б, exec=${file.canExecute()}")
        return file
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
