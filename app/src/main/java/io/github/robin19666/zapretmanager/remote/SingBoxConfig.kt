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
 */
object SingBoxConfig {
    const val LISTEN_PORT = 2080
    const val BYEDPI_PORT = 1080

    fun build(
        context: Context,
        settings: AppSettings,
        profiles: List<RemoteVpnProfile>,
    ): String? {
        if (profiles.isEmpty()) return null
        val domains = selectedDomains(context, settings)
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
        profiles.forEach { profile ->
            val tag = "remote-${profile.id}"
            remoteTags += tag
            outbounds.put(outbound(profile, tag, settings))
        }
        val proxy = if (settings.remoteVpnBalance && remoteTags.size > 1) {
            JSONObject()
                .put("type", "urltest")
                .put("tag", "proxy")
                .put("outbounds", JSONArray(remoteTags))
                .put("interval", "3m")
                .put("tolerance", 50)
        } else {
            val active = settings.remoteVpnActiveId
                .takeIf { id -> remoteTags.any { it == "remote-$id" } }
                ?: profiles.first().id
            JSONObject()
                .put("type", "selector")
                .put("tag", "proxy")
                .put("outbounds", JSONArray(remoteTags))
                .put("default", "remote-$active")
        }
        outbounds.put(proxy)

        val root = JSONObject()
            .put("log", JSONObject().put("level", "warn"))
            .put(
                "inbounds",
                JSONArray().put(
                    JSONObject()
                        .put("type", "socks")
                        .put("tag", "in")
                        .put("listen", "127.0.0.1")
                        .put("listen_port", LISTEN_PORT),
                ),
            )
            .put("outbounds", outbounds)
        val route = JSONObject()
            .put("final", if (settings.remoteVpnAllTraffic) "proxy" else "byedpi")
        if (!settings.remoteVpnAllTraffic && domains.isNotEmpty()) {
            route.put(
                "rules",
                JSONArray().put(
                    JSONObject()
                        .put("domain_suffix", JSONArray(domains))
                        .put("outbound", "proxy"),
                ),
            )
        }
        root.put("route", route)
        return root.toString(2)
    }

    fun selectedDomains(context: Context, settings: AppSettings): List<String> {
        val result = LinkedHashSet<String>()
        settings.remoteVpnServices.split(',', ';', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { id ->
                PerDomain.domainSuffixes(context, id)
                    .map { normalize(it) }
                    .filter { it.isNotEmpty() }
                    .forEach { result += it }
            }
        settings.remoteVpnDomains.split(',', ';', '\n', ' ')
            .map { normalize(it) }
            .filter { it.isNotEmpty() }
            .forEach { result += it }
        return result.toList()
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
            "hysteria2" -> out.put("password", profile.password)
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
