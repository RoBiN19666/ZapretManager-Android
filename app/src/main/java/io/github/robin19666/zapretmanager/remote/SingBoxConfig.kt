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
    private const val DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204"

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
    ): String? {
        val usable = profiles.filter { it.supportedBySingBox }
        if (usable.isEmpty()) return null
        val groups = if (settings.remoteVpnAuto && !settings.remoteVpnAllTraffic) {
            routeGroups(context, settings)
        } else {
            emptyList()
        }
        val outbounds = JSONArray()
        outbounds.put(
            JSONObject()
                .put("type", "socks")
                .put("tag", "byedpi")
                .put("server", "127.0.0.1")
                .put("server_port", BYEDPI_PORT)
                .put("version", "5"),
        )
        val remoteTags = ArrayList<String>()
        usable.forEach { profile ->
            val tag = "remote-${profile.id}"
            remoteTags += tag
            outbounds.put(outbound(profile, tag, settings))
        }
        val proxy = if (settings.remoteVpnBalance && remoteTags.size > 1) {
            JSONObject()
                .put("type", "urltest")
                .put("tag", "proxy")
                .put("outbounds", JSONArray(remoteTags))
                .put("url", DEFAULT_TEST_URL)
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
        // DNS всегда через byedpi: часть VPN-серверов не умеет UDP, и тогда
        // «весь трафик через VPN» оставлял устройство без DNS.
        rules.put(
            JSONObject()
                .put("port", 53)
                .put("outbound", "byedpi"),
        )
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

        val root = JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put(
                "inbounds",
                JSONArray().put(
                    JSONObject()
                        .put("type", "socks")
                        .put("tag", "in")
                        .put("listen", "127.0.0.1")
                        .put("listen_port", listenPort),
                ),
            )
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
    ): String? {
        val usable = profiles.filter { it.supportedBySingBox }
        if (usable.isEmpty()) return null
        val outbounds = JSONArray()
        val remoteTags = ArrayList<String>()
        usable.forEach { profile ->
            val tag = "remote-${profile.id}"
            remoteTags += tag
            outbounds.put(outbound(profile, tag, settings))
        }
        val proxy = if (settings.remoteVpnBalance && remoteTags.size > 1) {
            JSONObject()
                .put("type", "urltest")
                .put("tag", "proxy")
                .put("outbounds", JSONArray(remoteTags))
                .put("url", DEFAULT_TEST_URL)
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
        return JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put(
                "inbounds",
                JSONArray().put(
                    JSONObject()
                        .put("type", "socks")
                        .put("tag", "in")
                        .put("listen", "127.0.0.1")
                        .put("listen_port", listenPort),
                ),
            )
            .put("outbounds", outbounds)
            .put("route", JSONObject().put("final", "proxy"))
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

    private fun outbound(
        profile: RemoteVpnProfile,
        tag: String,
        settings: AppSettings,
    ): JSONObject {
        val out = JSONObject()
            .put("type", profile.protocol)
            .put("tag", tag)
            .put("server", profile.server)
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
            out.put("tls", tls(profile, settings))
            if (profile.transport.ifBlank { "tcp" } != "tcp") {
                out.put("transport", transport(profile))
            }
        }
        return out
    }

    private fun tls(profile: RemoteVpnProfile, settings: AppSettings): JSONObject {
        val tls = JSONObject().put("enabled", true)
        if (profile.sni.isNotBlank()) tls.put("server_name", profile.sni)
        val alpn = profile.alpn.ifEmpty {
            if (profile.transport.equals("grpc", true)) listOf("h2") else emptyList()
        }
        if (alpn.isNotEmpty()) tls.put("alpn", JSONArray(alpn))
        // Ссылка сама по себе не может отключить проверку сертификата:
        // только явный переключатель в настройках.
        if (settings.remoteVpnAllowInsecure) {
            tls.put("insecure", true)
        }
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
        return tls
    }

    private fun transport(profile: RemoteVpnProfile): JSONObject {
        val type = profile.transport.ifBlank { "tcp" }
        if (type == "tcp") return JSONObject().put("type", "tcp")
        if (type == "ws" || type == "websocket") {
            val ws = JSONObject().put("type", "ws").put("path", profile.path.ifBlank { "/" })
            if (profile.host.isNotBlank()) {
                ws.put("headers", JSONObject().put("Host", profile.host))
            }
            return ws
        }
        if (type == "grpc") {
            return JSONObject()
                .put("type", "grpc")
                .put("service_name", profile.serviceName.ifBlank { profile.path })
        }
        if (type == "http") {
            return JSONObject().put("type", "http").put("path", profile.path.ifBlank { "/" })
        }
        return JSONObject().put("type", type)
    }
}
