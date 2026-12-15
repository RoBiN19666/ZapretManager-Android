package io.github.robin19666.zapretmanager.core

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SplitMode { ALL, EXCLUDE, INCLUDE }

data class AppSettings(
    val strategyId: String = "general",
    val customArgs: String = "",
    /** Разные byedpi-группы для YouTube/Discord/Instagram/Cloudflare. */
    val perDomainEnabled: Boolean = false,
    /** JSON: сеть → сервис → аргументы byedpi. Хранится отдельно для каждого Wi-Fi/оператора. */
    val perDomainConfigs: String = "",
    /** JSON: сеть → дополнительный список (telegram/social/general/türkiye) → режим и аргументы. */
    val perDomainExtraLists: String = "",
    /** При двух сбоях сторожа пробовать следующую стратегию из результатов теста. */
    val autoRotateStrategies: Boolean = true,
    /** Встроенный remote VPN-клиент для доменов, где не помогает desync. */
    val remoteVpnEnabled: Boolean = false,
    /** Показывать «VPN» отдельной вкладкой в нижнем меню. */
    val showVpnInBottomBar: Boolean = false,
    /** JSON-массив RemoteVpnProfile. */
    val remoteVpnProfiles: String = "",
    /** JSON RemoteVpnSubscription: имя, URL, трафик, автообновление. */
    val remoteVpnSubscription: String = "",
    /** JSON id профиля → последний TCP-пинг (мс, -1 = нет ответа). */
    val remoteVpnPings: String = "",
    val remoteVpnActiveId: String = "",
    val remoteVpnBalance: Boolean = false,
    val remoteVpnAllTraffic: Boolean = false,
    /** Сначала byedpi; remote — только если проверка byedpi для сервиса не прошла. */
    val remoteVpnAuto: Boolean = true,
    /** Экспериментально: TCP-роутер пробует byedpi на каждом соединении и откатывается в VPN. */
    val remoteVpnPerConnection: Boolean = false,
    /** CSV идентификаторов сервисов/списков, которые идут через remote VPN. */
    val remoteVpnServices: String = "YouTube,Discord,Instagram,Cloudflare",
    /** CSV дополнительных доменов для remote VPN. */
    val remoteVpnDomains: String = "",
    val remoteVpnAllowInsecure: Boolean = false,
    /** CSV DNS-серверов именно для sing-box (failover через локальный форвардер). */
    val remoteVpnDns: String = "",
    val autostartDpi: Boolean = false,
    val autostartTg: Boolean = false,
    val vpnIpv6: Boolean = false,
    val vpnDns: String = "1.1.1.1",
    val splitMode: SplitMode = SplitMode.ALL,
    val splitApps: Set<String> = emptySet(),
    val tgPort: Int = 1443,
    val tgRoute: String = "cf_proxy_ws",
    val tgMaskingDomain: String = "",
    val tgAutoApply: Boolean = false,
    val tgSecret: String = "",
    val checkUpdatesOnStart: Boolean = true,
    val autoUpdateComponents: Boolean = true,
    val themeMode: String = "system",
    val powerPromptShown: Boolean = false,
    val networkAutoSwitch: Boolean = true,
    val wifiLossDelaySec: Int = 8,
    val accentColor: Long = 0xFFFBBF24,
    /**
     * Цвет фона. 0 — фон подкрашивается акцентом автоматически; иное значение —
     * выбранный пользователем цвет (подмешивается к базовому фону темы).
     */
    val backgroundTint: Long = 0L,
    val amoled: Boolean = false,
    val hostsMode: String = "all",
    val watchdogEnabled: Boolean = false,
    val autostartOnLaunch: Boolean = false,
    val autostartTgOnLaunch: Boolean = false,
    /** Расписание: включать обход DPI только в заданном окне времени. */
    val scheduleEnabled: Boolean = false,
    /** Начало окна в минутах от полуночи. */
    val scheduleFrom: Int = 8 * 60,
    /** Конец окна в минутах от полуночи; меньше начала — окно через полночь. */
    val scheduleTo: Int = 23 * 60,
)

/**
 * Единое хранилище настроек с реактивным потоком.
 * Пишут и интерфейс, и сервисы, поэтому доступ идёт через объект-синглтон.
 */
object Settings {
    private const val FILE = "zm_prefs"
    private lateinit var prefs: SharedPreferences
    private val _state = MutableStateFlow(AppSettings())
    val state: StateFlow<AppSettings> = _state.asStateFlow()

