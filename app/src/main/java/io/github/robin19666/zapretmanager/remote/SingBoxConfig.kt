package io.github.robin19666.zapretmanager.remote

import android.content.Context
import io.github.robin19666.zapretmanager.byedpi.PerDomain
import io.github.robin19666.zapretmanager.core.AppSettings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Генератор конфига sing-box для режима «локальный SOCKS-роутер».
 *
 * sing-box не создаёт второй VPN: он слушает 127.0.0.1:2080, по умолчанию
 * отправляет трафик в byedpi 127.0.0.1:1080, а выбранные домены — в remote
 * outbound. hev-socks5-tunnel подключается к 2080 вместо 1080.
 *
 * В режиме AUTO для каждого сервиса создаётся urltest из byedpi и remote:
 * если byedpi проходит проверку сервиса — трафик остаётся на нём, если нет —
 * уходит в VPN. Это не per-connection fallback, а периодическая проверка
 * доступности, зато без собственного TCP-стека.
 */
object SingBoxConfig {
    const val LISTEN_PORT = 2080
    const val BYEDPI_PORT = 1080
    private const val BYEDPI_TAG = "byedpi"
    private const val DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204"
    /**
     * Адрес проверки для балансировки и пинга Hysteria2/QUIC.
     *
     * Это IP-адрес, поэтому проверка не зависит от DNS и совпадает с тем,
     * что показывает кнопка пинга. Обычный gstatic для части серверов может
     * быть недоступен, и тогда urltest выбирал первый попавшийся профиль.
     */
    internal const val HEALTH_TEST_URL = "https://1.1.1.1/cdn-cgi/trace"

    /**
     * Тег DNS-сервера для разрешения адресов самих VPN-серверов.
     *
     * sing-box — обычный Go-бинарник, а не libbox: на Android у него нет доступа
     * к системному резолверу (нет /etc/resolv.conf, нет JNI-моста), поэтому без
     * явного `dns` он пытается ходить на 127.0.0.1/::1:53 и получает
     * «connection refused». Из-за этого профиль с доменом в `server` не
     * поднимается никогда. Bootstrap-сервер задан IP-адресом, поэтому сам
     * не требует DNS, и ходит через byedpi (TCP/443), который уже поднят.
     */
    internal const val DNS_TAG = "dns-bootstrap"
    private const val DNS_FALLBACK = "1.1.1.1"

    private data class RouteGroup(
        val id: String,
        val domains: List<String>,
        val testUrl: String,
    )

