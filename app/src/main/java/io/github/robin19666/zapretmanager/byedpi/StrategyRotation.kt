package io.github.robin19666.zapretmanager.byedpi

import android.content.Context
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.NetworkInfo
import io.github.robin19666.zapretmanager.core.Settings

/**
 * Ротация стратегий при сбое сторожа.
 *
 * TSPU меняется: стратегия, которая работала утром, может перестать работать
 * вечером. Вместо бесконечного перезапуска той же команды берём следующую
 * прошедшую стратегию из последнего теста для текущей сети. Если результатов
 * нет — возвращаем null, и сторож просто перезапускает текущую.
 */
object StrategyRotation {
    fun next(context: Context): StrategyTestResult? {
        val settings = Settings.current()
        if (!settings.autoRotateStrategies) return null
        // В per-domain режиме сервисы уже разведены по группам; менять общий
        // fallback вслепую смысла нет.
        if (settings.perDomainEnabled) return null
        val key = NetworkInfo.current(context).matchKey
        val run = RunHistory.testRun(context, key) ?: return null
        val results = run.results
            .filter { it.passed > 0 }
            .sortedWith(TEST_RESULT_ORDER)
        if (results.size < 2) return null
        val current = results.indexOfFirst { result ->
            if (settings.customArgs.isNotBlank()) {
                result.args.trim() == settings.customArgs.trim()
            } else {
                result.strategyId == settings.strategyId
            }
        }
        val nextIndex = if (current < 0) 0 else (current + 1) % results.size
        val next = results[nextIndex]
        if (next.strategyId == settings.strategyId &&
            next.args.trim() == settings.customArgs.trim()
        ) {
            return null
        }
        val strategy = Strategies.byId(context, next.strategyId)
        if (strategy != null) {
            Settings.update { it.copy(strategyId = strategy.id, customArgs = "") }
        } else if (next.args.isNotBlank()) {
            Settings.update { it.copy(customArgs = next.args) }
        } else {
            return null
        }
        LogBus.i("Сторож", "Пробую следующую стратегию: «${next.title}» (${next.summary})")
        return next
    }
}
