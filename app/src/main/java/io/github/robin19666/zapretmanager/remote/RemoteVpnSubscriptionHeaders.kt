package io.github.robin19666.zapretmanager.remote

import java.util.Base64

/** Разбор заголовков подписки, которые отдают панели (subscription-userinfo, profile-title). */
object RemoteVpnSubscriptionHeaders {
    data class Traffic(
        val upload: Long = 0L,
        val download: Long = 0L,
        val total: Long = 0L,
        val expireAt: Long = 0L,
    )

    fun traffic(raw: String?): Traffic {
        if (raw.isNullOrBlank()) return Traffic()
        val values = raw.split(';')
            .mapNotNull { part ->
                val key = part.substringBefore('=').trim().lowercase()
                val value = part.substringAfter('=', "").trim().toLongOrNull()
                if (key.isBlank() || value == null) null else key to value
            }
            .toMap()
        return Traffic(
            upload = values["upload"] ?: 0L,
            download = values["download"] ?: 0L,
            total = values["total"] ?: 0L,
            expireAt = values["expire"] ?: 0L,
        )
    }

    fun title(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isBlank()) return ""
        val body = value.removePrefix("base64:").trim()
        val decoded = runCatching {
            String(Base64.getMimeDecoder().decode(body), Charsets.UTF_8).trim()
        }.getOrNull()
        return if (!decoded.isNullOrBlank() && decoded.all { it.isLetterOrDigit() || it in " ._-—()" }) {
            decoded
        } else {
            value
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0"
        val units = arrayOf("Б", "КБ", "МБ", "ГБ", "ТБ")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024 && index < units.lastIndex) {
            value /= 1024
            index++
        }
        return if (index == 0) {
            "${value.toLong()} ${units[index]}"
        } else {
            String.format(java.util.Locale.US, "%.1f %s", value, units[index])
        }
    }
}
