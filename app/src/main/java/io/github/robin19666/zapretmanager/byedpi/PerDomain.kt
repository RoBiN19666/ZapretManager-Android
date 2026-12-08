package io.github.robin19666.zapretmanager.byedpi

import android.content.Context
import io.github.robin19666.zapretmanager.core.AppSettings
import io.github.robin19666.zapretmanager.core.Hosts
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.NetworkInfo
import io.github.robin19666.zapretmanager.core.SiteLists
import java.io.File
import org.json.JSONObject

/**
 * Разные desync-параметры для разных сервисов в одном процессе byedpi.
 *
 * byedpi умеет группы: `-H` задаёт список доменов текущей группы, `-A`
 * добавляет следующую группу. Группы проверяются по порядку, поэтому
 * сервисные группы идут первыми, а общая стратегия — последней, как fallback
 * для всего остального трафика.
 *
 * Конфигурация хранится в настройках как JSON «сеть → сервис → аргументы»:
 * у каждого Wi-Fi/оператора свои результаты теста и, значит, свой набор.
 */
object PerDomain {
    data class Service(
        val id: String,
        val title: String,
        val defaultDomains: List<String>,
        /** Файлы SiteLists, из которых берутся домены. */
        val listIds: List<String> = emptyList(),
    )

    val services: List<Service> = listOf(
        Service(
            id = "YouTube",
            title = "YouTube",
            defaultDomains = listOf(
                "youtube.com", "youtu.be", "googlevideo.com", "ytimg.com",
                "youtube-nocookie.com", "ggpht.com", "googleusercontent.com",
            ),
            listIds = listOf("youtube", "googlevideo"),
        ),
        Service(
            id = "Discord",
            title = "Discord",
            defaultDomains = listOf(
                "discord.com", "discord.gg", "discordapp.com", "discordapp.net",
            ),
            listIds = listOf("discord"),
        ),
        Service(
            id = "Instagram",
            title = "Instagram",
            defaultDomains = listOf(
                "instagram.com", "cdninstagram.com", "ig.me", "instagr.am",
            ),
        ),
        Service(
            id = "Cloudflare",
            title = "Cloudflare",
            defaultDomains = listOf("cloudflare.com", "cloudflare-dns.com"),
            listIds = listOf("cloudflare"),
        ),
    )

    /** Списки, которые можно дополнительно включить в обход. */
    data class ExtraList(
        val id: String,
        val title: String,
        val listId: String,
        val defaultDomains: List<String> = emptyList(),
    )

    val extraLists: List<ExtraList> = listOf(
        ExtraList(
            id = "Telegram",
            title = "Telegram",
            listId = "telegram",
            defaultDomains = listOf("telegram.org", "t.me", "telegram.me", "web.telegram.org"),
        ),
        ExtraList(
            id = "Social",
            title = "Соцсети",
            listId = "social",
            defaultDomains = listOf("facebook.com", "fbcdn.net", "x.com", "twitter.com", "tiktok.com"),
        ),
        ExtraList(id = "Türkiye", title = "Türkiye", listId = "türkiye"),
        // General — самый широкий, поэтому он последний перед fallback.
        ExtraList(id = "General", title = "Общий список", listId = "general"),
    )

    /** Режим дополнительного списка: выключен, общая стратегия или своя команда. */
    data class ExtraConfig(val mode: String, val args: String = "") {
        companion object {
            const val OFF = "off"
            const val GLOBAL = "global"
            const val CUSTOM = "custom"
        }
    }

    data class Group(val service: String, val args: String, val file: File)

    private fun dir(context: Context): File = File(context.filesDir, "per-domain").apply { mkdirs() }

    fun configFor(json: String, networkKey: String): Map<String, String> {
        if (json.isBlank() || networkKey.isBlank()) return emptyMap()
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
        val node = root.optJSONObject(networkKey) ?: return emptyMap()
        val result = LinkedHashMap<String, String>()
        services.forEach { service ->
            val args = node.optString(service.id).trim()
            if (args.isNotEmpty()) result[service.id] = args
        }
        return result
    }

