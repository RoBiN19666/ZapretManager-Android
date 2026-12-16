package io.github.robin19666.zapretmanager.remote

import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.UUID
import org.json.JSONObject

/**
 * Один сервер remote VPN. Поддерживаются ссылки, которые понимает sing-box:
 * VLESS (TLS/Reality), Trojan, Shadowsocks, VMess, Hysteria2.
 *
 * Секреты не логируются. ID детерминированный: одна и та же ссылка при повторном
 * импорте не создаёт дубль.
 */
data class RemoteVpnProfile(
    val id: String,
    val name: String,
    val protocol: String,
    val server: String,
    val port: Int,
    val uuid: String = "",
    val password: String = "",
    val method: String = "",
    val alterId: Int = 0,
    val tls: Boolean = true,
    val reality: Boolean = false,
    val sni: String = "",
    val fingerprint: String = "chrome",
    val publicKey: String = "",
    val shortId: String = "",
    val transport: String = "tcp",
    val path: String = "",
    val host: String = "",
    val serviceName: String = "",
    val flow: String = "",
    val alpn: List<String> = emptyList(),
    val obfs: String = "",
    val obfsPassword: String = "",
) {
    val summary: String get() = "$protocol · $server:$port"

    /**
     * sing-box 1.14 не умеет XHTTP/KCP-транспорты Xray и не знает «raw»/«gun»
     * (это псевдонимы tcp/grpc). Один такой профиль в подписке ломал весь
     * конфиг: `sing-box check` падал, и VPN не поднимался ни для одного сервера.
     * Поэтому в outbounds попадают только заведомо известные транспорты, а
     * псевдонимы нормализуются в [transportType].
     */
    val supportedBySingBox: Boolean
        get() {
            val kind = transportType(this)
            if (kind !in SUPPORTED_TRANSPORTS) return false
            if (kind == "quic" && !tls) return false
            return true
        }

    /**
     * Outbound поверх QUIC. sing-box 1.14 для QUIC поддерживает только ECH из
     * Custom TLS: `tls.utls` и `tls.reality` в таком outbound проходят
     * `sing-box check`, но ломают каждое соединение в рантайме ошибкой
     * «unsupported usage for uTLS». Hysteria2 всегда QUIC, плюс QUIC бывает
     * транспортом VLESS/VMess/Trojan.
     */
    val usesQuic: Boolean
        get() = protocol == "hysteria2" ||
            protocol == "hysteria" ||
            protocol == "tuic" ||
            transportType(this) == "quic"

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("protocol", protocol)
        put("server", server)
        put("port", port)
        put("uuid", uuid)
        put("password", password)
        put("method", method)
        put("alterId", alterId)
        put("tls", tls)
        put("reality", reality)
        put("sni", sni)
        put("fingerprint", fingerprint)
        put("publicKey", publicKey)
        put("shortId", shortId)
        put("transport", transport)
        put("path", path)
        put("host", host)
        put("serviceName", serviceName)
        put("flow", flow)
        put("alpn", alpn.joinToString(","))
        put("obfs", obfs)
        put("obfsPassword", obfsPassword)
    }

    companion object {
        private val SUPPORTED_TRANSPORTS = setOf("tcp", "ws", "grpc", "http", "httpupgrade", "quic")
        /** Защита от гигантской подписки/вставки: хранить больше всё равно нельзя. */
        internal const val MAX_IMPORT_PROFILES = 200

        /** Приводит псевдонимы Xray к именам транспортов sing-box. */
        fun transportType(profile: RemoteVpnProfile): String =
            when (val raw = profile.transport.trim().lowercase()) {
                "", "tcp", "raw", "none" -> "tcp"
                "websocket" -> "ws"
                "gun" -> "grpc"
                else -> raw
            }

        fun fromJson(json: JSONObject): RemoteVpnProfile? {
            val protocol = json.optString("protocol")
            val server = json.optString("server")
            val port = json.optInt("port")
            if (protocol.isBlank() || server.isBlank() || port !in 1..65535) return null
            return RemoteVpnProfile(
                id = json.optString("id").ifBlank { UUID.randomUUID().toString() },
                name = json.optString("name").ifBlank { "$server:$port" },
                protocol = protocol,
                server = server,
                port = port,
                uuid = json.optString("uuid"),
                password = json.optString("password"),
                method = json.optString("method"),
                alterId = json.optInt("alterId"),
                tls = json.optBoolean("tls", true),
                reality = json.optBoolean("reality"),
                sni = json.optString("sni"),
                fingerprint = json.optString("fingerprint", "chrome"),
                publicKey = json.optString("publicKey"),
                shortId = json.optString("shortId"),
                transport = json.optString("transport", "tcp"),
                path = json.optString("path"),
                host = json.optString("host"),
                serviceName = json.optString("serviceName"),
                flow = json.optString("flow"),
                alpn = json.optString("alpn").split(',', ' ', '\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() },
                obfs = json.optString("obfs"),
                obfsPassword = json.optString("obfsPassword"),
            )
        }

        fun parseLink(raw: String): RemoteVpnProfile? {
            val link = raw.trim()
            if (link.isEmpty()) return null
            return when {
                link.startsWith("vless://", true) -> parseVless(link)
                link.startsWith("trojan://", true) -> parseTrojan(link)
                link.startsWith("ss://", true) -> parseShadowsocks(link)
                link.startsWith("vmess://", true) -> parseVmess(link)
                link.startsWith("hysteria2://", true) || link.startsWith("hy2://", true) ->
                    parseHysteria2(link)
                else -> null
            }
        }

        /** Несколько ссылок: по одной на строку; пустые и мусорные строки пропускаются. */
        fun parseLinks(text: String): List<RemoteVpnProfile> = text.lineSequence()
            .map { it.trim() }
            .filter { it.contains("://") }
            .mapNotNull { parseLink(it) }
            .distinctBy { it.id }
            .take(MAX_IMPORT_PROFILES)
            .toList()

        fun parseSubscription(text: String): List<RemoteVpnProfile> {
            var body = text.trim()
            if (body.isEmpty()) return emptyList()
            if (!body.contains("://")) {
                // Подписки бывают в standard и URL-safe base64, иногда без padding.
                body = decodeBase64(body) ?: body
            }
            val parsed = body.lineSequence()
                .map { it.trim() }
                .filter { it.contains("://") }
                .mapNotNull { parseLink(it) }
                .distinctBy { it.id }
                .take(MAX_IMPORT_PROFILES)
                .toList()
            if (parsed.isNotEmpty()) return parsed
            return parseLinks(body)
        }

        private fun parseVless(link: String): RemoteVpnProfile? {
            val uri = runCatching { URI(link) }.getOrNull() ?: return null
            val uuid = uri.userInfo?.substringBefore(':') ?: return null
            val host = uri.host ?: return null
            val port = uri.port.takeIf { it in 1..65535 } ?: return null
            val q = query(uri)
            val security = q["security"].orEmpty()
            val reality = security.equals("reality", true)
            val tls = reality || security.equals("tls", true)
            if (!tls) return null
            val network = q["type"].orEmpty().ifBlank { "tcp" }
            val path = q["path"].orEmpty()
            val hostHeader = q["host"].orEmpty()
            val serviceName = q["serviceName"].orEmpty()
            val profile = RemoteVpnProfile(
                id = stableId(link),
                name = nameOf(uri, host, port),
                protocol = "vless",
                server = host,
                port = port,
                uuid = uuid,
                tls = true,
                reality = reality,
                sni = q["sni"].orEmpty().ifBlank { hostHeader.ifBlank { host } },
                fingerprint = q["fp"].orEmpty().ifBlank { "chrome" },
                publicKey = q["pbk"].orEmpty(),
                shortId = q["sid"].orEmpty(),
                transport = network,
                path = path,
                host = hostHeader,
                serviceName = serviceName,
                flow = q["flow"].orEmpty(),
                alpn = alpn(q),
            )
            if (reality && profile.publicKey.isBlank()) return null
            return profile
        }

        private fun parseTrojan(link: String): RemoteVpnProfile? {
            val uri = runCatching { URI(link) }.getOrNull() ?: return null
            val password = uri.userInfo ?: return null
            val host = uri.host ?: return null
            val port = uri.port.takeIf { it in 1..65535 } ?: return null
            val q = query(uri)
            return RemoteVpnProfile(
                id = stableId(link),
                name = nameOf(uri, host, port),
                protocol = "trojan",
                server = host,
                port = port,
                password = password,
                tls = true,
                sni = q["sni"].orEmpty().ifBlank { q["host"].orEmpty().ifBlank { host } },
                fingerprint = q["fp"].orEmpty().ifBlank { "chrome" },
                transport = q["type"].orEmpty().ifBlank { "tcp" },
                path = q["path"].orEmpty(),
                host = q["host"].orEmpty(),
                serviceName = q["serviceName"].orEmpty(),
                alpn = alpn(q),
            )
        }

        private fun parseShadowsocks(link: String): RemoteVpnProfile? {
            val body = link.removePrefix("ss://").substringBefore('#').trim()
            val name = fragment(link)
            val decoded = if (body.contains('@')) {
                val userInfo = body.substringBefore('@')
                val hostPart = body.substringAfter('@')
                val user = decodeBase64(userInfo) ?: return null
                "$user@$hostPart"
            } else {
                decodeBase64(body) ?: return null
            }
            val userInfo = decoded.substringBefore('@')
            val hostPort = decoded.substringAfter('@')
            val method = userInfo.substringBefore(':', missingDelimiterValue = "")
            val password = userInfo.substringAfter(':', missingDelimiterValue = "")
            if (method.isBlank() || password.isEmpty()) return null
            val host = hostPort.substringBeforeLast(':').trim('[', ']')
            val port = hostPort.substringAfterLast(':').toIntOrNull() ?: return null
            if (host.isBlank() || port !in 1..65535) return null
            return RemoteVpnProfile(
                id = stableId(link),
                name = name.ifBlank { "$host:$port" },
                protocol = "shadowsocks",
                server = host,
                port = port,
                password = password,
                method = method,
                tls = false,
            )
        }

        private fun parseVmess(link: String): RemoteVpnProfile? {
            val raw = decodeBase64(link.removePrefix("vmess://").substringBefore('#')) ?: return null
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val host = json.optString("add")
            val port = json.optInt("port")
            val uuid = json.optString("id")
            if (host.isBlank() || port !in 1..65535 || uuid.isBlank()) return null
            val tls = json.optString("tls").equals("tls", true)
            return RemoteVpnProfile(
                id = stableId(link),
                name = json.optString("ps").ifBlank { "$host:$port" },
                protocol = "vmess",
                server = host,
                port = port,
                uuid = uuid,
                alterId = json.optInt("aid"),
                tls = tls,
                sni = json.optString("sni").ifBlank { json.optString("host") },
                transport = json.optString("net").ifBlank { "tcp" },
                path = json.optString("path"),
                host = json.optString("host"),
                serviceName = json.optString("path"),
                alpn = json.optString("alpn").split(',', ' ')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() },
            )
        }

        private fun parseHysteria2(link: String): RemoteVpnProfile? {
            val uri = runCatching { URI(link) }.getOrNull() ?: return null
            val password = uri.userInfo ?: return null
            val host = uri.host ?: return null
            val port = uri.port.takeIf { it in 1..65535 } ?: return null
            val q = query(uri)
            return RemoteVpnProfile(
                id = stableId(link),
                name = nameOf(uri, host, port),
                protocol = "hysteria2",
                server = host,
                port = port,
                password = password,
                tls = true,
                sni = q["sni"].orEmpty().ifBlank { host },
                alpn = alpn(q),
                obfs = q["obfs"].orEmpty(),
                obfsPassword = q["obfs-password"].orEmpty(),
            )
        }

        private fun query(uri: URI): Map<String, String> {
            val raw = uri.rawQuery ?: return emptyMap()
            return raw.split('&').mapNotNull { part ->
                if (part.isBlank()) return@mapNotNull null
                val key = part.substringBefore('=').let(::decode)
                val value = part.substringAfter('=', "").let(::decode)
                key to value
            }.toMap()
        }

        private fun decode(value: String): String =
            // '+' в query — литеральный плюс, а не пробел: URLDecoder превращает
            // его в пробел и может испортить base64 Reality-ключа.
            runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }
                .getOrDefault(value)

        private fun alpn(q: Map<String, String>): List<String> =
            q["alpn"].orEmpty()
                .split(',', ' ')
                .map { it.trim() }
                .filter { it.isNotEmpty() }

        private fun nameOf(uri: URI, host: String, port: Int): String =
            fragment(uri.toString()).ifBlank { "$host:$port" }

        private fun fragment(link: String): String {
            val raw = link.substringAfter('#', "")
            return decode(raw).trim()
        }

        private fun stableId(link: String): String =
            UUID.nameUUIDFromBytes(link.trim().toByteArray()).toString()

        private fun decodeBase64(raw: String): String? = runCatching {
            val normalized = raw.filterNot { it.isWhitespace() }
                .replace('-', '+')
                .replace('_', '/')
            val padded = normalized + "=".repeat((4 - normalized.length % 4) % 4)
            String(Base64.getMimeDecoder().decode(padded), Charsets.UTF_8)
        }.getOrNull()
    }
}