    fun build(
        context: Context,
        settings: AppSettings,
        profiles: List<RemoteVpnProfile>,
        listenPort: Int = LISTEN_PORT,
        dnsPort: Int = 0,
        resolvedServers: Map<String, String> = emptyMap(),
    ): String? {
        val supported = profiles.filter { it.supportedBySingBox }
        if (supported.isEmpty()) return null
        val usable = if (settings.remoteVpnBalance) {
            balanceFirst(
                supported,
                settings.remoteVpnActiveId,
                RemoteVpnPingStore.decode(settings.remoteVpnPings),
            )
        } else {
            activeFirst(supported, settings.remoteVpnActiveId)
        }
        val groups = if (settings.remoteVpnAuto && !settings.remoteVpnAllTraffic) {
            routeGroups(context, settings)
        } else {
            emptyList()
        }
        val outbounds = JSONArray()
        outbounds.put(byedpiOutbound())
        val remoteTags = ArrayList<String>()
        usable.forEach { profile ->
            val tag = "remote-${profile.id}"
            remoteTags += tag
            outbounds.put(outbound(profile, tag, settings, resolvedServers))
        }
        val proxy = if (settings.remoteVpnBalance && remoteTags.size > 1) {
            JSONObject()
                .put("type", "urltest")
                .put("tag", "proxy")
                .put("outbounds", JSONArray(remoteTags))
                .put("url", HEALTH_TEST_URL)
                .put("interval", "3m")
                .put("tolerance", 50)
        } else {
            val active = settings.remoteVpnActiveId
                .takeIf { id -> remoteTags.any { it == "remote-$id" } }
                ?: usable.first().id
            JSONObject()
                .put("type", "selector")
                .put("tag", "proxy")
                .put("outbounds", JSONArray(remoteTags))
                .put("default", "remote-$active")
        }
        outbounds.put(proxy)

        val route = JSONObject()
            .put("final", if (settings.remoteVpnAllTraffic) "proxy" else "byedpi")
        val rules = JSONArray()
        // В режиме «весь трафик через VPN» DNS нельзя отправлять внешнему
        // резолверу мимо туннеля. При этом UDP через VPN-сервер поддерживают не
        // все, поэтому запросы перехватываются sing-box и уходят DoH по TCP через
        // proxy. В split/AUTO DNS остаётся на byedpi: там большая часть трафика
        // и так идёт напрямую.
        if (settings.remoteVpnAllTraffic) {
            rules.put(
                JSONObject()
                    .put("port", 53)
                    .put("action", "hijack-dns"),
            )
        } else {
            rules.put(
                JSONObject()
                    .put("port", 53)
                    .put("outbound", BYEDPI_TAG),
            )
        }
        // hev отдаёт в SOCKS уже IP, поэтому domain_suffix без sniff не
        // срабатывает: весь трафик уходил в final=byedpi. Sniff вытаскивает
        // SNI/Host из TLS/HTTP и только после этого применяет доменные правила.
        if (!settings.remoteVpnAllTraffic) {
            rules.put(
                JSONObject()
                    .put("action", "sniff")
                    .put("timeout", "300ms"),
            )
        }
        if (groups.isNotEmpty()) {
            groups.forEach { group ->
                val tag = "auto-${group.id}"
                outbounds.put(
                    JSONObject()
                        .put("type", "urltest")
                        .put("tag", tag)
                        .put("outbounds", JSONArray(listOf("byedpi") + remoteTags))
                        .put("url", group.testUrl)
                        .put("interval", "2m")
                        .put("tolerance", 50),
                )
                rules.put(
                    JSONObject()
                        .put("domain_suffix", JSONArray(group.domains))
                        .put("outbound", tag),
                )
            }
        } else if (!settings.remoteVpnAllTraffic) {
            val domains = selectedDomains(context, settings)
            if (domains.isNotEmpty()) {
                rules.put(
                    JSONObject()
                        .put("domain_suffix", JSONArray(domains))
                        .put("outbound", "proxy"),
                )
            }
        }
        if (rules.length() > 0) route.put("rules", rules)
        // С 1.12 этот тег задаёт резолвер для доменов в адресах outbound'ов.
        // Без него sing-box 1.14 берёт системный резолвер, которого на Android нет.
        route.put("default_domain_resolver", DNS_TAG)

        val inbounds = JSONArray().put(socksInbound("in", listenPort))

        val root = JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put("dns", dns(settings, dnsPort, viaProxy = settings.remoteVpnAllTraffic))
            .put("inbounds", inbounds)
            .put("outbounds", outbounds)
            .put("route", route)
        return root.toString(2)
    }

