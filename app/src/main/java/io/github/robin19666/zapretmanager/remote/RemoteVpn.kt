package io.github.robin19666.zapretmanager.remote

import android.content.Context
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.core.EngineMemory
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.Ports
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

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
    private const val REMOTE_PROBE_TARGET = "1.1.1.1:443"
    private const val RESOLVE_TIMEOUT_MS = 3_000L
    private var process: Process? = null
    private var logThread: Thread? = null
    @Volatile
    private var dnsForwarder: DnsForwarder? = null

    /** Фактический порт текущего sing-box. Меняется при каждом старте. */
    @Volatile
    var listenPort: Int = SingBoxConfig.LISTEN_PORT
        private set

    fun available(context: Context): Boolean =
        File(context.applicationInfo.nativeLibraryDir, BINARY).isFile

    fun startFromSettings(context: Context, settings: AppSettings): Boolean {
        if (!settings.remoteVpnEnabled) return false
        // Старый процесс/форвардер не должны пережить перезапуск.
        stop(context)
        val profiles = RemoteVpnStore.profiles(settings.remoteVpnProfiles)
        if (profiles.isEmpty()) {
            LogBus.w("VPN", "Remote VPN включён, но профилей нет")
            return false
        }
        if (profiles.none { it.supportedBySingBox }) {
            val message = "в подписке нет профилей, поддерживаемых sing-box (XHTTP/KCP не поддерживаются)"
            LogBus.e("VPN", message)
            saveError(context, message)
            return false
        }
        val resolved = resolveServers(profilesToResolve(settings, profiles, autoUsesAll = true))
        val dnsPort = startDnsForwarder(settings)

        // 1. Короткоживущий remote-only процесс: проверяем сервер в любом режиме,
        //    не оставляя в рабочем конфиге постоянный probe-listener.
        val probePort = Ports.freePort()
        // Проверяем именно активный профиль. urltest до первых проверок может
        // выбрать другой сервер, и старт падает при живом активном профиле.
        val probeSettings = settings.copy(remoteVpnBalance = false)
        val probeConfig = SingBoxConfig.buildRemoteOnly(
            context,
            probeSettings,
            profiles,
            listenPort = probePort,
            dnsPort = dnsPort,
            resolvedServers = resolved,
        ) ?: run {
            stop()
            return false
        }
        if (!start(context, probeConfig, listenPort = probePort, probeRemote = true)) {
            stop()
            return false
        }
        stopProcess()

        // 2. Рабочий конфиг — уже без probe-инбаунда.
        val port = Ports.freePort()
        val config = SingBoxConfig.build(
            context,
            settings,
            profiles,
            listenPort = port,
            dnsPort = dnsPort,
            resolvedServers = resolved,
        ) ?: run {
            stop()
            return false
        }
        val started = start(context, config, listenPort = port)
        if (!started) stop()
        return started
    }

    fun startRemoteOnly(context: Context, settings: AppSettings): Boolean {
        if (!settings.remoteVpnEnabled) return false
        stop(context)
        val profiles = RemoteVpnStore.profiles(settings.remoteVpnProfiles)
        if (profiles.isEmpty()) return false
        if (profiles.none { it.supportedBySingBox }) {
            val message = "в подписке нет профилей, поддерживаемых sing-box (XHTTP/KCP не поддерживаются)"
            LogBus.e("VPN", message)
            saveError(context, message)
            return false
        }
        val resolved = resolveServers(profilesToResolve(settings, profiles, autoUsesAll = false))
        val dnsPort = startDnsForwarder(settings)

        val probePort = Ports.freePort()
        val probeSettings = settings.copy(remoteVpnBalance = false)
        val probeConfig = SingBoxConfig.buildRemoteOnly(
            context,
            probeSettings,
            profiles,
            listenPort = probePort,
            dnsPort = dnsPort,
            resolvedServers = resolved,
        ) ?: run {
            stop()
            return false
        }
        if (!start(context, probeConfig, listenPort = probePort, probeRemote = true)) {
            stop()
            return false
        }
        stopProcess()

        val port = Ports.freePort()
        val config = SingBoxConfig.buildRemoteOnly(
            context,
            settings,
            profiles,
            listenPort = port,
            dnsPort = dnsPort,
            resolvedServers = resolved,
        ) ?: run {
            stop()
            return false
        }
        val started = start(context, config, listenPort = port)
        if (!started) stop()
        return started
    }

    /**
     * Поднимает локальный DNS-форвардер с failover. Возвращает его порт или 0,
     * если поднять не удалось — тогда конфиг использует прежний DoH через byedpi.
     */
    private fun startDnsForwarder(settings: AppSettings): Int {
        stopDnsForwarder()
        val upstreams = DnsForwarder.upstreams(settings.remoteVpnDns, settings.vpnDns)
        val forwarder = runCatching { DnsForwarder(upstreams).also { it.start() } }.getOrNull()
        if (forwarder == null) {
            LogBus.w("VPN", "DNS-форвардер не запустился — остаётся DoH через byedpi")
            return 0
        }
        dnsForwarder = forwarder
        LogBus.i(
            "VPN",
            "DNS-форвардер 127.0.0.1:${forwarder.port}, upstream'ы: " +
                upstreams.joinToString { it.address?.hostAddress ?: it.hostString },
        )
        return forwarder.port
    }

    private fun stopDnsForwarder() {
        dnsForwarder?.stop()
        dnsForwarder = null
    }

    /**
     * Какие профили действительно могут быть выбраны в текущем режиме.
     *
     * В AUTO и balance sing-box сам перебирает все outbound'ы, поэтому адреса
     * нужны всем. В обычном selector'е используется только активный профиль —
     * не тратим секунды на мёртвые серверы из подписки.
     */
    private fun profilesToResolve(
        settings: AppSettings,
        profiles: List<RemoteVpnProfile>,
        autoUsesAll: Boolean,
    ): List<RemoteVpnProfile> {
        val usable = profiles.filter { it.supportedBySingBox }
        if (usable.isEmpty()) return emptyList()
        val all = settings.remoteVpnBalance ||
            (autoUsesAll && settings.remoteVpnAuto && !settings.remoteVpnAllTraffic)
        if (all) return usable
        val active = usable.firstOrNull { it.id == settings.remoteVpnActiveId } ?: usable.first()
        return listOf(active)
    }

    /**
     * Заранее разрешает домены серверов через системный резолвер Android.
     *
     * sing-box запущен как обычный Go-бинарник (CGO выключен), поэтому на
     * Android его собственный резолвер не работает: /etc/resolv.conf недоступен,
     * и запрос уходит на 127.0.0.1/::1:53. Здесь используется netd, то есть тот
     * же путь, которым приложение качает подписку. В конфиг попадает IP, а
     * исходное имя остаётся в SNI (`server_name`), поэтому TLS/Reality не ломаются.
     */
    private fun resolveServers(profiles: List<RemoteVpnProfile>): Map<String, String> {
        val hosts = profiles
            .map { SingBoxConfig.normalizeServerHost(it.server) }
            .filter { it.isNotBlank() && !SingBoxConfig.isNumericHost(it) }
            .distinct()
        if (hosts.isEmpty()) return emptyMap()
        val resolved = java.util.concurrent.ConcurrentHashMap<String, String>()
        val workers = hosts.map { host ->
            Thread({
                runCatching {
                    val addresses = InetAddress.getAllByName(host)
                    val best = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
                    val address = best?.hostAddress.orEmpty()
                    if (address.isNotBlank()) resolved[host] = address
                }.onFailure { LogBus.w("VPN", "DNS $host: ${it.message}") }
            }, "zm-vpn-resolve").apply {
                isDaemon = true
                start()
            }
        }
        val deadline = System.currentTimeMillis() + RESOLVE_TIMEOUT_MS
        workers.forEach { worker ->
            val left = deadline - System.currentTimeMillis()
            if (left > 0) runCatching { worker.join(left) }
        }
        return resolved
    }

    fun start(
        context: Context,
        configJson: String,
        listenPort: Int = SingBoxConfig.LISTEN_PORT,
        probeRemote: Boolean = false,
        probeDns: Boolean = false,
    ): Boolean {
        stopProcess()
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
                            "TCP-проверка remote через $REMOTE_PROBE_TARGET не прошла" +
                                if (output.isNotBlank()) "\nsing-box:\n${output.toString().take(900)}" else "",
                        )
                        stopProcess()
                        return@runCatching false
                    }
                    if (probeDns && !probeUdpDns()) {
                        LogBus.e("VPN", "VPN поднялся, но DNS/UDP через него не проходит")
                        saveError(context, "DNS/UDP-проверка через VPN не прошла")
                        stopProcess()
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
            stopProcess()
            false
        }.getOrElse {
            LogBus.e("VPN", "Ошибка запуска sing-box: ${it.javaClass.simpleName}: ${it.message}")
            saveError(context, "${it.javaClass.simpleName}: ${it.message}")
            stopProcess()
            false
        }
    }

    fun isRunning(): Boolean =
        process?.isAlive == true && Ports.isListening(listenPort)

    /** Останавливает и sing-box, и DNS-форвардер (полная остановка VPN). */
    fun stop(context: Context? = null) {
        stopProcess()
        stopDnsForwarder()
        if (context != null) killOrphaned(context)
    }

    /**
     * PID всех процессов sing-box этого приложения.
     *
     * После убийства `:native` (OEM, OOM) дочерний sing-box может пережить
     * родителя и остаться на старом порту. Такой процесс не обслуживает VPN,
     * но диагностика видит «порт слушает» и путает картину. Перед новым
     * запуском (и при штатной остановке) убиваем всё, что не является текущим
     * процессом.
     */
    private fun singBoxPids(context: Context): List<Int> {
        val pids = mutableListOf<Int>()
        val entries = runCatching { File("/proc").listFiles() }.getOrNull() ?: return pids
        for (entry in entries) {
            val pid = entry.name.toIntOrNull() ?: continue
            if (pid == android.os.Process.myPid()) continue
            val cmdline = runCatching {
                File(entry, "cmdline")
                    .readBytes()
                    .toString(Charsets.UTF_8)
                    .replace('\u0000', ' ')
                    .trim()
            }.getOrNull() ?: continue
            if (cmdline.contains("libsingbox.so") && cmdline.contains(context.packageName)) {
                pids += pid
            }
        }
        return pids
    }

    private fun killOrphaned(context: Context) {
        for (pid in singBoxPids(context)) {
            runCatching { android.os.Process.killProcess(pid) }
                .onSuccess { LogBus.w("VPN", "Убит осиротевший sing-box pid=$pid") }
        }
    }

    /** Останавливает только процесс sing-box; форвардер переживает probe-фазу. */
    private fun stopProcess() {
        val p = process
        process = null
        if (p != null) {
            runCatching { p.destroy() }
            runCatching { p.waitFor(1, java.util.concurrent.TimeUnit.SECONDS) }
            if (p.isAlive) runCatching { p.destroyForcibly() }
        }
        logThread = null
    }

    private fun probeRemoteTargets(socksPort: Int = listenPort): Boolean {
        val targets = listOf(
            "1.1.1.1",
            "8.8.8.8",
            "9.9.9.9",
            "www.gstatic.com",
            "www.cloudflare.com",
            "example.com",
        )
        val success = AtomicBoolean(false)
        val finished = CountDownLatch(targets.size)
        targets.forEach { target ->
            Thread({
                try {
                    if (!success.get() && probeSocks(target, 443, socksPort)) {
                        success.set(true)
                    }
                } finally {
                    finished.countDown()
                }
            }, "zm-remote-probe").apply {
                isDaemon = true
                start()
            }
        }
        val deadline = System.currentTimeMillis() + 12_000
        while (System.currentTimeMillis() < deadline) {
            if (success.get()) return true
            if (finished.count == 0L) break
            Thread.sleep(50)
        }
        return success.get()
    }

    private fun profileSummary(settings: AppSettings): String {
        val profiles = RemoteVpnStore.profiles(settings.remoteVpnProfiles)
            .filter { it.supportedBySingBox }
        val active = profiles.firstOrNull { it.id == settings.remoteVpnActiveId }
            ?: profiles.firstOrNull()
            ?: return "активный профиль: нет"
        return buildString {
            append("профиль: ${active.name} | ${active.protocol}/")
            append(if (active.usesQuic) "quic" else active.transport)
            append(if (active.reality) "/reality" else if (active.tls) "/tls" else "/plain")
            append(" | ${active.server}:${active.port}")
            append(" | sni=${active.sni}")
            append(" | host=${SingBoxConfig.effectiveHost(active).ifBlank { "-" }}")
            append(" | path=${active.path.ifBlank { "/" }}")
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
        // SOCKS5 UDP header: RSV(2) | FRAG(0) | ATYP(1) | 1.1.1.1 | port 53.
        packet[0] = 0
        packet[1] = 0
        packet[2] = 0
        packet[3] = 1
        packet[4] = 1
        packet[5] = 1
        packet[6] = 1
        packet[7] = 1
        packet[8] = 0
        packet[9] = 53
        query.copyInto(packet, 10)
        val udp = DatagramSocket()
        udp.soTimeout = 4_000
        try {
            udp.send(DatagramPacket(packet, packet.size, InetSocketAddress(relayHost, relayPort)))
            val response = DatagramPacket(ByteArray(2_048), 2_048)
            udp.receive(response)
            val data = response.data
            response.length > 12 &&
                data[0] == 0x12.toByte() &&
                data[1] == 0x34.toByte() &&
                (data[2].toInt() and 0x80) != 0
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

    /** Последняя ошибка запуска sing-box для показа в UI и журнале. */
    fun lastError(context: Context): String = readError(context)

    fun diagnostics(context: Context, settings: AppSettings): String {
        listenPort = currentPort(context)
        val profiles = RemoteVpnStore.profiles(settings.remoteVpnProfiles)
        val binary = File(context.applicationInfo.nativeLibraryDir, BINARY)
        val report = StringBuilder()
        report.appendLine("Файл: ${binary.absolutePath}")
        report.appendLine("Существует: ${binary.isFile}, размер: ${binary.length()}")
        report.appendLine("Исполняемый: ${binary.canExecute()}")
        report.appendLine("Порт ${listenPort} (последний запуск): ${Ports.isListening(listenPort)}")
        val dpiWanted = EngineMemory.dpiWanted(context)
        val byedpiUp = Ports.isListening(1080)
        val singBox = singBoxPids(context)
        report.appendLine(
            "VPN-сервис: ${if (dpiWanted) "включён" else "выключен"} | byedpi 1080: $byedpiUp" +
                " | процессов sing-box: ${singBox.size}" +
                (if (singBox.isNotEmpty()) " (pid ${singBox.joinToString(",")})" else ""),
        )
        if (!dpiWanted && Ports.isListening(listenPort)) {
            report.appendLine("Внимание: порт $listenPort слушает старый sing-box, VPN выключен")
        }
        if (dpiWanted && !byedpiUp) {
            report.appendLine("Внимание: VPN включён, но byedpi не слушает — сервис :native упал")
        }
        report.appendLine(profileSummary(settings))
        val mode = when {
            settings.remoteVpnAllTraffic -> "весь трафик → VPN"
            settings.remoteVpnPerConnection -> "per-connection: byedpi → VPN"
            settings.remoteVpnAuto -> "AUTO: byedpi → VPN (на соединение)"
            else -> "split: выбранные сервисы/домены → VPN"
        }
        val selected = SingBoxConfig.selectedDomains(context, settings)
        report.appendLine("Режим: $mode")
        report.appendLine("Балансировка: ${if (settings.remoteVpnBalance) "включена" else "выключена"}")
        report.appendLine("Сервисы: ${settings.remoteVpnServices.ifBlank { "-" }}")
        report.appendLine("Свои домены: ${settings.remoteVpnDomains.ifBlank { "-" }}")
        report.appendLine("Доменов в правилах: ${selected.size}")
        if (!settings.remoteVpnAllTraffic && selected.isEmpty()) {
            report.appendLine("Внимание: не выбран ни один сервис/домен — VPN в split не используется")
        }
        if (settings.remoteVpnAuto && !settings.remoteVpnAllTraffic) {
            report.appendLine("AUTO пробует byedpi на каждом соединении; для гарантированного VPN выключи AUTO")
        }
        val active = profiles.filter { it.supportedBySingBox }
            .firstOrNull { it.id == settings.remoteVpnActiveId }
            ?: profiles.firstOrNull { it.supportedBySingBox }
        if (active != null) {
            val host = SingBoxConfig.normalizeServerHost(active.server)
            if (!SingBoxConfig.isNumericHost(host)) {
                val ip = resolveServers(listOf(active))[host]
                report.appendLine("DNS $host: ${ip ?: "не разрешается"}")
            }
            if (active.usesQuic) {
                report.appendLine(
                    "Сервер $host:${active.port}: UDP/QUIC (${active.protocol}), TCP-проба не показательна",
                )
            } else {
                report.appendLine("TCP до сервера $host:${active.port}: ${probeDirect(host, active.port)}")
            }
        }
        report.appendLine("TCP через byedpi 1080: ${probeSocks("www.gstatic.com", 443, 1080)}")
        if (!dpiWanted) {
            report.appendLine("(VPN выключен: проверки через $listenPort ожидаемо false)")
        }
        val lastError = readError(context)
        if (lastError.isNotBlank()) report.appendLine("Последняя ошибка: ${lastError.take(700)}")
        report.appendLine("TCP напрямую: ${probeDirect("1.1.1.1", 443)}")
        report.appendLine("TCP через $listenPort (по правилам): ${probeRemoteTargets()}")
        report.appendLine("DNS/UDP через $listenPort: ${probeUdpDns()}")
        if (!binary.isFile) return report.toString()
        report.appendLine("--- sing-box version ---")
        val version = runCommand(binary.absolutePath, "version")
        report.appendLine(version)
        if (version.contains("version unknown")) {
            report.appendLine("(собрано без -ldflags версии; смотрите Revision выше)")
        }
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
