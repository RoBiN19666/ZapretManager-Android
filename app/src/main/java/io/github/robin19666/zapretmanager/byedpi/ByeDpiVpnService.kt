package io.github.robin19666.zapretmanager.byedpi

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.core.app.ServiceCompat
import io.github.robin19666.zapretmanager.R
import io.github.robin19666.zapretmanager.core.EngineMemory
import io.github.robin19666.zapretmanager.core.EnginePhase
import io.github.robin19666.zapretmanager.core.KeepAlive
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.Notifications
import io.github.robin19666.zapretmanager.core.Settings
import io.github.robin19666.zapretmanager.core.SplitMode
import io.github.robin19666.zapretmanager.remote.RemoteVpn
import io.github.robin19666.zapretmanager.remote.SingBoxConfig
import io.github.robin19666.zapretmanager.remote.SmartProxy
import java.io.FileDescriptor
import java.net.InetSocketAddress
import java.net.Socket

/**
 * VpnService-ускорение соединения: tun → hev-socks5-tunnel → byedpi (desync) → интернет.
 *
 * Живёт в отдельном процессе :native, потому что byedpi — это программа с
 * блокирующим main() и без корректного завершения. Остановка = завершение
 * процесса; UI-процесс при этом не страдает.
 */
class ByeDpiVpnService : VpnService() {

    companion object {
        const val ACTION_START = "io.github.robin19666.zapretmanager.byedpi.START"
        const val ACTION_STOP = "io.github.robin19666.zapretmanager.byedpi.STOP"
        const val ACTION_STATE = "io.github.robin19666.zapretmanager.byedpi.STATE"
        const val ACTION_QUERY = "io.github.robin19666.zapretmanager.byedpi.QUERY"
        const val EXTRA_PHASE = "phase"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_EXTRA = "extra"
        const val EXTRA_SESSION = "session"
        const val NOTIFICATION_ID = 4201
        const val SOCKS_HOST = "127.0.0.1"
        const val SOCKS_PORT = 1080
        private const val SOCKS_READY_TIMEOUT_MS = 12_000L

        fun start(context: Context, session: Long = 0L) {
            val intent = Intent(context, ByeDpiVpnService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_SESSION, session)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context, session: Long = 0L) {
            val intent = Intent(context, ByeDpiVpnService::class.java)
                .setAction(ACTION_STOP)
                .putExtra(EXTRA_SESSION, session)
            runCatching { context.startService(intent) }
        }

        /** Просит работающий сервис повторно опубликовать своё состояние. */
        fun requestState(context: Context) {
            runCatching {
                context.sendBroadcast(Intent(ACTION_QUERY).setPackage(context.packageName))
            }
        }

        fun broadcast(
            context: Context,
            phase: EnginePhase,
            message: String,
            extra: String = "",
            session: Long = 0L,
        ) {
            val intent = Intent(ACTION_STATE)
                .setPackage(context.packageName)
                .putExtra(EXTRA_PHASE, phase.name)
                .putExtra(EXTRA_MESSAGE, message)
                .putExtra(EXTRA_EXTRA, extra)
                .putExtra(EXTRA_SESSION, session)
            context.sendBroadcast(intent)
        }
    }

    private var tun: ParcelFileDescriptor? = null
    private var worker: Thread? = null
    @Volatile
    private var stopping = false
    @Volatile
    private var lastPhase = EnginePhase.STOPPED
    @Volatile
    private var lastMessage = "Ускорение соединения выключен"
    @Volatile
    private var lastExtra = ""
    private var queryReceiver: android.content.BroadcastReceiver? = null
    @Volatile
    private var session: Long = 0L

