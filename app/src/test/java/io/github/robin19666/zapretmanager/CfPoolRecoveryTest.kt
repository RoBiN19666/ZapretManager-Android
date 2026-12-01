package io.github.robin19666.zapretmanager

import io.github.robin19666.zapretmanager.tgproxy.CfPoolRecovery
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Сброс пауз CF-пула: именно из-за них после смены сети прокси «работает»,
 * но не пропускает трафик, а «Стоп/Старт» не помогает.
 */
class CfPoolRecoveryTest {

    @Test
    fun recognizesStuckPoolFromRuntimeStatus() {
        // Реальная строка со скриншота: все домены dc=2 в паузах.
        assertTrue(
            CfPoolRecovery.isPoolUnavailable(
                "CF proxy pool unavailable dc=2 eligible=0 cooldown=20 " +
                    "in_flight=0 retry_after_seconds=12173.6",
            ),
        )
        assertTrue(CfPoolRecovery.isPoolUnavailable("cfproxy_unavailable"))
        assertTrue(CfPoolRecovery.isPoolUnavailable("cfproxy_all_domains_failed"))
        assertFalse(CfPoolRecovery.isPoolUnavailable("<nil>"))
        assertFalse(CfPoolRecovery.isPoolUnavailable(""))
        assertFalse(CfPoolRecovery.isPoolUnavailable("connected"))
    }

    @Test
    fun resetIsThrottledButHappensAgainLater() {
        val now = 10_000_000L
        // Ни разу не сбрасывали — можно.
        assertTrue(CfPoolRecovery.shouldReset(now, 0L))
        // Только что сбросили — рано.
        assertFalse(CfPoolRecovery.shouldReset(now, now - 60_000L))
        // Прошёл интервал — снова можно.
        assertTrue(CfPoolRecovery.shouldReset(now, now - CfPoolRecovery.STUCK_RESET_INTERVAL_MS))
        assertTrue(CfPoolRecovery.shouldReset(now, now - 10 * 60_000L))
    }
}