    /**
     * Конфиг только с remote outbound'ами. Нужен для per-connection роутера:
     * он сам решает, идти ли в byedpi 1080 или в sing-box 2080.
     */
    fun buildRemoteOnly(
        context: Context,
        settings: AppSettings,
        profiles: List<RemoteVpnProfile>,
        listenPort: Int = LISTEN_PORT,
        dnsPort: Int = 0,
        resolvedServers: Map<String, String> = emptyMap(),
    ): String? {
        val supported = profiles.filter { it.supportedBySingBox }
        if (supported.isEmpty()) return null
        val usable = if (settings.remoteVpnBalance) {
            balanceFirst(
                supported,
                settings.remoteVpnActiveId,
                RemoteVpnPingStore.decode(settings.remoteVpnPings),
            )
        } else {
            activeFirst(supported, settings.remoteVpnActiveId)
        }
        val outbounds = JSONArray()
        // В per-connection режиме byedpi уже слушает 1080: он нужен DNS-серверу
        // как detour, иначе bootstrap-запрос уйдёт в route.final и зациклится.
        outbounds.put(byedpiOutbound())
        val remoteTags = ArrayList<String>()
        usable.forEach { profile ->
            val tag = "remote-${profile.id}"
            remoteTags += tag
            outbounds.put(outbound(profile, tag, settings, resolvedServers))
        }
        val proxy = if (settings.remoteVpnBalance && remoteTags.size > 1) {
            JSONObject()
                .put("type", "urltest")
                .put("tag", "proxy")
                .put("outbounds", JSONArray(remoteTags))
                .put("url", HEALTH_TEST_URL)
                .put("interval", "3m")
                .put("tolerance", 50)
        } else {
            val active = settings.remoteVpnActiveId
                .takeIf { id -> remoteTags.any { it == "remote-$id" } }
                ?: usable.first().id
            JSONObject()
                .put("type", "selector")
                .put("tag", "proxy")
                .put("outbounds", JSONArray(remoteTags))
                .put("default", "remote-$active")
        }
        outbounds.put(proxy)
        val inbounds = JSONArray().put(socksInbound("in", listenPort))
        val route = JSONObject()
            .put("final", "proxy")
            .put("default_domain_resolver", DNS_TAG)
        return JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put("dns", dns(settings, dnsPort))
            .put("inbounds", inbounds)
            .put("outbounds", outbounds)
            .put("route", route)
            .toString(2)
    }

    /**
     * Конфиг для замера задержки через отдельные профили без запуска VPN.
     *
     * Один SOCKS-inbound на профиль, и каждому inbound'у route-правилом
     * назначен его remote outbound. Так можно замерить реальное соединение
     * через Hysteria2/QUIC, у которого TCP-проба к серверу бессмысленна.
     * DNS не нужен: адрес сервера уже разрешён вызывающим кодом, а цель
     * замера — IP-адрес.
     */
    internal fun buildPing(
        settings: AppSettings,
        profiles: List<RemoteVpnProfile>,
        ports: Map<String, Int>,
        resolvedServers: Map<String, String> = emptyMap(),
    ): String? {
        val usable = profiles.filter { it.supportedBySingBox && ports[it.id] != null }
        if (usable.isEmpty()) return null
        val outbounds = JSONArray().put(
            JSONObject()
                .put("type", "direct")
                .put("tag", "direct"),
        )
        val inbounds = JSONArray()
        val rules = JSONArray()
        usable.forEach { profile ->
            val port = ports[profile.id] ?: return@forEach
            val remoteTag = "remote-${profile.id}"
            val inboundTag = "ping-${profile.id}"
            outbounds.put(outbound(profile, remoteTag, settings, resolvedServers))
            inbounds.put(socksInbound(inboundTag, port))
            rules.put(
                JSONObject()
                    .put("inbound", JSONArray().put(inboundTag))
                    .put("outbound", remoteTag),
            )
        }
        if (inbounds.length() == 0) return null
        return JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put("inbounds", inbounds)
            .put("outbounds", outbounds)
            .put(
                "route",
                JSONObject()
                    .put("final", "direct")
                    .put("rules", rules),
            )
            .toString(2)
    }

    fun selectedDomains(context: Context, settings: AppSettings): List<String> =
        routeGroups(context, settings).flatMap { it.domains }.distinct()

