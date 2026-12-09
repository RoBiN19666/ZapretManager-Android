package io.github.robin19666.zapretmanager.remote

import android.content.Context
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.Ports
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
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
    private const val REMOTE_PROBE_TARGET = "www.gstatic.com:443"
    private var process: Process? = null
    private var logThread: Thread? = null

    /** Фактический порт текущего sing-box. Меняется при каждом старте. */
    @Volatile
    var listenPort: Int = SingBoxConfig.LISTEN_PORT
        private set

    fun available(context: Context): Boolean =
        File(context.applicationInfo.nativeLibraryDir, BINARY).isFile

    fun startFromSettings(context: Context, settings: AppSettings): Boolean {
        if (!settings.remoteVpnEnabled) return false
        val profiles = RemoteVpnStore.profiles(settings.remoteVpnProfiles)
        if (profiles.isEmpty()) {
            LogBus.w("VPN", "Remote VPN включён, но профилей нет")
            return false
        }
        val port = Ports.freePort()
        val config = SingBoxConfig.build(context, settings, profiles, listenPort = port) ?: return false
        return start(
            context,
            config,
            listenPort = port,
            // DNS/UDP не должен валить весь VPN: DNS маршрутизируется через byedpi.
            // Проверяем только TCP-путь до remote.
            probeRemote = settings.remoteVpnAllTraffic,
        )
    }

    fun startRemoteOnly(context: Context, settings: AppSettings): Boolean {
        if (!settings.remoteVpnEnabled) return false
        val profiles = RemoteVpnStore.profiles(settings.remoteVpnProfiles)
        if (profiles.isEmpty()) return false
        val port = Ports.freePort()
        val config = SingBoxConfig.buildRemoteOnly(context, settings, profiles, listenPort = port) ?: return false
        return start(context, config, listenPort = port, probeRemote = true)
    }

    fun start(
        context: Context,
        configJson: String,
        listenPort: Int = SingBoxConfig.LISTEN_PORT,
        probeRemote: Boolean = false,
        probeDns: Boolean = false,
    ): Boolean {
        stop()
        this.listenPort = listenPort
        savePort(context, listenPort)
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
            saveError(context, "check: ${check.take(900)}")
            return false
        }
        val portBusy = Ports.isListening(listenPort)
        if (portBusy) LogBus.w("VPN", "порт ${listenPort} уже занят до запуска")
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
                if (Ports.isListening(listenPort)) {
                    LogBus.i("VPN", "sing-box слушает ${listenPort}")
                    if (probeRemote && !probeRemoteTargets()) {
                        LogBus.e("VPN", "VPN поднялся, но ни один тестовый TCP-хост через него не проходит")
                        saveError(
                            context,
                            "TCP-проверка через $REMOTE_PROBE_TARGET не прошла" +
                                if (output.isNotBlank()) "\nsing-box:\n${output.toString().take(900)}" else "",
                        )
                        stop()
                        return@runCatching false
                    }
                    if (probeDns && !probeUdpDns()) {
                        LogBus.e("VPN", "VPN поднялся, но DNS/UDP через него не проходит")
                        saveError(context, "DNS/UDP-проверка через VPN не прошла")
                        stop()
                        return@runCatching false
                    }
                    saveError(context, "")
                    return@runCatching true
                }
                Thread.sleep(150)
            }
            val exit = runCatching { p.exitValue() }.getOrNull()
            val reason = if (!p.isAlive) "процесс завершился, exit=$exit" else "порт не открылся"
            LogBus.e("VPN", "sing-box не запустился: $reason")
            if (output.isNotBlank()) LogBus.e("VPN", "sing-box: ${output.toString().take(700)}")
            saveError(
                context,
                "$reason" + if (output.isNotBlank()) "\n${output.toString().take(900)}" else "",
            )
            stop()
            false
        }.getOrElse {
            LogBus.e("VPN", "Ошибка запуска sing-box: ${it.javaClass.simpleName}: ${it.message}")
            saveError(context, "${it.javaClass.simpleName}: ${it.message}")
            stop()
            false
        }
    }

    fun isRunning(): Boolean =
        process?.isAlive == true && Ports.isListening(listenPort)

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
    private fun probeRemoteTargets(): Boolean =
        listOf(
            "www.gstatic.com",
            "www.cloudflare.com",
            "example.com",
            "1.1.1.1",
        ).any { probeSocks(it, 443) }

    private fun profileSummary(settings: AppSettings): String {
        val profiles = RemoteVpnStore.profiles(settings.remoteVpnProfiles)
            .filter { it.supportedBySingBox }
        val active = profiles.firstOrNull { it.id == settings.remoteVpnActiveId }
            ?: profiles.firstOrNull()
            ?: return "активный профиль: нет"
        return buildString {
            append("профиль: ${active.name} | ${active.protocol}/${active.transport}")
            append(if (active.reality) "/reality" else if (active.tls) "/tls" else "/plain")
            append(" | ${active.server}:${active.port}")
            append(" | sni=${active.sni}")
            if (active.alpn.isNotEmpty()) append(" | alpn=${active.alpn.joinToString(",")}")
            if (active.flow.isNotBlank()) append(" | flow=${active.flow}")
            append(" | uuid=${active.uuid.isNotBlank()} pass=${active.password.length}")
            if (active.obfs.isNotBlank()) append(" | obfs=${active.obfs}")
        }
    }

    private fun probeDirect(host: String, port: Int): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(host, port), 2_000) }
        true
    }.getOrDefault(false)

    private fun probeSocks(host: String, port: Int, socksPort: Int = listenPort): Boolean {
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", socksPort), 2_000)
                socket.soTimeout = 4_000
                val input = DataInputStream(socket.getInputStream())
                val output = DataOutputStream(socket.getOutputStream())
                output.write(byteArrayOf(5, 1, 0))
                output.flush()
                if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != 0) return false
                val name = host.toByteArray(Charsets.UTF_8)
                output.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()))
                output.write(name)
                output.write((port ushr 8) and 0xFF)
                output.write(port and 0xFF)
                output.flush()
                if (input.readUnsignedByte() != 5) return false
                input.readUnsignedByte() == 0
            }
        }.getOrDefault(false)
    }

    private fun probeUdpDns(): Boolean = runCatching {
        val control = Socket()
        control.connect(InetSocketAddress("127.0.0.1", listenPort), 2_000)
        control.soTimeout = 4_000
        val input = DataInputStream(control.getInputStream())
        val output = DataOutputStream(control.getOutputStream())
        output.write(byteArrayOf(5, 1, 0))
        output.flush()
        if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != 0) return false
        output.write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0))
        output.flush()
        if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != 0) return false
        input.readUnsignedByte()
        val host = when (input.readUnsignedByte()) {
            1 -> {
                val bytes = ByteArray(4)
                input.readFully(bytes)
                InetAddress.getByAddress(bytes).hostAddress.orEmpty()
            }
            3 -> {
                val bytes = ByteArray(input.readUnsignedByte())
                input.readFully(bytes)
                String(bytes, Charsets.UTF_8)
            }
            4 -> {
                val bytes = ByteArray(16)
                input.readFully(bytes)
                InetAddress.getByAddress(bytes).hostAddress.orEmpty()
            }
            else -> return false
        }
        val relayPort = input.readUnsignedShort()
        val relayHost = if (host == "0.0.0.0" || host == "::" || host.isBlank()) "127.0.0.1" else host
        val query = byteArrayOf(
            0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x07, 'e'.code.toByte(), 'x'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte(),
            'p'.code.toByte(), 'l'.code.toByte(), 'e'.code.toByte(),
            0x03, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(), 0x00,
            0x00, 0x01, 0x00, 0x01,
        )
        val packet = ByteArray(10 + query.size)
        packet[3] = 1
        packet[4] = 1
        packet[5] = 1
        packet[6] = 1
        packet[8] = 0
        packet[9] = 53
        query.copyInto(packet, 10)
        val udp = DatagramSocket()
        udp.soTimeout = 4_000
        try {
            udp.send(DatagramPacket(packet, packet.size, InetSocketAddress(relayHost, relayPort)))
            val response = DatagramPacket(ByteArray(2_048), 2_048)
            udp.receive(response)
            response.length > 12
        } finally {
            runCatching { udp.close() }
            runCatching { control.close() }
        }
    }.getOrDefault(false)

    fun currentPort(context: Context): Int = runCatching {
        File(File(context.filesDir, CONFIG_DIR), "port.txt").readText().trim().toInt()
    }.getOrDefault(SingBoxConfig.LISTEN_PORT)

    private fun savePort(context: Context, port: Int) {
        runCatching {
            val dir = File(context.filesDir, CONFIG_DIR).apply { mkdirs() }
            File(dir, "port.txt").writeText(port.toString())
        }
    }

    private fun saveError(context: Context, message: String) {
        runCatching {
            val dir = File(context.filesDir, CONFIG_DIR).apply { mkdirs() }
            File(dir, "last-error.txt").writeText(message.take(2_000))
        }
    }

    private fun readError(context: Context): String =
        runCatching {
            File(File(context.filesDir, CONFIG_DIR), "last-error.txt")
                .takeIf { it.isFile }
                ?.readText()
                .orEmpty()
        }.getOrDefault("")

    fun diagnostics(context: Context, settings: AppSettings): String {
        listenPort = currentPort(context)
        val binary = File(context.applicationInfo.nativeLibraryDir, BINARY)
        val report = StringBuilder()
        report.appendLine("Файл: ${binary.absolutePath}")
        report.appendLine("Существует: ${binary.isFile}, размер: ${binary.length()}")
        report.appendLine("Исполняемый: ${binary.canExecute()}")
        report.appendLine("Порт ${listenPort}: ${Ports.isListening(listenPort)}")
        report.appendLine(profileSummary(settings))
        report.appendLine("TCP через byedpi 1080: ${probeSocks("www.gstatic.com", 443, 1080)}")
        val lastError = readError(context)
        if (lastError.isNotBlank()) report.appendLine("Последняя ошибка: ${lastError.take(700)}")
        report.appendLine("TCP напрямую: ${probeDirect("1.1.1.1", 443)}")
        report.appendLine("TCP через $listenPort: ${probeRemoteTargets()}")
        report.appendLine("DNS/UDP через $listenPort: ${probeUdpDns()}")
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
        isRunning() -> "работает, порт ${listenPort}"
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
                InetSocketAddress("127.0.0.1", listenPort),
                700,
            )
        }
        true
    }.getOrDefault(false)
}
