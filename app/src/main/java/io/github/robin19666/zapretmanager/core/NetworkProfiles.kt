package io.github.robin19666.zapretmanager.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Снимок текущей сети: тип, ключ для сопоставления с профилем и подпись для интерфейса. */
data class NetworkSnapshot(
    val kind: String,
    val matchKey: String,
    val label: String,
    val wifiEnabled: Boolean = false,
) {
    val isWifi: Boolean get() = kind == KIND_WIFI
    val isMobile: Boolean get() = kind == KIND_MOBILE

    companion object {
        const val KIND_WIFI = "wifi"
        const val KIND_MOBILE = "mobile"
        const val KIND_NONE = "none"
        const val KIND_DEFAULT = "default"

        /** Общий ключ мобильной сети, когда оператора определить не удалось. */
        const val MOBILE_ANY_KEY = "mobile:*"

        val NONE = NetworkSnapshot(KIND_NONE, "none", "Нет сети")
    }
}

/** Конфигурация под конкретную сеть: Wi-Fi по имени, мобильная по оператору или запасная. */
data class NetworkProfile(
    val id: String,
    val label: String,
    val matchKey: String,
    val kind: String,
    val strategyId: String,
    val customArgs: String = "",
    val tgPort: Int = 1443,
    val tgRoute: String = "cf_proxy_ws",
    val tgMaskingDomain: String = "",
    val vpnMode: String = NetworkVpnMode.KEEP.key,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("matchKey", matchKey)
        put("kind", kind)
        put("strategyId", strategyId)
        put("customArgs", customArgs)
        put("tgPort", tgPort)
        put("tgRoute", tgRoute)
        put("tgMaskingDomain", tgMaskingDomain)
        put("vpnMode", vpnMode)
    }

    companion object {
        fun fromJson(json: JSONObject): NetworkProfile = NetworkProfile(
            id = json.optString("id"),
            label = json.optString("label"),
            matchKey = json.optString("matchKey"),
            kind = json.optString("kind", NetworkSnapshot.KIND_WIFI),
            strategyId = json.optString("strategyId", "general"),
            customArgs = json.optString("customArgs"),
            tgPort = json.optInt("tgPort", 1443),
            tgRoute = json.optString("tgRoute", "cf_proxy_ws"),
            tgMaskingDomain = json.optString("tgMaskingDomain"),
            vpnMode = NetworkVpnMode.from(json.optString("vpnMode")).key,
        )
    }
}

/**
 * Режим «Своего VPN», привязанный к сети.
 *
 * KEEP оставляет VPN-настройки такими, какие они есть сейчас; остальные
 * значения применяются при переключении сети вместе со стратегией DPI.
 */
enum class NetworkVpnMode(val key: String) {
    KEEP("keep"),
    OFF("off"),
    AUTO("auto"),
    SPLIT("split"),
    ALL("all"),
    PER_CONNECTION("per_connection");

    companion object {
        fun from(raw: String): NetworkVpnMode =
            entries.firstOrNull { it.key == raw } ?: KEEP
    }
}

/** Преобразование глобальных VPN-настроек в режим сети и обратно. */
object NetworkVpnModePolicy {
    fun fromSettings(settings: AppSettings): NetworkVpnMode = when {
        !settings.remoteVpnEnabled -> NetworkVpnMode.OFF
        settings.remoteVpnAllTraffic -> NetworkVpnMode.ALL
        settings.remoteVpnPerConnection -> NetworkVpnMode.PER_CONNECTION
        settings.remoteVpnAuto -> NetworkVpnMode.AUTO
        else -> NetworkVpnMode.SPLIT
    }

    fun apply(mode: NetworkVpnMode, settings: AppSettings): AppSettings = when (mode) {
        NetworkVpnMode.KEEP -> settings
        NetworkVpnMode.OFF -> settings.copy(remoteVpnEnabled = false)
        NetworkVpnMode.AUTO -> settings.copy(
            remoteVpnEnabled = true,
            remoteVpnAllTraffic = false,
            remoteVpnAuto = true,
            remoteVpnPerConnection = false,
        )
        NetworkVpnMode.SPLIT -> settings.copy(
            remoteVpnEnabled = true,
            remoteVpnAllTraffic = false,
            remoteVpnAuto = false,
            remoteVpnPerConnection = false,
        )
        NetworkVpnMode.ALL -> settings.copy(
            remoteVpnEnabled = true,
            remoteVpnAllTraffic = true,
            remoteVpnAuto = false,
            remoteVpnPerConnection = false,
        )
        NetworkVpnMode.PER_CONNECTION -> settings.copy(
            remoteVpnEnabled = true,
            remoteVpnAllTraffic = false,
            remoteVpnAuto = false,
            remoteVpnPerConnection = true,
        )
    }