    private fun routeGroups(context: Context, settings: AppSettings): List<RouteGroup> {
        val used = LinkedHashSet<String>()
        val groups = ArrayList<RouteGroup>()
        settings.remoteVpnServices.split(',', ';', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { id ->
                val domains = PerDomain.domainSuffixes(context, id)
                    .map { normalize(it) }
                    .filter { it.isNotEmpty() && used.add(it) }
                if (domains.isNotEmpty()) {
                    groups += RouteGroup(safeId(id), domains, testUrl(id))
                }
            }
        val custom = settings.remoteVpnDomains.split(',', ';', '\n', ' ')
            .map { normalize(it) }
            .filter { it.isNotEmpty() && used.add(it) }
        if (custom.isNotEmpty()) {
            groups += RouteGroup("custom", custom, DEFAULT_TEST_URL)
        }
        return groups
    }

    private fun safeId(id: String): String =
        id.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "custom" }

    private fun testUrl(id: String): String = when (id) {
        "YouTube" -> "https://www.youtube.com/generate_204"
        "Discord" -> "https://discord.com/api/v9/gateway"
        "Instagram", "Social" -> "https://www.instagram.com/robots.txt"
        "Cloudflare" -> "https://www.cloudflare.com/cdn-cgi/trace"
        "Telegram" -> "https://web.telegram.org/"
        else -> DEFAULT_TEST_URL
    }

    private fun normalize(raw: String): String = raw.trim().lowercase()
        .removePrefix("https://")
        .removePrefix("http://")
        .removePrefix("*.")
        .removePrefix(".")
        .substringBefore('/')
        .substringBefore(':')
        .trim()

    private fun byedpiOutbound(): JSONObject = JSONObject()
        .put("type", "socks")
        .put("tag", BYEDPI_TAG)
        .put("server", "127.0.0.1")
        .put("server_port", BYEDPI_PORT)
        .put("version", "5")

    private fun socksInbound(tag: String, port: Int): JSONObject = JSONObject()
        .put("type", "socks")
        .put("tag", tag)
        .put("listen", "127.0.0.1")
        .put("listen_port", port)

    /**
     * Ставит активный профиль первым в списке outbound'ов.
     *
     * urltest до завершения первых проверок выбирает первый outbound из списка
     * (истории задержек ещё нет). Если первым окажется мёртвый сервер из
     * подписки, стартовая TCP-проверка VPN падает, хотя активный профиль
     * доступен. Поэтому при отсутствии результатов пинга активный профиль
     * идёт первым, а urltest уже дальше сам переключается на самый быстрый.
     */
    private fun activeFirst(
        profiles: List<RemoteVpnProfile>,
        activeId: String,
    ): List<RemoteVpnProfile> {
        if (activeId.isBlank()) return profiles
        val index = profiles.indexOfFirst { it.id == activeId }
        if (index <= 0) return profiles
        return buildList {
            add(profiles[index])
            profiles.forEachIndexed { i, profile ->
                if (i != index) add(profile)
            }
        }
    }

    /**
     * Порядок профилей для urltest.
     *
     * Сначала идут профили, которые прошли пинг (от быстрого к медленному),
     * затем ещё не проверенные (активный — первым), затем те, что пинг
     * провалили. Если известных успешных нет, порядок остаётся прежним:
     * активный первым. Так urltest до первых проверок не выбирает заведомо
     * нерабочий профиль, а пинг и балансировка используют один критерий.
     */
    private fun balanceFirst(
        profiles: List<RemoteVpnProfile>,
        activeId: String,
        pings: Map<String, Long>,
    ): List<RemoteVpnProfile> {
        val healthy = profiles
            .filter { (pings[it.id] ?: -1L) >= 0L }
            .sortedBy { pings[it.id] ?: Long.MAX_VALUE }
        val unknown = profiles.filter { pings[it.id] == null }
        val failed = profiles.filter { (pings[it.id] ?: 0L) < 0L }
        if (healthy.isEmpty() && unknown.isEmpty()) return activeFirst(profiles, activeId)
        return buildList {
            addAll(healthy)
            addAll(activeFirst(unknown, activeId))
            addAll(activeFirst(failed, activeId))
        }
    }

