package io.github.robin19666.zapretmanager.byedpi

import android.content.Context
import io.github.robin19666.zapretmanager.core.EnginePhase
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.NetCheck
import io.github.robin19666.zapretmanager.core.NetworkInfo
import io.github.robin19666.zapretmanager.core.NetworkProfiles
import io.github.robin19666.zapretmanager.core.NetworkSnapshot
import io.github.robin19666.zapretmanager.core.Settings
import io.github.robin19666.zapretmanager.core.SiteCheck
import io.github.robin19666.zapretmanager.core.TuningGuard
import io.github.robin19666.zapretmanager.core.TuningJournal
import io.github.robin19666.zapretmanager.core.ZmScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

data class StrategyTestResult(
    val strategyId: String,
    val title: String,
    /**
     * Аргументы byedpi. Нужны, чтобы включить результат прогона, даже если сама
     * стратегия уже пропала из списка (обновился апстрим, удалена своя конфигурация).
     */
    val args: String = "",
    val passed: Int,
    val total: Int,
    val averageMs: Long,
    val note: String = "",
    /** Детали проверок нужны только «живому» прогону и на диск не пишутся. */
    val checks: List<SiteCheck> = emptyList(),
) {
    val score: Float get() = if (total == 0) 0f else passed.toFloat() / total
    val summary: String get() = "$passed/$total" + if (averageMs > 0) " · ${averageMs} мс" else ""
}

/** Порядок результатов прогона: больше пройденных сервисов, затем меньше задержка. */
internal val TEST_RESULT_ORDER: Comparator<StrategyTestResult> =
    compareByDescending<StrategyTestResult> { it.score }
        .thenBy { if (it.averageMs <= 0) Long.MAX_VALUE else it.averageMs }

/** Что удалось применить по нажатию на результат прогона. */
enum class StrategyApply {
    /** Выбрана сама стратегия: она всё ещё есть в списке. */
    STRATEGY,

    /** Стратегия пропала — движок получил её аргументы как «свои параметры». */
    ARGS,

    /** Ни стратегии, ни аргументов не осталось. */
    MISSING,
}

data class StrategyTestState(
    val running: Boolean = false,
    val current: Int = 0,
    val total: Int = 0,
    val currentTitle: String = "",
    val results: List<StrategyTestResult> = emptyList(),
    val message: String = "",
    val finished: Boolean = false,
    /** Время сохранения результатов; 0 — результатов нет. */
    val savedAt: Long = 0L,
    /** Сеть, к которой относятся результаты, — тот же ключ, что у профилей сети. */
    val networkKey: String = "",
    /** Подпись сети для экрана. */
    val networkLabel: String = "",
    /** Результаты подняты с диска после прерванного прогона. */
    val interrupted: Boolean = false,
) {
    val progress: Float get() = if (total == 0) 0f else current.toFloat() / total
    val best: StrategyTestResult? get() = results
        .filter { it.total > 0 && it.passed > 0 }
        .sortedWith(TEST_RESULT_ORDER)
        .firstOrNull()
}

/**
 * Перебор стратегий «на живом туннеле»: для каждой стратегии поднимается
 * VpnService-движок, проверяются сервисы через SOCKS-порт byedpi, результат
 * сохраняется. Так же, как «Тест стратегий» в десктопной версии.
 *
 * Требует уже выданного VPN-разрешения: запускать из UI после VpnService.prepare().
 */
object StrategyTester {
    private val _state = MutableStateFlow(StrategyTestState())
    val state: StateFlow<StrategyTestState> = _state.asStateFlow()
    private var job: Job? = null
    private val cancelled = AtomicBoolean(false)
    private var originalStrategyId: String = "general"
    private var originalCustomArgs: String = ""
    private var originalPerDomainEnabled: Boolean = false
    private var runSnapshot: NetworkSnapshot = NetworkSnapshot.NONE
    /** Движок был включён до теста — после прогона возвращаем его в работу. */
    private var restoreEngine: Boolean = false

    /**
     * Поднимает результаты последнего прогона для текущей сети. Вызывается при
     * старте приложения в основном процессе: без этого после перезапуска список
     * результатов и кнопка «Лучшую» оставались пустыми.
     */
    fun restore(context: Context) {
        if (_state.value.running) return
        loadNetwork(context, NetworkInfo.current(context).matchKey)
    }

    /**
     * Переключает экран на результаты текущей сети. Вызывается наблюдателем
     * сети: у каждой сети свой последний прогон, как и свой профиль настроек.
     */
    fun syncNetwork(context: Context) {
        if (_state.value.running) return
        val key = NetworkInfo.current(context).matchKey
        if (key == _state.value.networkKey) return
        loadNetwork(context, key)
    }

    private fun loadNetwork(context: Context, matchKey: String) {
        val run = RunHistory.testRun(context, matchKey)
        _state.value = if (run == null) {
            StrategyTestState(networkKey = matchKey)
        } else {
            StrategyTestState(
                results = run.results,
                finished = true,
                savedAt = run.savedAt,
                networkKey = run.matchKey,
                networkLabel = run.label,
                interrupted = !run.complete,
            )
        }
    }

