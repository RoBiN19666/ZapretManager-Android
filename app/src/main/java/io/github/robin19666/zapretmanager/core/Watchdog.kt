package io.github.robin19666.zapretmanager.core

import android.content.Context
import io.github.robin19666.zapretmanager.byedpi.ByeDpiVpnService
import io.github.robin19666.zapretmanager.byedpi.DpiEngine
import io.github.robin19666.zapretmanager.byedpi.StrategyRotation
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * «Сторож»: пока ускорение включён, раз в две минуты проверяет туннель через SOCKS-порт
 * и при двух неудачах подряд перезапускает движок. Аналог сторожа в десктопной версии.
 */
object Watchdog {
    private const val CHECK_INTERVAL_MS = 120_000L

    private var job: Job? = null
    private var failures = 0

    fun start(context: Context) {
        if (job != null) return
        val app = context.applicationContext
        job = ZmScope.scope.launch {
            try {
                LogBus.i("Сторож", "Режим сторожа включён: проверка раз в 2 минуты")
                while (isActive) {
                    delay(CHECK_INTERVAL_MS)
                    if (!Settings.current().watchdogEnabled) break
                    if (!DpiEngine.state.value.running) {
                        failures = 0
                        continue
                    }
                    if (TuningGuard.active.value) {
                        // Во время теста стратегий/автоподбора движок намеренно
                        // перезапускается — сторож не должен вмешиваться.
                        failures = 0
                        continue
                    }
                    val checks = runCatching {
                        NetCheck.run(
                            socksPort = ByeDpiVpnService.SOCKS_PORT,
                            timeoutMs = 6_000,
                        )
                    }.getOrDefault(emptyList())
                    val ok = checks.any { it.ok }
                    if (ok) {
                        if (failures > 0) LogBus.i("Сторож", "Туннель восстановился")
                        failures = 0
                        continue
                    }
                    failures++
                    LogBus.w("Сторож", "Проверка не прошла ($failures/2)")
                    if (failures < 2) continue
                    LogBus.w("Сторож", "Туннель не отвечает — перезапускаю ускорение соединения")
                    failures = 0
                    // Перед перезапуском пробуем следующую стратегию из истории
                    // теста: TSPU меняется, та же команда может уже не работать.
                    StrategyRotation.next(app)
                    // stopAndWait() дожидается завершения процесса :native;
                    // без этого startNow() терялся в умирающем сервисе.
                    if (DpiEngine.stopAndWait()) DpiEngine.startNow()
                }
            } finally {
                // Сбрасываем ссылку в любом случае: иначе после отмены/исключения
                // повторный start() молча ничего не сделал бы.
                LogBus.i("Сторож", "Режим сторожа остановлен")
                job = null
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        failures = 0
    }
}