    /**
     * DNS для самого sing-box.
     *
     * В full-VPN ([viaProxy]) используется DoH по TCP через remote-outbound:
     * запросы не покидают туннель и работают даже без UDP на VPN-сервере.
     * Если приложение подняло локальный [DnsForwarder] (dnsPort > 0), sing-box
     * ходит в 127.0.0.1 — форвардер сам перебирает несколько upstream'ов и умеет
     * failover. Если форвардер не поднялся, остаётся прежний DoH через byedpi:
     * IP-адрес не требует резолвера, а TCP/443 обычно проходит.
     */
    private fun dns(settings: AppSettings, dnsPort: Int, viaProxy: Boolean = false): JSONObject {
        val server = when {
            // В full-VPN DoH идёт через proxy: это TCP, поэтому работает даже
            // там, где VPN-сервер не пропускает UDP, и не даёт DNS утечь наружу.
            viaProxy -> dohServer(settings, "proxy")
            dnsPort > 0 -> JSONObject()
                .put("type", "udp")
                .put("tag", DNS_TAG)
                .put("server", "127.0.0.1")
                .put("server_port", dnsPort)
            else -> dohServer(settings, BYEDPI_TAG)
        }
        return JSONObject()
            .put("strategy", "prefer_ipv4")
            .put("servers", JSONArray().put(server))
    }

    private fun dohServer(settings: AppSettings, detour: String): JSONObject {
        val address = settings.vpnDns
            .split(',', ' ', '\n')
            .map { normalizeServerHost(it) }
            .firstOrNull { isNumericHost(it) }
            ?: DNS_FALLBACK
        return JSONObject()
            .put("type", "https")
            .put("tag", DNS_TAG)
            .put("server", address)
            .put("detour", detour)
    }

    /** IPv6-литералы Java URI может вернуть в скобках; sing-box ждёт без них. */
    internal fun normalizeServerHost(raw: String): String =
        raw.trim().removePrefix("[").removeSuffix("]")