    fun start(context: Context, strategies: List<Strategy>) {
        if (_state.value.running) return
        if (strategies.isEmpty()) return
        if (!TuningGuard.tryAcquire()) {
            _state.value = _state.value.copy(message = "Сначала завершите автоподбор параметров")
            return
        }
        val settings = Settings.current()
        originalStrategyId = settings.strategyId
        originalCustomArgs = settings.customArgs
        originalPerDomainEnabled = settings.perDomainEnabled
        restoreEngine = DpiEngine.state.value.running || DpiEngine.state.value.busy
        runSnapshot = NetworkInfo.current(context)
        // Страховка на случай, если процесс убьют посреди перебора: значения
        // вернёт TuningJournal при следующем запуске приложения.
        TuningJournal.save(
            context,
            originalStrategyId,
            originalCustomArgs,
            originalPerDomainEnabled,
        )
        // Тест проверяет именно кандидата, а не текущие per-domain группы:
        // иначе все проверки шли бы по одной и той же конфигурации.
        Settings.update { it.copy(perDomainEnabled = false) }
        // Новый прогон заменяет прошлые результаты только этой сети: у остальных
        // сетей свои прогоны, и трогать их нельзя.
        RunHistory.clearTest(context, runSnapshot.matchKey)
        cancelled.set(false)
        _state.value = StrategyTestState(
            running = true,
            total = strategies.size,
            networkKey = runSnapshot.matchKey,
            networkLabel = runSnapshot.label,
        )
        job = ZmScope.scope.launch { run(context, strategies) }
    }

    fun cancel() {
        cancelled.set(true)
        job?.cancel()
        job = null
        DpiEngine.stop()
        // TuningGuard освобождает finally корутины: отмена не должна
        // разрешать второй перебор, пока старый ещё не завершился.
        _state.value = _state.value.copy(running = false, message = "Тест отменён")
    }

    /**
     * Применяет конкретную стратегию из результатов прогона.
     *
     * Если стратегия всё ещё есть в списке — выбирается она. Если пропала
     * (обновился список ByeByeDPI, удалена своя конфигурация) — применяются
     * сохранённые аргументы как «свои параметры», иначе нажатие на результат
     * молча применило бы базовую стратегию.
     */
    fun applyResult(context: Context, result: StrategyTestResult): StrategyApply {
        val strategy = Strategies.byId(context, result.strategyId)
        val mode = when {
            strategy != null -> {
                Settings.update { it.copy(strategyId = strategy.id, customArgs = "") }
                StrategyApply.STRATEGY
            }
            result.args.isNotBlank() -> {
                Settings.update { it.copy(customArgs = result.args) }
                StrategyApply.ARGS
            }
            else -> return StrategyApply.MISSING
        }
        // После ошибки движок тоже нужно поднять: иначе выбор стратегии
        // выглядит применённым, но туннель остаётся выключенным.
        if (DpiEngine.state.value.phase != EnginePhase.STOPPED) DpiEngine.restart()
        LogBus.i("Тест", "Применено из результатов прогона: «${result.title}» (${result.summary})")
        return mode
    }

    /** Убирает сохранённые результаты текущей сети вместе с её частью файла. */
    fun clear(context: Context) {
        if (_state.value.running) return
        val key = _state.value.networkKey.ifBlank { NetworkInfo.current(context).matchKey }
        RunHistory.clearTest(context, key)
        _state.value = StrategyTestState(networkKey = key)
        LogBus.i("Тест", "Результаты теста стратегий очищены для этой сети")
    }

    /**
     * Применяет лучшую стратегию и запоминает её для текущей сети, чтобы при
     * переключении Wi-Fi ↔ мобильная сеть выбор не потерялся.
     * Возвращает название профиля сети, если запомнить удалось.
     */
    fun applyBest(context: Context): String? {
        val best = _state.value.best ?: return null
        // Та же логика, что и у нажатия на конкретный результат: если стратегия
        // пропала из списка, применяются её аргументы, а не «чужая» базовая.
        val mode = applyResult(context, best)
        if (mode == StrategyApply.MISSING) return null
        val profile = if (mode == StrategyApply.STRATEGY) {
            NetworkProfiles.rememberTuning(
                context = context,
                strategyId = best.strategyId,
                customArgs = "",
            )
        } else {
            NetworkProfiles.rememberTuning(
                context = context,
                strategyId = Settings.current().strategyId,
                customArgs = best.args,
            )
        }
        return profile?.label
    }