    fun saveForNetwork(json: String, networkKey: String, config: Map<String, String>): String {
        if (networkKey.isBlank() || config.isEmpty()) return json
        val root = runCatching { JSONObject(json) }.getOrNull() ?: JSONObject()
        val node = JSONObject()
        services.forEach { service ->
            config[service.id]?.trim()?.takeIf { it.isNotEmpty() }?.let { node.put(service.id, it) }
        }
        if (node.length() == 0) return json
        root.put(networkKey, node)
        return root.toString()
    }

    fun currentConfig(context: Context, settings: AppSettings = AppSettings()): Map<String, String> {
        val key = NetworkInfo.current(context).matchKey
        return configFor(settings.perDomainConfigs, key)
    }

    fun extraConfigFor(json: String, networkKey: String): Map<String, ExtraConfig> {
        if (json.isBlank() || networkKey.isBlank()) return emptyMap()
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
        val node = root.optJSONObject(networkKey) ?: return emptyMap()
        val result = LinkedHashMap<String, ExtraConfig>()
        extraLists.forEach { list ->
            val item = node.optJSONObject(list.id) ?: return@forEach
            val mode = item.optString("mode").ifBlank { ExtraConfig.OFF }
            if (mode == ExtraConfig.OFF) return@forEach
            result[list.id] = ExtraConfig(mode, item.optString("args"))
        }
        return result
    }

    fun saveExtraForNetwork(
        json: String,
        networkKey: String,
        config: Map<String, ExtraConfig>,
    ): String {
        if (networkKey.isBlank()) return json
        val root = runCatching { JSONObject(json) }.getOrNull() ?: JSONObject()
        val node = JSONObject()
        extraLists.forEach { list ->
            val item = config[list.id] ?: return@forEach
            if (item.mode == ExtraConfig.OFF) return@forEach
            node.put(
                list.id,
                JSONObject()
                    .put("mode", item.mode)
                    .put("args", item.args.trim()),
            )
        }
        if (node.length() == 0) root.remove(networkKey) else root.put(networkKey, node)
        return root.toString()
    }

    fun currentExtraConfig(
        context: Context,
        settings: AppSettings = AppSettings(),
    ): Map<String, ExtraConfig> {
        val key = NetworkInfo.current(context).matchKey
        return extraConfigFor(settings.perDomainExtraLists, key)
    }

    /** Домены сервиса или дополнительного списка — для remote VPN-маршрутов. */
    fun domainSuffixes(context: Context, id: String): List<String> {
        services.firstOrNull { it.id == id }?.let { service ->
            return domainsFor(context, service.listIds, service.defaultDomains)
        }
        extraLists.firstOrNull { it.id == id }?.let { extra ->
            return domainsFor(context, listOf(extra.listId), extra.defaultDomains)
        }
        return emptyList()
    }

    private fun globalArgs(context: Context, settings: AppSettings): String =
        settings.customArgs.trim().ifBlank { Strategies.resolve(context, settings.strategyId).args }

