package io.github.robin19666.zapretmanager

import io.github.robin19666.zapretmanager.byedpi.PerDomain
import io.github.robin19666.zapretmanager.byedpi.StrategyTestResult
import io.github.robin19666.zapretmanager.core.SiteCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerDomainTest {
    @Test
    fun picksLowestLatencyPerService() {
        val fast = StrategyTestResult(
            strategyId = "fast",
            title = "Fast",
            args = "-s1",
            passed = 2,
            total = 2,
            averageMs = 100,
            checks = listOf(
                SiteCheck("YouTube", "youtube.com", true, 100, "HTTP 204"),
                SiteCheck("Discord", "discord.com", false, 400, "timeout"),
            ),
        )
        val discord = StrategyTestResult(
            strategyId = "discord",
            title = "Discord",
            args = "-d1",
            passed = 2,
            total = 2,
            averageMs = 200,
            checks = listOf(
                SiteCheck("YouTube", "youtube.com", true, 300, "HTTP 204"),
                SiteCheck("Discord", "discord.com", true, 50, "HTTP 200"),
            ),
        )
        val config = PerDomain.bestConfig(listOf(fast, discord), emptyList())
        assertEquals("-s1", config["YouTube"])
        assertEquals("-d1", config["Discord"])
    }

    @Test
    fun extraListsPerNetworkSurviveJsonRoundTrip() {
        val json = PerDomain.saveExtraForNetwork(
            json = "",
            networkKey = "wifi:Home",
            config = mapOf(
                "Telegram" to PerDomain.ExtraConfig(PerDomain.ExtraConfig.GLOBAL),
                "General" to PerDomain.ExtraConfig(PerDomain.ExtraConfig.CUSTOM, "-s1"),
            ),
        )
        val config = PerDomain.extraConfigFor(json, "wifi:Home")
        assertEquals(PerDomain.ExtraConfig.GLOBAL, config["Telegram"]?.mode)
        assertEquals("-s1", config["General"]?.args)
        assertTrue(PerDomain.extraConfigFor(json, "mobile:MTS").isEmpty())
    }

    @Test
    fun perNetworkConfigSurvivesJsonRoundTrip() {
        val json = PerDomain.saveForNetwork(
            json = "",
            networkKey = "wifi:Home",
            config = mapOf("YouTube" to "-s1", "Instagram" to "-d1"),
        )
        assertEquals(
            mapOf("YouTube" to "-s1", "Instagram" to "-d1"),
            PerDomain.configFor(json, "wifi:Home"),
        )
        assertTrue(PerDomain.configFor(json, "wifi:Other").isEmpty())
    }
}
