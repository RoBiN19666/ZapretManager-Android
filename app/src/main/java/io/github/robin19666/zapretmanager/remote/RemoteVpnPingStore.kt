package io.github.robin19666.zapretmanager.remote

import org.json.JSONObject

/** Сохраняет последние TCP-пинги, чтобы они не пропадали при уходе с экрана. */
object RemoteVpnPingStore {
    fun decode(raw: String): Map<String, Long> {
        if (raw.isBlank()) return emptyMap()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val result = LinkedHashMap<String, Long>()
        json.keys().forEach { key ->
            if (json.has(key)) result[key] = json.optLong(key, 0L)
        }
        return result
    }

    fun encode(values: Map<String, Long>): String {
        val json = JSONObject()
        values.forEach { (id, ms) -> json.put(id, ms) }
        return json.toString()
    }
}