    /**
     * Настройки меняются из UI, сторожа, наблюдателя сети и сервисов — это
     * классический read-modify-write, который без блокировки теряет записи.
     */
    private val lock = Any()

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        reload(context)
    }

    /**
     * Перечитывает настройки из SharedPreferences. Нужно сервисам в отдельных
     * процессах (:tg), которые могут быть переиспользованы системой после
     * остановки и не должны работать со старым снимком настроек.
     */
    fun reload(context: Context) {
        synchronized(lock) {
            prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            _state.value = read()
        }
    }

    fun current(): AppSettings = _state.value

    fun update(transform: (AppSettings) -> AppSettings) {
        synchronized(lock) {
            val next = transform(_state.value)
            _state.value = next
            write(next)
        }
    }

    private fun read(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            strategyId = prefs.getString("strategyId", d.strategyId) ?: d.strategyId,
            customArgs = prefs.getString("customArgs", d.customArgs) ?: d.customArgs,
            perDomainEnabled = prefs.getBoolean("perDomainEnabled", d.perDomainEnabled),
            perDomainConfigs = prefs.getString("perDomainConfigs", d.perDomainConfigs) ?: d.perDomainConfigs,
            perDomainExtraLists = prefs.getString("perDomainExtraLists", d.perDomainExtraLists) ?: d.perDomainExtraLists,
            autoRotateStrategies = prefs.getBoolean("autoRotateStrategies", d.autoRotateStrategies),
            remoteVpnEnabled = prefs.getBoolean("remoteVpnEnabled", d.remoteVpnEnabled),
            showVpnInBottomBar = prefs.getBoolean("showVpnInBottomBar", d.showVpnInBottomBar),
            remoteVpnProfiles = prefs.getString("remoteVpnProfiles", d.remoteVpnProfiles) ?: d.remoteVpnProfiles,
            remoteVpnSubscription = prefs.getString("remoteVpnSubscription", d.remoteVpnSubscription) ?: d.remoteVpnSubscription,
            remoteVpnPings = prefs.getString("remoteVpnPings", d.remoteVpnPings) ?: d.remoteVpnPings,
            remoteVpnActiveId = prefs.getString("remoteVpnActiveId", d.remoteVpnActiveId) ?: d.remoteVpnActiveId,
            remoteVpnBalance = prefs.getBoolean("remoteVpnBalance", d.remoteVpnBalance),
            remoteVpnAllTraffic = prefs.getBoolean("remoteVpnAllTraffic", d.remoteVpnAllTraffic),
            remoteVpnAuto = prefs.getBoolean("remoteVpnAuto", d.remoteVpnAuto),
            remoteVpnPerConnection = prefs.getBoolean("remoteVpnPerConnection", d.remoteVpnPerConnection),
            remoteVpnServices = prefs.getString("remoteVpnServices", d.remoteVpnServices) ?: d.remoteVpnServices,
            remoteVpnDomains = prefs.getString("remoteVpnDomains", d.remoteVpnDomains) ?: d.remoteVpnDomains,
            remoteVpnAllowInsecure = prefs.getBoolean("remoteVpnAllowInsecure", d.remoteVpnAllowInsecure),
            remoteVpnDns = prefs.getString("remoteVpnDns", d.remoteVpnDns) ?: d.remoteVpnDns,
            autostartDpi = prefs.getBoolean("autostartDpi", d.autostartDpi),
            autostartTg = prefs.getBoolean("autostartTg", d.autostartTg),
            vpnIpv6 = prefs.getBoolean("vpnIpv6", d.vpnIpv6),
            vpnDns = prefs.getString("vpnDns", d.vpnDns) ?: d.vpnDns,
            splitMode = runCatching { SplitMode.valueOf(prefs.getString("splitMode", d.splitMode.name)!!) }
                .getOrDefault(d.splitMode),
            splitApps = prefs.getStringSet("splitApps", emptySet())?.toSet() ?: emptySet(),
            tgPort = prefs.getInt("tgPort", d.tgPort),
            tgRoute = prefs.getString("tgRoute", d.tgRoute) ?: d.tgRoute,
            tgMaskingDomain = prefs.getString("tgMaskingDomain", d.tgMaskingDomain) ?: d.tgMaskingDomain,
            tgAutoApply = prefs.getBoolean("tgAutoApply", d.tgAutoApply),
            tgSecret = prefs.getString("tgSecret", d.tgSecret) ?: d.tgSecret,
            themeMode = prefs.getString("themeMode", null)
                ?: if (prefs.contains("themeDark")) {
                    if (prefs.getBoolean("themeDark", true)) "dark" else "light"
                } else {
                    d.themeMode
                },
            checkUpdatesOnStart = prefs.getBoolean("checkUpdatesOnStart", d.checkUpdatesOnStart),
            autoUpdateComponents = prefs.getBoolean("autoUpdateComponents", d.autoUpdateComponents),
            powerPromptShown = prefs.getBoolean("powerPromptShown", d.powerPromptShown),
            networkAutoSwitch = prefs.getBoolean("networkAutoSwitch", d.networkAutoSwitch),
            wifiLossDelaySec = prefs.getInt("wifiLossDelaySec", d.wifiLossDelaySec),
            accentColor = prefs.getLong("accentColor", d.accentColor),
            backgroundTint = prefs.getLong("backgroundTint", d.backgroundTint),
            amoled = prefs.getBoolean("amoled", d.amoled),
            hostsMode = prefs.getString("hostsMode", d.hostsMode) ?: d.hostsMode,
            watchdogEnabled = prefs.getBoolean("watchdogEnabled", d.watchdogEnabled),
            autostartOnLaunch = prefs.getBoolean("autostartOnLaunch", d.autostartOnLaunch),
            autostartTgOnLaunch = prefs.getBoolean("autostartTgOnLaunch", d.autostartTgOnLaunch),
        scheduleEnabled = prefs.getBoolean("scheduleEnabled", d.scheduleEnabled),
        scheduleFrom = prefs.getInt("scheduleFrom", d.scheduleFrom),
        scheduleTo = prefs.getInt("scheduleTo", d.scheduleTo),
        )
    }

    /**
     * Запись идёт двумя пачками:
     *
     * * **движковые** ключи (стратегия, VPN, сплит-туннель, Telegram) читают
     *   процессы `:native` и `:tg` из своего экземпляра SharedPreferences,
     *   поэтому они сохраняются через `commit()` — асинхронная запись могла бы
     *   не успеть до старта сервиса;
     * * **интерфейсные** ключи (тема, акцент, автозапуски, сторож, обновления)
     *   читает только основной процесс, там достаточно `apply()`: он сразу
     *   обновляет in-memory карту, а на диск пишет в фоне и не блокирует
     *   главный поток на каждом тапе по чипу/свитчу.
     */
    private fun write(s: AppSettings) {
        if (!::prefs.isInitialized) return

        // Движковые ключи — синхронно, их читают :native и :tg.
        prefs.edit(commit = true) {
            putString("strategyId", s.strategyId)
            putString("customArgs", s.customArgs)
            putBoolean("perDomainEnabled", s.perDomainEnabled)
            putString("perDomainConfigs", s.perDomainConfigs)
            putString("perDomainExtraLists", s.perDomainExtraLists)
            putBoolean("vpnIpv6", s.vpnIpv6)
            putString("vpnDns", s.vpnDns)
            putString("splitMode", s.splitMode.name)
            putStringSet("splitApps", s.splitApps)
            putString("hostsMode", s.hostsMode)
            putInt("tgPort", s.tgPort)
            putString("tgRoute", s.tgRoute)
            putString("tgMaskingDomain", s.tgMaskingDomain)
            putBoolean("tgAutoApply", s.tgAutoApply)
            putString("tgSecret", s.tgSecret)
            // «Свой VPN» читает процесс :native, поэтому его параметры тоже
            // должны быть на диске до старта сервиса, а не в фоне через apply().
            putBoolean("remoteVpnEnabled", s.remoteVpnEnabled)
            putString("remoteVpnProfiles", s.remoteVpnProfiles)
            putString("remoteVpnActiveId", s.remoteVpnActiveId)
            putBoolean("remoteVpnBalance", s.remoteVpnBalance)
            putBoolean("remoteVpnAllTraffic", s.remoteVpnAllTraffic)
            putBoolean("remoteVpnAuto", s.remoteVpnAuto)
            putBoolean("remoteVpnPerConnection", s.remoteVpnPerConnection)
            putString("remoteVpnServices", s.remoteVpnServices)
            putString("remoteVpnDomains", s.remoteVpnDomains)
            putBoolean("remoteVpnAllowInsecure", s.remoteVpnAllowInsecure)
            putString("remoteVpnDns", s.remoteVpnDns)
        }

        // Интерфейсные и «основной процесс» ключи — асинхронно.
        prefs.edit {
            putBoolean("autostartDpi", s.autostartDpi)
            putBoolean("autoRotateStrategies", s.autoRotateStrategies)
            putBoolean("showVpnInBottomBar", s.showVpnInBottomBar)
            putString("remoteVpnSubscription", s.remoteVpnSubscription)
            putString("remoteVpnPings", s.remoteVpnPings)
            putBoolean("autostartTg", s.autostartTg)
            putString("themeMode", s.themeMode)
            putBoolean("themeDark", s.themeMode == "dark")
            putBoolean("checkUpdatesOnStart", s.checkUpdatesOnStart)
            putBoolean("autoUpdateComponents", s.autoUpdateComponents)
            putBoolean("powerPromptShown", s.powerPromptShown)
            putBoolean("networkAutoSwitch", s.networkAutoSwitch)
            putInt("wifiLossDelaySec", s.wifiLossDelaySec)
            putLong("accentColor", s.accentColor)
            putLong("backgroundTint", s.backgroundTint)
            putBoolean("amoled", s.amoled)
            putBoolean("watchdogEnabled", s.watchdogEnabled)
            putBoolean("autostartOnLaunch", s.autostartOnLaunch)
            putBoolean("autostartTgOnLaunch", s.autostartTgOnLaunch)
            putBoolean("scheduleEnabled", s.scheduleEnabled)
            putInt("scheduleFrom", s.scheduleFrom)
            putInt("scheduleTo", s.scheduleTo)
        }
    }

    /**
     * Обновляет только MTProto-секрет. Раньше :tg вызывал общий [update] и
     * записывал весь свой устаревший снимок настроек: это могло затереть
     * профили VPN и другие поля, изменённые в UI уже после старта сервиса.
     */
    fun setTgSecret(secret: String) {
        synchronized(lock) {
            if (!::prefs.isInitialized) return
            if (_state.value.tgSecret == secret) return
            _state.value = _state.value.copy(tgSecret = secret)
            prefs.edit(commit = true) { putString("tgSecret", secret) }
        }
    }
}
