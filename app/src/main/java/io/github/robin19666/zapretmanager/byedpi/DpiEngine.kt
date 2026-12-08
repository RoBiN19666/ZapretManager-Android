package io.github.robin19666.zapretmanager.byedpi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import androidx.core.content.ContextCompat
import io.github.robin19666.zapretmanager.core.EnginePhase
import io.github.robin19666.zapretmanager.core.EngineState
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.Ports
import io.github.robin19666.zapretmanager.core.TuningGuard
import io.github.robin19666.zapretmanager.core.ZmScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Управление ускорением соединения из UI-процесса: разрешение VPN, запуск сервиса,
 * приём состояния из процесса :native и сторожевой таймер старта.
 */
object DpiEngine {
    private const val LIVENESS_INTERVAL_MS = 10_000L

    /**
     * Пауза между сообщением STOPPED и новым стартом.
     *
     * Сервис `:native` намеренно завершает процесс через ~350 мс после отправки
     * STOPPED: byedpi нельзя запустить второй раз в том же процессе. Если
     * стартовать сразу по STOPPED, новый ACTION_START попадает в ещё живой
     * сервис, `startEngine()` видит старый worker и молча ничего не делает —
     * UI остаётся в STARTING, а через 35 секунд показывает ошибку. Поэтому
     * перед стартом ждём гарантированного завершения процесса.
     */
    const val RESTART_SETTLE_MS = 1_200L

    /** Повторный старт, если первый ACTION_START потерялся/пришёл в умирающий процесс. */
    private const val START_RETRY_MS = 5_000L
    private const val START_TIMEOUT_MS = 35_000L