    internal fun isNumericHost(value: String): Boolean {
        if (value.isBlank()) return false
        if (value.contains(':')) {
            // Не любой `host:port`: минимум два двоеточия и только hex/точки.
            return value.count { it == ':' } >= 2 && value.all {
                it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.'
            }
        }
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                (part.toIntOrNull() ?: -1) in 0..255
        }
    }

    private fun outbound(
        profile: RemoteVpnProfile,
        tag: String,
        settings: AppSettings,
        resolvedServers: Map<String, String>,
    ): JSONObject {
        val host = normalizeServerHost(profile.server)
        val resolved = resolvedServers[host]
        val out = JSONObject()
            .put("type", profile.protocol)
            .put("tag", tag)
            .put("server", resolved ?: host)
            .put("server_port", profile.port)
        when (profile.protocol) {
            "vless" -> {
                out.put("uuid", profile.uuid)
                if (profile.flow.isNotBlank()) out.put("flow", profile.flow)
            }
            "trojan" -> out.put("password", profile.password)
            "shadowsocks" -> {
                out.put("method", profile.method)
                out.put("password", profile.password)
            }
            "vmess" -> {
                out.put("uuid", profile.uuid)
                out.put("alter_id", profile.alterId)
                out.put("security", "auto")
            }
            "hysteria2" -> {
                out.put("password", profile.password)
                if (profile.obfs.isNotBlank()) {
                    out.put(
                        "obfs",
                        JSONObject()
                            .put("type", profile.obfs)
                            .put("password", profile.obfsPassword),
                    )
                }
            }
            else -> return out
        }
        if (profile.protocol == "shadowsocks") return out
        if (profile.tls) {
            // Если сервер заменён на IP, SNI больше нельзя брать из адреса:
            // для профилей без явного sni оставляем исходное доменное имя.
            out.put("tls", tls(profile, settings, host.takeIf { resolved != null }))
        }
        // Транспорт не зависит от TLS: VMess/WS без TLS — валидная комбинация,
        // раньше в этом случае терялся ws и соединение шло сырым TCP.
        if (RemoteVpnProfile.transportType(profile) != "tcp") {
            out.put("transport", transport(profile))
        }
        return out
    }

    private fun tls(
        profile: RemoteVpnProfile,
        settings: AppSettings,
        fallbackServerName: String? = null,
    ): JSONObject {
        val tls = JSONObject().put("enabled", true)
        val serverName = profile.sni.ifBlank { fallbackServerName.orEmpty() }
        if (serverName.isNotBlank()) tls.put("server_name", serverName)
        val alpn = profile.alpn.ifEmpty {
            if (RemoteVpnProfile.transportType(profile) == "grpc") listOf("h2") else emptyList()
        }
        if (alpn.isNotEmpty()) tls.put("alpn", JSONArray(alpn))
        // Проверку сертификата отключает только явный глобальный переключатель.
        // allowInsecure=1 из импортированной ссылки/подписки игнорируется: иначе
        // недоверенная подписка могла бы молча включить MITM-режим.
        if (settings.remoteVpnAllowInsecure) {
            tls.put("insecure", true)
        }
        // QUIC в sing-box не умеет uTLS и Reality (поддерживается только ECH).
        // Конфиг с ними проходит `sing-box check`, но каждое соединение падает
        // с «unsupported usage for uTLS» — для Hysteria2/QUIC-транспорта это
        // ломало remote outbound целиком. Fingerprint для QUIC задаёт сам
        // sing-box (у Hysteria2 есть встроенный Chrome-parrot).
        if (!profile.usesQuic) {
            if (profile.reality) {
                tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", profile.fingerprint))
                tls.put(
                    "reality",
                    JSONObject()
                        .put("enabled", true)
                        .put("public_key", profile.publicKey)
                        .put("short_id", profile.shortId),
                )
            } else if (profile.fingerprint.isNotBlank()) {
                tls.put("utls", JSONObject().put("enabled", true).put("fingerprint", profile.fingerprint))
            }
        }
        return tls
    }

    private fun transport(profile: RemoteVpnProfile): JSONObject {
        val type = RemoteVpnProfile.transportType(profile)
        if (type == "tcp") return JSONObject().put("type", "tcp")
        if (type == "ws") {
            val ws = JSONObject().put("type", "ws").put("path", profile.path.ifBlank { "/" })
            val host = effectiveHost(profile)
            if (host.isNotBlank()) {
                ws.put("headers", JSONObject().put("Host", host))
            }
            return ws
        }
        if (type == "grpc") {
            return JSONObject()
                .put("type", "grpc")
                .put("service_name", profile.serviceName.ifBlank { profile.path })
        }
        if (type == "httpupgrade") {
            val upgrade = JSONObject()
                .put("type", "httpupgrade")
                .put("path", profile.path.ifBlank { "/" })
            val host = effectiveHost(profile)
            if (host.isNotBlank()) upgrade.put("host", host)
            return upgrade
        }
        if (type == "http") {
            val http = JSONObject().put("type", "http").put("path", profile.path.ifBlank { "/" })
            val host = effectiveHost(profile)
            if (host.isNotBlank()) http.put("host", JSONArray().put(host))
            return http
        }
        return JSONObject().put("type", type)
    }

    /**
     * HTTP Host для WS/HTTP-транспортов.
     *
     * `server` в конфиге может быть заменён на IP (предварительный резолв), и
     * тогда без явного `host` sing-box отправил бы `Host: <IP>`. Многие
     * WS-серверы проверяют домен, поэтому по умолчанию берём SNI или исходное
     * имя сервера. Явный `host` из ссылки всегда важнее.
     */
    internal fun effectiveHost(profile: RemoteVpnProfile): String =
        profile.host.trim().ifBlank {
            profile.sni.trim().ifBlank { normalizeServerHost(profile.server) }
        }
}
