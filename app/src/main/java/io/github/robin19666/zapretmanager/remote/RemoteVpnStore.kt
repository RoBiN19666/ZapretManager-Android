package io.github.robin19666.zapretmanager.remote

import org.json.JSONArray
import org.json.JSONObject

/** Хранение профилей remote VPN в строке настроек. */
object RemoteVpnStore {
    private const val MAX_PROFILES = 30

    fun profiles(json: String): List<RemoteVpnProfile> {
        if (json.isBlank()) return emptyList()
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val result = ArrayList<RemoteVpnProfile>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            RemoteVpnProfile.fromJson(item)?.let { profile ->
                if (result.none { it.id == profile.id }) result += profile
            }
        }
        return result
    }

    fun save(profiles: List<RemoteVpnProfile>): String {
        val array = JSONArray()
        profiles.take(MAX_PROFILES).forEach { array.put(it.toJson()) }
        return array.toString()
    }

    fun addLink(json: String, link: String): Pair<String, RemoteVpnProfile?> {
        val profile = RemoteVpnProfile.parseLink(link) ?: return json to null
        val current = profiles(json)
        if (current.any { it.id == profile.id }) return json to profile
        return save((current + profile).take(MAX_PROFILES)) to profile
    }

    fun addAll(json: String, links: List<RemoteVpnProfile>): Pair<String, Int> {
        if (links.isEmpty()) return json to 0
        val current = profiles(json).toMutableList()
        var added = 0
        links.forEach { profile ->
            if (current.size < MAX_PROFILES && current.none { it.id == profile.id }) {
                current += profile
                added++
            }
        }
        return save(current.take(MAX_PROFILES)) to added
    }

    fun remove(json: String, id: String): String = save(profiles(json).filterNot { it.id == id })

    fun active(json: String, activeId: String): RemoteVpnProfile? {
        val list = profiles(json)
        return list.firstOrNull { it.id == activeId } ?: list.firstOrNull()
    }

    fun update(json: String, profile: RemoteVpnProfile): String =
        save(profiles(json).map { if (it.id == profile.id) profile else it })

    fun merge(json: String, profile: RemoteVpnProfile): String {
        val current = profiles(json)
        return if (current.any { it.id == profile.id }) {
            save(current.map { if (it.id == profile.id) profile else it })
        } else {
            save(current + profile)
        }
    }

    fun summary(profile: RemoteVpnProfile): String = profile.summary

    fun toJson(profile: RemoteVpnProfile): JSONObject = profile.toJson()
}