    fun vpnChanged(before: AppSettings, after: AppSettings): Boolean =
        before.remoteVpnEnabled != after.remoteVpnEnabled ||
            before.remoteVpnAllTraffic != after.remoteVpnAllTraffic ||
            before.remoteVpnAuto != after.remoteVpnAuto ||
            before.remoteVpnPerConnection != after.remoteVpnPerConnection
}

object NetworkProfiles {
    private const val FILE_NAME = "network-profiles.json"
    private const val FALLBACK_KEY = "*"

    /** Профили правят и UI, и наблюдатель сети: read-modify-write должен быть атомарным. */
    private val lock = Any()

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun all(context: Context): List<NetworkProfile> = runCatching {
        val target = file(context)
        if (!target.exists()) return emptyList()
        val array = JSONArray(target.readText())
        (0 until array.length()).mapNotNull { index ->
            runCatching { NetworkProfile.fromJson(array.getJSONObject(index)) }.getOrNull()
        }
    }.getOrDefault(emptyList())

    fun save(context: Context, profiles: List<NetworkProfile>) {
        synchronized(lock) {
            runCatching {
                val array = JSONArray()
                profiles.forEach { array.put(it.toJson()) }
                val target = file(context)
                val text = array.toString(2)
                // Атомарная запись: иначе при падении остаётся обрезанный JSON и все профили теряются.
                val temp = File(target.parentFile, "${target.name}.tmp")
                temp.writeText(text)
                if (!temp.renameTo(target)) {
                    target.writeText(text)
                    temp.delete()
                }
            }.onFailure {
                LogBus.w("Профили", "Не удалось сохранить профили сети: ${it.message}")
            }
        }
    }

    fun upsert(context: Context, profile: NetworkProfile) {
        synchronized(lock) {
            val list = all(context).toMutableList()
            val index = list.indexOfFirst { it.id == profile.id }
            if (index >= 0) list[index] = profile else list += profile
            save(context, list)
        }
    }

    fun delete(context: Context, id: String) {
        synchronized(lock) {
            save(context, all(context).filterNot { it.id == id })
        }
    }

    /** Приоритет: точное совпадение сети → запасной мобильный профиль → «*». */
    fun match(profiles: List<NetworkProfile>, snapshot: NetworkSnapshot): NetworkProfile? {
        if (snapshot.kind == NetworkSnapshot.KIND_NONE) return null
        profiles.firstOrNull { it.matchKey == snapshot.matchKey }?.let { return it }
        // Профиль, сохранённый до определения оператора (mobile:*), остаётся
        // запасным для любой мобильной сети: иначе после уточнения MCC/MNC он
        // перестал бы применяться.
        if (snapshot.isMobile) {
            profiles.firstOrNull { it.matchKey == NetworkSnapshot.MOBILE_ANY_KEY }?.let { return it }
        }
        return profiles.firstOrNull { it.matchKey == FALLBACK_KEY || it.kind == NetworkSnapshot.KIND_DEFAULT }
    }

    fun current(context: Context): NetworkProfile? = match(all(context), NetworkInfo.current(context))

    fun profileFor(context: Context, snapshot: NetworkSnapshot): NetworkProfile? =
        match(all(context), snapshot)

    /**
     * Запоминает подобранные параметры для сети: обновляет профиль, а если для этой
     * сети профиля ещё нет — создаёт его. Возвращает профиль или null, когда сети
     * нет вовсе. Так глубокий автоподбор и тест стратегий не теряются при смене
     * Wi-Fi ↔ мобильной сети.
     */
    fun rememberTuning(
        context: Context,
        strategyId: String,
        customArgs: String,
        snapshot: NetworkSnapshot = NetworkInfo.current(context),
    ): NetworkProfile? {
        val profile = tunedProfile(
            existing = match(all(context), snapshot),
            snapshot = snapshot,
            strategyId = strategyId,
            customArgs = customArgs,
            settings = Settings.current(),
        ) ?: return null
        upsert(context, profile)
        LogBus.i("Профили", "Параметры запомнены для «${profile.label}»")
        return profile
    }

    /** Чистая часть [rememberTuning] — покрыта тестами. */
    internal fun tunedProfile(
        existing: NetworkProfile?,
        snapshot: NetworkSnapshot,
        strategyId: String,
        customArgs: String,
        settings: AppSettings,
    ): NetworkProfile? {
        if (snapshot.kind == NetworkSnapshot.KIND_NONE) return null
        if (existing != null) {
            return existing.copy(strategyId = strategyId, customArgs = customArgs)
        }
        return NetworkProfile(
            id = "tuned-" + snapshot.matchKey.hashCode().toUInt().toString(16),
            label = snapshot.label,
            matchKey = snapshot.matchKey,
            kind = snapshot.kind,
            strategyId = strategyId,
            customArgs = customArgs,
            tgPort = settings.tgPort,
            tgRoute = settings.tgRoute,
            tgMaskingDomain = settings.tgMaskingDomain,
            vpnMode = NetworkVpnModePolicy.fromSettings(settings).key,
        )
    }

