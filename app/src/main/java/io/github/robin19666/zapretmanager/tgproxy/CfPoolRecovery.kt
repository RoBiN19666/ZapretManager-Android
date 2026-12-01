package io.github.robin19666.zapretmanager.tgproxy

/**
 * Признаки застрявшего CF-пула и защита от слишком частых сбросов.
 *
 * После смены сети Go-рантайм может пометить все CF-домены DNS-ошибкой и
 * поставить им паузу до 6 часов. В статусе это выглядит как
 * `CF proxy pool unavailable dc=… eligible=0 … retry_after_seconds=…`.
 * Паузы нужно сбрасывать на новой сети, но не чаще разумного интервала:
 * иначе при реально недоступных доменах приложение будет долбить DNS.
 */
internal object CfPoolRecovery {
    /** После смены сети даём DNS и самой сети прийти в себя. */
    const val NETWORK_RESET_DELAY_MS = 4_000L

    /** Если ошибка не ушла, повторяем сброс не чаще этого интервала. */
    const val STUCK_RESET_INTERVAL_MS = 2 * 60_000L

    /** Статус говорит, что в пуле не осталось доступных CF-доменов. */
    fun isPoolUnavailable(error: String): Boolean {
        if (error.isBlank()) return false
        return error.contains("CF proxy pool unavailable", ignoreCase = true) ||
            error.contains("cfproxy_unavailable", ignoreCase = true) ||
            error.contains("cfproxy_all_domains_failed", ignoreCase = true)
    }

    /** Пора ли сбрасывать паузы, если ошибка всё ещё в статусе. */
    fun shouldReset(now: Long, lastResetAt: Long): Boolean =
        lastResetAt <= 0L || now - lastResetAt >= STUCK_RESET_INTERVAL_MS
}