    private lateinit var appContext: Context
    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()
    private var watchdog: Job? = null
    private var session: Long = 0L
    /** Перезапуски идут строго по очереди: иначе два stop/start могут обогнать друг друга. */
    private val restartLock = Mutex()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ByeDpiVpnService.ACTION_STATE) return
            val phase = runCatching {
                EnginePhase.valueOf(intent.getStringExtra(ByeDpiVpnService.EXTRA_PHASE) ?: "ERROR")
            }.getOrDefault(EnginePhase.ERROR)
            val message = intent.getStringExtra(ByeDpiVpnService.EXTRA_MESSAGE).orEmpty()
            val extra = intent.getStringExtra(ByeDpiVpnService.EXTRA_EXTRA).orEmpty()
            val incoming = intent.getLongExtra(ByeDpiVpnService.EXTRA_SESSION, 0L)
            // Сессия — монотонный идентификатор запуска. Если сервис перезапустился
            // сам (восстановление после kill), его сессия новее — принимаем и
            // запоминаем её, иначе UI остался бы в неведении о восстановлении.
            if (incoming > 0L) {
                if (incoming < session) return
                session = incoming
            }
            apply(phase, message, extra)
        }
    }

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        try {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(ByeDpiVpnService.ACTION_STATE),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } catch (t: Throwable) {
            LogBus.w("Ускорение", "Не удалось подписаться на состояние: ${t.message}")
        }
        // Если сервис уже работает (UI-процесс перезапускался) — узнаём его состояние.
        ByeDpiVpnService.requestState(appContext)
        startLiveness()
    }

    /**
     * Процесс `:native` может умереть молча (система, нехватка памяти): состояние
     * в UI-процессе останется RUNNING, хотя SOCKS-порт уже закрыт. Проверяем порт
     * и честно переводим движок в ERROR, чтобы переключатель не «врал».
     */
    private fun startLiveness() {
        ZmScope.launch {
            var misses = 0
            while (true) {
                val interval = if (::appContext.isInitialized &&
                    io.github.robin19666.zapretmanager.core.Power.isInteractive(appContext)
                ) {
                    LIVENESS_INTERVAL_MS
                } else {
                    60_000L
                }
                delay(interval)
                if (::appContext.isInitialized && applySchedule()) {
                    misses = 0
                    continue
                }
                if (_state.value.phase != EnginePhase.RUNNING || TuningGuard.active.value) {
                    misses = 0
                    continue
                }
                if (Ports.isListening(ByeDpiVpnService.SOCKS_PORT)) {
                    misses = 0
                    continue
                }
                if (++misses < 2) continue
                misses = 0
                LogBus.w("Ускорение", "SOCKS-порт ${ByeDpiVpnService.SOCKS_PORT} не отвечает")
                apply(
                    EnginePhase.ERROR,
                    "Движок остановился без сообщения (процесс :native завершился). Включите ускорение заново.",
                    "",
                )
            }
        }
    }

    private fun apply(phase: EnginePhase, message: String, extra: String) {
        val previous = _state.value
        // При перезапуске UI-процесса движок уже работает: берём сохранённое время
        // старта, иначе таймер начинал отсчёт заново при каждом открытии приложения.
        val stored = if (::appContext.isInitialized) {
            io.github.robin19666.zapretmanager.core.EngineMemory.startedAt(
                appContext,
                io.github.robin19666.zapretmanager.core.EngineMemory.KIND_DPI,
            )
        } else {
            0L
        }
        val since = when {
            previous.phase == phase -> previous.since
            stored in 1..System.currentTimeMillis() -> stored
            else -> System.currentTimeMillis()
        }
        _state.value = EngineState(phase, message, since, extra)
        if (previous.phase != phase) {
            when (phase) {
                EnginePhase.RUNNING -> {
                    watchdog?.cancel()
                    LogBus.i("Ускорение", message.ifBlank { "Туннель активен" })
                }
                EnginePhase.ERROR -> {
                    watchdog?.cancel()
                    LogBus.e("Ускорение", message.ifBlank { "Ошибка движка" })
                }
                EnginePhase.STOPPED -> watchdog?.cancel()
                else -> Unit
            }
        }
    }

    /**
     * Расписание: вне окна выключаем обход, при входе в окно — включаем обратно,
     * но только если его выключило именно расписание. Возвращает true, если
     * состояние изменилось и проверять живучесть в этот раз не нужно.
     */
    private fun applySchedule(): Boolean {
        val settings = io.github.robin19666.zapretmanager.core.Settings.current()
        if (!settings.scheduleEnabled) {
            io.github.robin19666.zapretmanager.core.EngineMemory.setSchedulePaused(appContext, false)
            return false
        }
        val active = io.github.robin19666.zapretmanager.core.Schedule.isActive(
            settings,
            io.github.robin19666.zapretmanager.core.Schedule.nowMinutes(),
        )
        val state = _state.value
        if (!active && state.running) {
            io.github.robin19666.zapretmanager.core.EngineMemory.setSchedulePaused(appContext, true)
            LogBus.i("Расписание", "Вне окна — выключаю обход")
            stop()
            return true
        }
        val pausedBySchedule = io.github.robin19666.zapretmanager.core.EngineMemory.schedulePaused(appContext)
        if (active && pausedBySchedule && state.phase == EnginePhase.STOPPED && prepareIntent(appContext) == null) {
            io.github.robin19666.zapretmanager.core.EngineMemory.setSchedulePaused(appContext, false)
            LogBus.i("Расписание", "Окно началось — включаю обход")
            startNow()
            return true
        }
        return false
    }

    /** Возвращает intent запроса VPN-разрешения либо null, если разрешение уже есть. */
    fun prepareIntent(context: Context): Intent? = VpnService.prepare(context)

    fun startNow() {
        if (!::appContext.isInitialized) return
        if (_state.value.running || _state.value.busy) return
        // UI могли закрыть, а сервис остался живым: тогда SOCKS-порт уже слушает,
        // и повторный старт byedpi только ломает рабочий туннель.
        if (Ports.isListening(ByeDpiVpnService.SOCKS_PORT)) {
            LogBus.i("Ускорение", "Движок уже работает — повторный запуск не нужен")
            ByeDpiVpnService.requestState(appContext)
            return
        }
        _state.value = EngineState(EnginePhase.STARTING, "Запуск…", System.currentTimeMillis())
        runCatching { logStart() }.onFailure { LogBus.w("Ускорение", "Не удалось прочитать стратегию: ${it.message}") }
        session = System.currentTimeMillis()
        // Watchdog ставим до запуска сервиса: если startForegroundService
        // выбросит исключение, состояние не должно остаться в STARTING навсегда.
        watchdog?.cancel()
        watchdog = ZmScope.scope.launch {
            var elapsed = 0L
            while (elapsed < START_TIMEOUT_MS) {
                delay(START_RETRY_MS)
                elapsed += START_RETRY_MS
                if (_state.value.phase != EnginePhase.STARTING) return@launch
                // Если сервис уже жив, повторный ACTION_START только попросит его
                // опубликовать состояние; если процесс успел умереть — поднимет новый.
                if (elapsed == START_RETRY_MS || elapsed == START_RETRY_MS * 3) {
                    LogBus.w("Ускорение", "Движок не ответил за ${elapsed / 1000} с — повторяю запуск")
                    runCatching { ByeDpiVpnService.start(appContext, session) }
                }
            }
            if (_state.value.phase == EnginePhase.STARTING) {
                apply(EnginePhase.ERROR, "Движок не ответил за ${START_TIMEOUT_MS / 1000} секунд", "")
            }
        }
        try {
            ByeDpiVpnService.start(appContext, session)
        } catch (t: Throwable) {
            watchdog?.cancel()
            watchdog = null
            LogBus.e("Ускорение", "Не удалось запустить foreground-сервис: ${t.message}")
            apply(
                EnginePhase.ERROR,
                "Не удалось запустить сервис: ${t.message ?: t.javaClass.simpleName}. " +
                    "Откройте приложение и повторите.",
                "",
            )
        }
    }

    private fun logStart() {
        val strategy = Strategies.resolve(appContext, io.github.robin19666.zapretmanager.core.Settings.current().strategyId)
        LogBus.i("Ускорение", "Запуск: «${strategy.title}»")
    }

    fun stop() {
        if (!::appContext.isInitialized) return
        when (_state.value.phase) {
            // Уже выключен/упал: не поднимаем сервис только ради ACTION_STOP.
            EnginePhase.STOPPED -> return
            EnginePhase.ERROR -> {
                watchdog?.cancel()
                watchdog = null
                apply(EnginePhase.STOPPED, "Ускорение соединения выключен", "")
                return
            }
            else -> Unit
        }
        _state.value = EngineState(EnginePhase.STOPPING, "Остановка…", System.currentTimeMillis())
        ByeDpiVpnService.stop(appContext, session)
        // Если сервис уже не отвечает (например, его процесс убит), не оставляем UI в «Остановка…».
        watchdog?.cancel()
        watchdog = ZmScope.scope.launch {
            delay(8_000)
            if (_state.value.phase == EnginePhase.STOPPING) {
                apply(EnginePhase.STOPPED, "Ускорение соединения выключен", "")
            }
        }
    }

    fun toggle() {
        when (_state.value.phase) {
            EnginePhase.RUNNING, EnginePhase.STARTING -> stop()
            // После ошибки процесс :native ещё завершается: обычный startNow()
            // мог потеряться. restart() выдерживает паузу и поднимает заново.
            EnginePhase.ERROR -> restart()
            else -> startNow()
        }
    }

    /**
     * Останавливает движок и дожидается, пока процесс `:native` действительно
     * завершится. Возвращает false, только если сервис так и не ответил.
     *
     * Вызывать вместо пары `stop(); awaitPhase(STOPPED)` в тесте стратегий,
     * автоподборе, стороже и наблюдателе сети: без паузы на завершение процесса
     * следующий `startNow()` попадает в умирающий сервис и теряется.
     */
    suspend fun stopAndWait(timeoutMs: Long = 12_000L): Boolean {
        if (!::appContext.isInitialized) return false
        val phase = _state.value.phase
        if (phase == EnginePhase.STOPPED || phase == EnginePhase.ERROR) {
            // Сервис мог только что отправить ERROR и ещё завершать процесс.
            delay(RESTART_SETTLE_MS)
            return true
        }
        stop()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline &&
            _state.value.phase != EnginePhase.STOPPED &&
            _state.value.phase != EnginePhase.ERROR
        ) {
            delay(100)
        }
        if (_state.value.phase != EnginePhase.STOPPED && _state.value.phase != EnginePhase.ERROR) {
            LogBus.w("Ускорение", "Сервис не подтвердил остановку за ${timeoutMs / 1000} с")
            return false
        }
        // STOPPED отправляется до killProcess(): даём процессу :native умереть,
        // иначе новый byedpi не сможет запуститься в том же процессе.
        delay(RESTART_SETTLE_MS)
        return true
    }

    /**
     * Перезапуск с текущими настройками (например, после смены стратегии).
     * Не выключает движок «насовсем»: ждёт остановки и поднимает туннель заново,
     * иначе пользователь остаётся без интернета до ручного включения.
     */
    fun restart() {
        if (!::appContext.isInitialized) return
        ZmScope.launch {
            restartLock.withLock {
                when (_state.value.phase) {
                    EnginePhase.STOPPED -> {
                        delay(RESTART_SETTLE_MS)
                        startNow()
                    }
                    EnginePhase.ERROR -> {
                        // После ошибки процесс тоже завершается с задержкой.
                        delay(RESTART_SETTLE_MS)
                        startNow()
                    }
                    else -> {
                        LogBus.i("Ускорение", "Перезапуск с новыми параметрами")
                        if (stopAndWait()) startNow()
                    }
                }
            }
        }
    }
}
