package io.github.robin19666.zapretmanager.remote

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Метаданные подписки: имя, время обновления, трафик и состав профилей. */
data class RemoteVpnSubscription(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val url: String = "",
    val updatedAt: Long = 0L,
    val autoUpdate: Boolean = true,
    val upload: Long = 0L,
    val download: Long = 0L,
    val total: Long = 0L,
    val expireAt: Long = 0L,
    val profileIds: List<String> = emptyList(),
) {
    val used: Long get() = (upload + download).coerceAtLeast(0L)
    val hasTraffic: Boolean get() = total > 0L

    fun toJson(): String = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("url", url)
        put("updatedAt", updatedAt)
        put("autoUpdate", autoUpdate)
        put("upload", upload)
        put("download", download)
        put("total", total)
        put("expireAt", expireAt)
        put("profileIds", JSONArray(profileIds))
    }.toString()

    companion object {
        fun fromJson(raw: String): RemoteVpnSubscription? {
            if (raw.isBlank()) return null
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val url = json.optString("url")
            if (url.isBlank()) return null
            val ids = ArrayList<String>()
            val array = json.optJSONArray("profileIds")
            if (array != null) {
                for (i in 0 until array.length()) {
                    array.optString(i).takeIf { it.isNotBlank() }?.let(ids::add)
                }
            }
            return RemoteVpnSubscription(
                id = json.optString("id").ifBlank { UUID.nameUUIDFromBytes(url.toByteArray()).toString() },
                name = json.optString("name"),
                url = url,
                updatedAt = json.optLong("updatedAt"),
                autoUpdate = json.optBoolean("autoUpdate", true),
                upload = json.optLong("upload"),
                download = json.optLong("download"),
                total = json.optLong("total"),
                expireAt = json.optLong("expireAt"),
                profileIds = ids,
            )
        }
    }
}