    /**
     * Лучшая прошедшая стратегия для каждого сервиса из теста стратегий и/или
     * автоподбора. Если сервис ни разу не прошёл — группы для него не будет,
     * и он останется на общей стратегии.
     */
    fun bestConfig(
        test: List<StrategyTestResult>,
        auto: List<AutoResult>,
    ): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        services.forEach { service ->
            var bestArgs = ""
            var bestMs = Long.MAX_VALUE
            fun consider(args: String, millis: Long) {
                if (args.isBlank()) return
                if (millis < bestMs) {
                    bestMs = millis
                    bestArgs = args
                }
            }
            test.forEach { candidate ->
                candidate.checks.firstOrNull { it.name == service.id && it.ok }
                    ?.let { consider(candidate.args, it.millis) }
            }
            auto.forEach { candidate ->
                candidate.checks.firstOrNull { it.name == service.id && it.ok }
                    ?.let { consider(candidate.candidate.args, it.millis) }
            }
            if (bestArgs.isNotBlank()) result[service.id] = bestArgs
        }
        return result
    }

    private fun domainsFor(
        context: Context,
        listIds: List<String>,
        defaults: List<String>,
    ): List<String> {
        val fromUpstream = listIds.flatMap { SiteLists.load(context, it) }
        return (fromUpstream + defaults)
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() && it.length <= 253 }
            .distinct()
    }

    /**
     * Готовит host-файлы и возвращает непустые группы для текущей сети:
     * сначала четыре сервисные, затем дополнительные списки, затем fallback.
     */
    fun groups(context: Context, settings: AppSettings): List<Group> {
        if (!settings.perDomainEnabled) return emptyList()
        val config = currentConfig(context, settings)
        val serviceGroups = services.mapNotNull { service ->
            val args = config[service.id]?.trim().orEmpty()
            if (args.isEmpty()) return@mapNotNull null
            writeGroup(context, service.id, service.listIds, service.defaultDomains, args)
        }
        return serviceGroups + extraGroups(context, settings)
    }

    private fun extraGroups(context: Context, settings: AppSettings): List<Group> {
        val config = currentExtraConfig(context, settings)
        if (config.isEmpty()) return emptyList()
        val global = globalArgs(context, settings)
        return extraLists.mapNotNull { list ->
            val item = config[list.id] ?: return@mapNotNull null
            val args = when (item.mode) {
                ExtraConfig.GLOBAL -> global
                ExtraConfig.CUSTOM -> item.args.trim()
                else -> return@mapNotNull null
            }
            if (args.isEmpty()) return@mapNotNull null
            writeGroup(context, "extra-${list.id}", listOf(list.listId), list.defaultDomains, args)
        }
    }

    private fun writeGroup(
        context: Context,
        name: String,
        listIds: List<String>,
        defaults: List<String>,
        args: String,
    ): Group? {
        val domains = domainsFor(context, listIds, defaults)
        if (domains.isEmpty()) return null
        val file = File(dir(context), "${name.lowercase()}.hosts")
        val written = runCatching {
            file.writeText(domains.joinToString("\n"))
        }.onFailure {
            LogBus.w("Стратегии", "Не удалось записать домены $name: ${it.message}")
        }.isSuccess
        if (!written) return null
        return Group(name, args, file)
    }

    /**
     * Аргументы одной сервисной группы. Вырезаем `-A/--auto` и `-H/--hosts`:
     * `-A` открыл бы новую группу и сломал привязку `-H`, а свой `-H` подменил
     * бы файл сервиса.
     */
    private fun groupTokens(raw: String): List<String> {
        val result = ArrayList<String>()
        var skipValue = false
        Strategies.tokensOf(raw).forEach { token ->
            if (skipValue) {
                skipValue = false
                return@forEach
            }
            when {
                token == "-A" || token == "--auto" -> skipValue = true
                token.startsWith("-A") && token.length > 2 -> Unit
                token.startsWith("--auto=") -> Unit
                token == "-H" || token == "--hosts" -> skipValue = true
                token.startsWith("-H") && token.length > 2 -> Unit
                token.startsWith("--hosts=") -> Unit
                else -> result += token
            }
        }
        return result
    }

    /**
     * Токены byedpi для per-domain режима или null, если групп нет.
     *
     * Формат: группа1 `-H file args`, затем `-A n` и группа2 и т.д.
     * Последняя группа — общая стратегия без `-H`, она ловит остальной трафик.
     */
    fun tokens(context: Context, settings: AppSettings): List<String>? {
        val groups = groups(context, settings)
        if (groups.isEmpty()) return null
        val tokens = ArrayList<String>()
        groups.forEachIndexed { index, group ->
            if (index > 0) {
                tokens += "-A"
                tokens += "n"
            }
            tokens += "-H"
            tokens += group.file.absolutePath
            tokens += groupTokens(group.args)
        }
        tokens += "-A"
        tokens += "n"
        // Общий hosts-фильтр и выбранная стратегия — только для fallback-группы.
        tokens += Hosts.args(context)
        tokens += Strategies.tokens(context, settings.strategyId, settings.customArgs)
        return tokens
    }
}