    fun newProfile(
        snapshot: NetworkSnapshot,
        strategyId: String,
        customArgs: String,
        tgPort: Int,
        tgRoute: String,
        tgMaskingDomain: String,
        vpnMode: String = NetworkVpnMode.KEEP.key,
    ): NetworkProfile = NetworkProfile(
        id = "np-" + System.currentTimeMillis().toString(16),
        label = snapshot.label,
        matchKey = snapshot.matchKey,
        kind = snapshot.kind,
        strategyId = strategyId,
        customArgs = customArgs,
        tgPort = tgPort,
        tgRoute = tgRoute,
        tgMaskingDomain = tgMaskingDomain,
        vpnMode = vpnMode,
    )
}

/** Определение текущей сети без запроса location: SSID, если доступен, иначе шлюз. */
object NetworkInfo {
    fun current(context: Context): NetworkSnapshot {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return NetworkSnapshot.NONE
        val network = cm.activeNetwork ?: return NetworkSnapshot.NONE
        val caps = cm.getNetworkCapabilities(network) ?: return NetworkSnapshot.NONE
        val wifiEnabled = runCatching {
            context.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
        }.getOrDefault(false)

        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            val ssid = wifiSsid(caps)
            val gateway = runCatching {
                cm.getLinkProperties(network)?.routes
                    ?.firstOrNull { it.isDefaultRoute }
                    ?.gateway?.hostAddress
            }.getOrNull()
            val key = when {
                !ssid.isNullOrBlank() -> "wifi:$ssid"
                !gateway.isNullOrBlank() -> "wifi:gw:$gateway"
                else -> "wifi:*"
            }
            val label = when {
                !ssid.isNullOrBlank() -> ssid
                !gateway.isNullOrBlank() -> "Wi-Fi ($gateway)"
                else -> "Wi-Fi"
            }
            return NetworkSnapshot(NetworkSnapshot.KIND_WIFI, key, label, wifiEnabled)
        }

        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            val (key, label) = mobileIdentity(cellularOperator(context))
            return NetworkSnapshot(NetworkSnapshot.KIND_MOBILE, key, label, wifiEnabled)
        }

        return NetworkSnapshot(NetworkSnapshot.KIND_NONE, "none", "Нет сети", wifiEnabled)
    }

    /**
     * Оператор сети, через которую реально идёт трафик.
     *
     * На двухсимочном телефоне берём оператора именно SIM с передачей данных
     * (`getDefaultDataSubscriptionId`), а не «телефонной» по умолчанию — иначе
     * результаты прогона могли попасть не к тому оператору. Если имя пустое
     * (нет регистрации, особенность прошивки), используем MCC/MNC: по нему
     * операторы всё равно различаются.
     */
    private fun cellularOperator(context: Context): String {
        val telephony = context.getSystemService(TelephonyManager::class.java)
        val subscriptionId = runCatching { SubscriptionManager.getDefaultDataSubscriptionId() }.getOrNull()
        if (subscriptionId != null && subscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
            val name = runCatching {
                telephony?.createForSubscriptionId(subscriptionId)?.networkOperatorName
            }.getOrNull()?.trim().orEmpty()
            if (name.isNotEmpty()) return name
        }
        val name = runCatching { telephony?.networkOperatorName }.getOrNull()?.trim().orEmpty()
        if (name.isNotEmpty()) return name
        return runCatching { telephony?.networkOperator }.getOrNull()?.trim().orEmpty()
    }

    /** Ключ и подпись мобильной сети по идентификатору оператора — покрыто тестами. */
    internal fun mobileIdentity(operator: String): Pair<String, String> {
        val clean = operator.trim()
        return if (clean.isEmpty()) {
            NetworkSnapshot.MOBILE_ANY_KEY to "Мобильная сеть"
        } else {
            "mobile:$clean" to "Мобильная сеть ($clean)"
        }
    }

    private fun wifiSsid(caps: NetworkCapabilities): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val info = caps.transportInfo as? WifiInfo ?: return null
        val raw = runCatching { info.ssid }.getOrNull() ?: return null
        val cleaned = raw.trim().trim('"')
        if (cleaned.isBlank()) return null
        if (cleaned.equals("<unknown ssid>", ignoreCase = true)) return null
        if (cleaned.contains("unknown", ignoreCase = true)) return null
        return cleaned
    }
}