    private suspend fun run(context: Context, strategies: List<Strategy>) {
        val results = ArrayList<StrategyTestResult>()

        /**
         * Публикует результаты в UI и сразу пишет их на диск. Сохранение после
         * каждого кандидата — страховка от kill процесса посреди прогона: теряется
         * максимум текущая проверка, а не весь перебор.
         */
        fun publish() {
            val at = System.currentTimeMillis()
            _state.value = _state.value.copy(
                results = results.toList(),
                savedAt = at,
                networkKey = runSnapshot.matchKey,
                networkLabel = runSnapshot.label,
            )
            RunHistory.saveTest(
                context = context,
                snapshot = runSnapshot,
                results = results.toList(),
                complete = false,
                savedAt = at,
            )
        }

        try {
            // Перед тестом обязательно останавливаем текущий движок. stopAndWait()
            // ждёт завершения процесса :native, иначе первый же старт потеряется.
            if (DpiEngine.state.value.phase != EnginePhase.STOPPED) DpiEngine.stopAndWait()

            strategies.forEachIndexed { index, strategy ->
                if (cancelled.get()) return@forEachIndexed
                _state.value = _state.value.copy(
                    current = index + 1,
                    currentTitle = strategy.title,
                    message = "Проверка ${index + 1} из ${strategies.size}",
                )
                Settings.update { it.copy(strategyId = strategy.id, customArgs = "") }
                DpiEngine.startNow()
                val started = awaitPhase(35_000) { it == EnginePhase.RUNNING || it == EnginePhase.ERROR }
                val state = DpiEngine.state.value
                if (!started || state.phase != EnginePhase.RUNNING) {
                    val note = state.message.ifBlank { "движок не запустился" }
                    results += StrategyTestResult(
                        strategyId = strategy.id,
                        title = strategy.title,
                        args = strategy.args,
                        passed = 0,
                        total = 0,
                        averageMs = 0,
                        note = note,
                    )
                    publish()
                    stopEngine()
                    return@forEachIndexed
                }

                // Состояние RUNNING могло прийти от предыдущего запуска: проверяем сам порт.
                if (!TunnelProbe.awaitOpen(ByeDpiVpnService.SOCKS_PORT, 8_000)) {
                    results += StrategyTestResult(
                        strategyId = strategy.id,
                        title = strategy.title,
                        args = strategy.args,
                        passed = 0,
                        total = 0,
                        averageMs = 0,
                        note = "SOCKS-порт byedpi не открылся",
                    )
                    publish()
                    stopEngine()
                    return@forEachIndexed
                }

                delay(400)
                val checks = NetCheck.run(socksPort = ByeDpiVpnService.SOCKS_PORT, timeoutMs = 4_500)
                val passed = checks.count { it.ok }
                val average = checks.filter { it.ok }.map { it.millis }.average().toLong()
                results += StrategyTestResult(
                    strategyId = strategy.id,
                    title = strategy.title,
                    args = strategy.args,
                    passed = passed,
                    total = checks.size,
                    averageMs = average,
                    // Показываем все непройденные проверки, а не только первую:
                    // иначе при двух проблемах пользователь видел одну и делал
                    // неверный вывод о причине.
                    note = checks.filterNot { it.ok }
                        .joinToString("; ") { "${it.name}: ${it.detail}" },
                    checks = checks,
                )
                LogBus.i("Тест", "«${strategy.title}»: $passed/${checks.size}, ${average} мс")
                publish()

                stopEngine()
            }
        } catch (t: Throwable) {
            LogBus.e("Тест", "Ошибка теста стратегий: ${t.message}")
            _state.value = _state.value.copy(message = "Ошибка: ${t.message}")
        } finally {
            // Тест — временная операция: возвращаем стратегию и аргументы,
            // которые были у пользователя до его запуска.
            Settings.update {
                it.copy(
                    strategyId = originalStrategyId,
                    customArgs = originalCustomArgs,
                    perDomainEnabled = originalPerDomainEnabled,
                )
            }
            // Не оставляем пользователя без интернета: если движок был включён
            // до прогона, поднимаем его снова уже с исходными настройками.
            // stopAndWait() нужен и при STOPPED: отмена/ошибка могли выставить
            // состояние раньше, чем процесс :native действительно завершился.
            if (restoreEngine || DpiEngine.state.value.phase != EnginePhase.STOPPED) {
                val stopped = DpiEngine.stopAndWait()
                if (stopped && restoreEngine) {
                    LogBus.i("Тест", "Возвращаю ускорение с исходной стратегией")
                    DpiEngine.startNow()
                }
            }
            TuningJournal.clear(context)
            TuningGuard.release()
            // Прогон закончился (в том числе отменой): помечаем снимок полным.
            // Если процесс убьют раньше, в файле останется complete = false.
            val finishedAt = System.currentTimeMillis()
            if (results.isNotEmpty()) {
                RunHistory.saveTest(
                    context = context,
                    snapshot = runSnapshot,
                    results = results.toList(),
                    complete = true,
                    savedAt = finishedAt,
                )
            }
            _state.value = _state.value.copy(
                running = false,
                finished = true,
                currentTitle = "",
                savedAt = if (results.isEmpty()) _state.value.savedAt else finishedAt,
                message = if (cancelled.get()) "Тест отменён" else "Тест завершён",
            )
        }
    }

    /** Останавливает движок и гарантирует, что процесс :native успел завершиться. */
    private suspend fun stopEngine() {
        if (DpiEngine.state.value.phase != EnginePhase.STOPPED) DpiEngine.stopAndWait()
    }

    private suspend fun awaitPhase(timeoutMs: Long, predicate: (EnginePhase) -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate(DpiEngine.state.value.phase)) return true
            delay(250)
        }
        return false
    }
}