    override fun onCreate() {
        super.onCreate()
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == ACTION_QUERY) {
                    broadcast(this@ByeDpiVpnService, lastPhase, lastMessage, lastExtra, session)
                }
            }
        }
        queryReceiver = receiver
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                this, receiver, android.content.IntentFilter(ACTION_QUERY),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    private fun sendState(phase: EnginePhase, message: String, extra: String = "") {
        lastPhase = phase
        lastMessage = message
        lastExtra = extra
        broadcast(this, phase, message, extra, session)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getLongExtra(EXTRA_SESSION, 0L)?.let { if (it > 0L) session = it }
        when (intent?.action) {
            ACTION_START -> {
                // Явный запуск пользователем — счётчик автоперезапусков обнуляем.
                EngineMemory.resetRestarts(this, EngineMemory.KIND_DPI)
                // Открытие приложения после закрытия UI не должно поднимать движок
                // заново: повторный старт byedpi упирается в занятый SOCKS-порт и
                // ломает уже рабочий туннель. Если движок жив — только сообщаем
                // состояние новому UI-процессу.
                val alive = worker != null && Native.isByedpiRunning()
                if (alive) {
                    LogBus.d("Ускорение", "Повторный запуск не нужен — движок уже работает")
                    broadcast(this, lastPhase, lastMessage, lastExtra, session)
                } else {
                    startEngine()
                }
            }
            ACTION_STOP -> {
                stopEngine()
                return START_NOT_STICKY
            }
            else -> {
                // Система перезапустила сервис после убийства процесса (START_STICKY).
                if (tun == null && worker == null) {
                    if (restoreAfterKill()) startEngine() else stopSelf()
                }
            }
        }
        return if (stopping) START_NOT_STICKY else START_STICKY
    }

    /**
     * Восстанавливаем туннель, если движок должен работать, а процесс убили
     * (HyperOS/MIUI, Doze, нехватка памяти). Число попыток ограничено, чтобы
     * не уйти в бесконечный цикл при сломанной сети.
     */
    private fun restoreAfterKill(): Boolean {
        if (!EngineMemory.dpiWanted(this)) {
            LogBus.d("Ускорение", "Сервис перезапущен системой, но движок не нужен — останавливаюсь")
            return false
        }
        if (prepare(this) != null) {
            LogBus.w("Ускорение", "Нет VPN-разрешения — восстановить туннель нельзя")
            EngineMemory.setDpiWanted(this, false)
            return false
        }
        if (!EngineMemory.allowRestart(this, EngineMemory.KIND_DPI)) {
            EngineMemory.setDpiWanted(this, false)
            updateNotification(
                "Ускорение соединения остановлено",
                "Система несколько раз останавливала сервис. Откройте приложение и включите заново.",
            )
            return false
        }
        session = System.currentTimeMillis()
        LogBus.i("Ускорение", "Система остановила сервис — восстанавливаю туннель")
        return true
    }

    private fun startEngine() {
        if (worker != null) {
            LogBus.d("Ускорение", "Движок уже запускается/работает")
            return
        }
        stopping = false
        // Запоминаем намерение: если процесс убьют, сервис восстановит туннель.
        EngineMemory.setDpiWanted(this, true)
        KeepAlive.ensure(this)
        startForegroundSafely("Запуск ускорения соединения…")
        sendState(EnginePhase.STARTING, "Подготовка туннеля")

        worker = Thread({ runEngine() }, "zm-dpi-engine").apply { start() }
    }

    private fun runEngine() {
        // Процесс :native живёт отдельно от UI: его копия настроек могла устареть
        // (например, если сервис не был убит между применениями стратегий).
        Settings.reload(this)
        val settings = Settings.current()
        try {
            if (!Native.ensureLoaded()) {
                fail("Нативный движок недоступен: ${Native.unavailableReason() ?: "неизвестная ошибка"}")
                return
            }
            val strategy = Strategies.resolve(this, settings.strategyId)
            val globalTokens = Strategies.tokens(this, settings.strategyId, settings.customArgs) +
                io.github.robin19666.zapretmanager.core.Hosts.args(this)
            val perDomainTokens = if (settings.perDomainEnabled) {
                PerDomain.tokens(this, settings)
            } else {
                null
            }
            val tokens = perDomainTokens ?: globalTokens
            val argv = ArrayList<String>()
            argv += "ciadpi"
            argv += tokens
            // byedpi разбирает аргументы последовательно, поэтому принудительный
            // bind добавляем последним: даже вредная/ошибочная стратегия не
            // сможет открыть SOCKS на 0.0.0.0 или сменить порт.
            argv += "--ip"
            argv += SOCKS_HOST
            argv += "--port"
            argv += SOCKS_PORT.toString()
            val mode = if (perDomainTokens != null) {
                "разные стратегии по сервисам"
            } else {
                strategy.title
            }
            LogBus.i("Ускорение", "Стратегия: $mode → ${argv.joinToString(" ")}")

            // Разрешение проверяем сразу, но tun поднимаем только после того,
            // как byedpi/sing-box готовы. Иначе все приложения на время их
            // старта остаются без интернета: маршрут в tun уже есть, а hev
            // ещё не читает пакеты.
            if (VpnService.prepare(this) != null) {
                fail("Android не выдал VPN-разрешение")
                return
            }

            val result = Native.startByedpi(argv.toTypedArray())
            if (result != 0) {
                fail("byedpi не запустился (код $result): ${Native.lastError()}")
                return
            }
            if (!awaitSocks()) {
                fail("byedpi не открыл SOCKS5-порт $SOCKS_PORT за ${SOCKS_READY_TIMEOUT_MS / 1000} с: ${Native.lastError()}")
                return
            }

            var remoteStarted = false
            var smartStarted = false
            if (settings.remoteVpnEnabled) {
                if (SmartProxy.usesRouter(settings)) {
                    remoteStarted = RemoteVpn.startRemoteOnly(this, settings)
                    if (remoteStarted) {
                        smartStarted = SmartProxy.start(
                            this,
                            settings,
                            remotePort = RemoteVpn.listenPort,
                        )
                        if (!smartStarted) {
                            LogBus.w("VPN", "роутер отказоустойчивости не стартовал — возвращаю обычный режим")
                            RemoteVpn.stop(this)
                            remoteStarted = RemoteVpn.startFromSettings(this, settings)
                        }
                    }
                } else {
                    remoteStarted = RemoteVpn.startFromSettings(this, settings)
                }
                if (!remoteStarted) {
                    // Не откатываемся молча на byedpi: пользователь включил VPN и
                    // ожидает, что трафик не пойдёт напрямую. Лучше честно не
                    // поднять туннель, чем показать «работает» без VPN.
                    LogBus.e("VPN", RemoteVpn.diagnostics(this, settings).take(1_500))
                    val reason = RemoteVpn.lastError(this)
                        .lineSequence()
                        .map { it.replace(Regex("\u001B\\[[0-9;]*m"), "").trim() }
                        .firstOrNull { it.isNotBlank() }
                        ?.take(240)
                    fail(
                        if (reason.isNullOrBlank()) {
                            "Свой VPN не запустился. Туннель не поднят, чтобы трафик не пошёл мимо VPN."
                        } else {
                            "Свой VPN не запустился: $reason. " +
                                "Туннель не поднят, чтобы трафик не пошёл мимо VPN."
                        },
                    )
                    return
                }
            }
            val tunnelPort = when {
                smartStarted -> SmartProxy.PORT
                remoteStarted -> RemoteVpn.listenPort
                else -> SOCKS_PORT
            }
            val yaml = buildString {
                appendLine("tunnel:")
                appendLine("  mtu: 8500")
                appendLine("misc:")
                appendLine("  task-stack-size: 81920")
                appendLine("socks5:")
                appendLine("  address: $SOCKS_HOST")
                appendLine("  port: $tunnelPort")
                appendLine("  udp: udp")
            }
            val descriptor = establishTunnel(settings) ?: run {
                fail("Android не выдал VPN-разрешение")
                return
            }
            tun = descriptor
            val tunnelResult = Native.startTunnel(yaml, descriptor.fd)
            if (tunnelResult != 0) {
                fail("tun2socks не запустился (код $tunnelResult): ${Native.lastError()}")
                return
            }

            updateNotification("Ускорение соединения активен", strategy.title)
            EngineMemory.setStartedAt(this, EngineMemory.KIND_DPI, System.currentTimeMillis())
        sendState(EnginePhase.RUNNING, "Ускорение соединения активен", strategy.title)
            Notifications.cancelAlert(this)
            LogBus.i("Ускорение", "Туннель поднят, стратегия «${strategy.title}»")

            // Контроль живости: если byedpi внезапно завершился — сообщаем наверх.
            while (!stopping) {
                Thread.sleep(1500)
                if (!Native.isByedpiRunning()) {
                    if (!stopping) fail("byedpi завершился: ${Native.lastError()}")
                    break
                }
                if (smartStarted && !SmartProxy.isRunning()) {
                    if (!stopping) fail("роутер отказоустойчивости завершился")
                    break
                }
                if (remoteStarted && !RemoteVpn.isRunning()) {
                    if (!stopping) fail("remote VPN завершился")
                    break
                }
                if (!Native.tunnelRunning()) {
                    if (!stopping) fail("tun2socks завершился: ${Native.lastError()}")
                    break
                }
            }
        } catch (t: Throwable) {
            if (!stopping) fail(t.message ?: t.javaClass.simpleName)
        }
    }

    private fun establishTunnel(settings: io.github.robin19666.zapretmanager.core.AppSettings): ParcelFileDescriptor? {
        val remoteFull = settings.remoteVpnEnabled && settings.remoteVpnAllTraffic
        val allowIpv6 = settings.vpnIpv6 || remoteFull
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .addAddress("10.10.10.10", 32)
            .addRoute("0.0.0.0", 0)
        // В full-VPN IPv6 нельзя оставлять без маршрута: иначе при сети с IPv6
        // трафик может уйти мимо туннеля. Пусть он лучше идёт в туннель и
        // упадёт там, если сервер IPv6 не поддерживает.
        if (allowIpv6) {
            runCatching {
                builder.addAddress("fd00::1", 128)
                builder.addRoute("::", 0)
            }
        }
        settings.vpnDns.split(',', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { dns -> runCatching { builder.addDnsServer(dns) } }

        when (settings.splitMode) {
            SplitMode.ALL -> builder.addDisallowedApplication(packageName)
            SplitMode.EXCLUDE -> {
                settings.splitApps.forEach { pkg -> runCatching { builder.addDisallowedApplication(pkg) } }
                runCatching { builder.addDisallowedApplication(packageName) }
            }
            SplitMode.INCLUDE -> {
                // Собственный пакет нельзя заворачивать в tun: сокеты byedpi
                // пойдут в hev и обратно в byedpi — получится петля.
                val allowed = settings.splitApps - packageName
                if (allowed.isEmpty()) {
                    // Пустой белый список не должен оставить пользователя без интернета:
                    // ведём себя как в режиме «все приложения».
                    LogBus.w("Ускорение", "Белый список пуст — туннель для всех приложений")
                    runCatching { builder.addDisallowedApplication(packageName) }
                } else {
                    allowed.forEach { pkg ->
                        runCatching { builder.addAllowedApplication(pkg) }
                    }
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        builder.setConfigureIntent(Notifications.contentIntent(this))
        return builder.establish()
    }

    private fun awaitSocks(): Boolean {
        val deadline = System.currentTimeMillis() + SOCKS_READY_TIMEOUT_MS
        var badSince = 0L
        while (System.currentTimeMillis() < deadline) {
            if (stopping) return false
            if (!Native.isByedpiRunning()) return false
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(SOCKS_HOST, SOCKS_PORT), 250)
                }
            } catch (_: Exception) {
                Thread.sleep(120)
                continue
            }
            if (Native.isByedpiListeningOnLoopback(SOCKS_PORT)) return true
            // Сокет уже слушает, но server_fd мог ещё не успеть заполниться
            // (byedpi вызывает listen() до start_event_loop()). Несколько
            // повторов переживают эту гонку; чужой listener остаётся ошибкой.
            val now = System.currentTimeMillis()
            if (badSince == 0L) {
                badSince = now
            } else if (now - badSince >= 1_500) {
                throw IllegalStateException(
                    "Порт $SOCKS_PORT занят или byedpi слушает не только localhost",
                )
            }
            Thread.sleep(120)
        }
        return false
    }

    private fun fail(message: String) {
        LogBus.e("Ускорение", message)
        stopping = true
        updateNotification("Ускорение соединения остановлен", message)
        sendState(EnginePhase.ERROR, message)
        cleanup()
        scheduleExit()
    }

    private fun stopEngine() {
        if (stopping) return
        stopping = true
        sendState(EnginePhase.STOPPING, "Остановка ускорения")
        LogBus.i("Ускорение", "Остановка туннеля")
        // Остановка движка может занять время: byedpi выходит из main() по shutdown().
        // Делаем это в отдельном потоке и в любом случае завершаем процесс :native.
        Thread({
            cleanup()
            EngineMemory.clearStartedAt(this, EngineMemory.KIND_DPI)
        sendState(EnginePhase.STOPPED, "Ускорение соединения выключен")
            scheduleExit()
        }, "zm-dpi-stop").start()
        Handler(Looper.getMainLooper()).postDelayed({
            LogBus.w("Ускорение", "Остановка не подтвердилась за 3 с — завершаю процесс принудительно")
            Process.killProcess(Process.myPid())
        }, 3000)
    }

    private fun cleanup() {
        // Остановка штатная (пользователь или ошибка): восстанавливать нечего.
        EngineMemory.setDpiWanted(this, false)
        KeepAlive.ensure(this)
        runCatching { SmartProxy.stop() }
        runCatching { RemoteVpn.stop(this) }
        runCatching { Native.stopTunnel() }
        runCatching { Native.stopByedpi() }
        runCatching { tun?.close() }
        tun = null
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
    }

    /** Процесс :native после остановки byedpi переиспользовать нельзя — выходим целиком. */
    private fun scheduleExit() {
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching { stopSelf() }
            Process.killProcess(Process.myPid())
        }, 350)
    }

    /**
     * Свайп задачи на ColorOS/realme UI может убить и :native. Короткий
     * будильник поднимет сервис, если движок всё ещё нужен.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!stopping) KeepAlive.scheduleSoon(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onRevoke() {
        LogBus.w("Ускорение", "Система отозвала VPN-разрешение")
        stopEngine()
        super.onRevoke()
    }

    override fun onDestroy() {
        val wasStopping = stopping
        stopping = true
        runCatching { queryReceiver?.let { unregisterReceiver(it) } }
        queryReceiver = null
        // Здесь нельзя ждать потоки: сервис уничтожается, процесс всё равно завершится.
        runCatching { tun?.close() }
        tun = null
        if (!wasStopping) {
            KeepAlive.scheduleSoon(this)
            // Штатный cleanup() не вызывался: система/OEM убивает сервис. Дочерние
            // процессы (byedpi, sing-box, hev) могут пережить родителя, поэтому
            // добиваем их в фоне; при следующем старте их всё равно подчистит
            // RemoteVpn.stop(context).
            val app = applicationContext
            Thread({
                runCatching { SmartProxy.stop() }
                runCatching { RemoteVpn.stop(app) }
                runCatching { Native.stopTunnel() }
                runCatching { Native.stopByedpi() }
            }, "zm-native-cleanup").start()
        }
        super.onDestroy()
    }

    private fun startForegroundSafely(text: String) {
        val notification = Notifications.serviceNotification(
            this,
            Notifications.CH_TUNNEL,
            "Ускорение соединения",
            text,
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            LogBus.e("Ускорение", "Не удалось показать уведомление сервиса: ${t.message}")
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun updateNotification(title: String, text: String) {
        if (!Notifications.canPost(this)) return
        runCatching {
            val notification = Notifications.serviceNotification(this, Notifications.CH_TUNNEL, title, text)
            androidx.core.app.NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        }
    }
}
