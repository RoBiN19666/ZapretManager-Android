package io.github.robin19666.zapretmanager.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import io.github.robin19666.zapretmanager.byedpi.Autotuner
import io.github.robin19666.zapretmanager.byedpi.DpiEngine
import io.github.robin19666.zapretmanager.byedpi.PerDomain
import io.github.robin19666.zapretmanager.byedpi.Strategies
import io.github.robin19666.zapretmanager.byedpi.Strategy
import io.github.robin19666.zapretmanager.byedpi.StrategyTester
import io.github.robin19666.zapretmanager.core.EnginePhase
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.NetworkInfo
import io.github.robin19666.zapretmanager.remote.RemoteVpnPingStore
import io.github.robin19666.zapretmanager.remote.RemoteVpnProfile
import io.github.robin19666.zapretmanager.remote.RemoteVpnStore
import io.github.robin19666.zapretmanager.remote.RemoteVpnSubscription
import java.util.UUID
import io.github.robin19666.zapretmanager.core.Settings
import io.github.robin19666.zapretmanager.core.UpdateManager
import io.github.robin19666.zapretmanager.tgproxy.TgProxyController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class ZmViewModel(application: Application) : AndroidViewModel(application) {

    val settings = Settings.state
    val dpi = DpiEngine.state
    val tg = TgProxyController.state
    val logs = LogBus.lines
    val updates = UpdateManager.state

    private val _strategies = MutableStateFlow<List<Strategy>>(emptyList())
    val strategies = _strategies.asStateFlow()

    init {
        refreshStrategies()
    }

    fun refreshStrategies() {
        _strategies.value = Strategies.all(getApplication())
    }

    fun selectStrategy(id: String) {
        // Выбор готовой стратегии должен выключать свои аргументы: иначе они
        // остаются приоритетнее (так строится командная строка для byedpi), и
        // выбранный пресет молча перестаёт применяться.
        Settings.update { it.copy(strategyId = id, customArgs = "") }
        restartIfRunning()
    }

    fun setCustomArgs(args: String) {
        Settings.update { it.copy(customArgs = args) }
        restartIfRunning()
    }

    /** Включает/выключает разные стратегии по сервисам для текущей сети. */
    fun setPerDomainEnabled(enabled: Boolean) {
        Settings.update { it.copy(perDomainEnabled = enabled) }
        restartIfRunning()
    }

    /**
     * Собирает per-domain конфигурацию из последних результатов теста/автоподбора
     * и запоминает её для текущей сети. Возвращает карту «сервис → аргументы».
     */
    fun applyPerDomainConfig(): Map<String, String>? {
        val config = PerDomain.bestConfig(
            test = StrategyTester.state.value.results,
            auto = Autotuner.state.value.results,
        )
        if (config.isEmpty()) return null
        val key = NetworkInfo.current(getApplication()).matchKey
        val json = PerDomain.saveForNetwork(
            json = Settings.current().perDomainConfigs,
            networkKey = key,
            config = config,
        )
        Settings.update { it.copy(perDomainEnabled = true, perDomainConfigs = json) }
        restartIfRunning()
        return config
    }

    fun setAutoRotateStrategies(enabled: Boolean) {
        Settings.update { it.copy(autoRotateStrategies = enabled) }
    }

    fun addRemoteLink(link: String): RemoteVpnProfile? {
        val current = Settings.current()
        val (json, profile) = RemoteVpnStore.addLink(current.remoteVpnProfiles, link)
        if (profile == null) return null
        Settings.update {
            it.copy(
                remoteVpnProfiles = json,
                remoteVpnActiveId = it.remoteVpnActiveId.ifBlank { profile.id },
            )
        }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
        return profile
    }

    fun addRemoteProfiles(profiles: List<RemoteVpnProfile>): Int {
        val current = Settings.current()
        val (json, added) = RemoteVpnStore.addAll(current.remoteVpnProfiles, profiles)
        if (added == 0) return 0
        val first = RemoteVpnStore.profiles(json).firstOrNull()
        Settings.update {
            it.copy(
                remoteVpnProfiles = json,
                remoteVpnActiveId = it.remoteVpnActiveId.ifBlank { first?.id.orEmpty() },
            )
        }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
        return added
    }

    fun applyRemoteSubscription(
        url: String,
        name: String,
        profiles: List<RemoteVpnProfile>,
        upload: Long = 0L,
        download: Long = 0L,
        total: Long = 0L,
        expireAt: Long = 0L,
    ) {
        if (profiles.isEmpty()) return
        val current = Settings.current()
        val old = RemoteVpnSubscription.fromJson(current.remoteVpnSubscription)
        val oldIds = old?.profileIds?.toSet().orEmpty()
        val manual = RemoteVpnStore.profiles(current.remoteVpnProfiles).filterNot { it.id in oldIds }
        val (json, _) = RemoteVpnStore.addAll(RemoteVpnStore.save(manual), profiles)
        val all = RemoteVpnStore.profiles(json)
        val ids = profiles.map { it.id }.filter { id -> all.any { it.id == id } }
        val active = current.remoteVpnActiveId
            .takeIf { id -> all.any { it.id == id } }
            ?: ids.firstOrNull()
            ?: all.firstOrNull()?.id.orEmpty()
        val subscription = RemoteVpnSubscription(
            id = old?.id ?: UUID.nameUUIDFromBytes(url.toByteArray()).toString(),
            name = name.ifBlank { old?.name.orEmpty() },
            url = url,
            updatedAt = System.currentTimeMillis(),
            autoUpdate = old?.autoUpdate ?: true,
            upload = upload,
            download = download,
            total = total,
            expireAt = expireAt,
            profileIds = ids,
        )
        Settings.update {
            it.copy(
                remoteVpnProfiles = json,
                remoteVpnSubscription = subscription.toJson(),
                remoteVpnActiveId = active,
            )
        }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun saveRemotePing(id: String, ms: Long) {
        val current = Settings.current()
        val values = RemoteVpnPingStore.decode(current.remoteVpnPings).toMutableMap()
        values[id] = ms
        Settings.update { it.copy(remoteVpnPings = RemoteVpnPingStore.encode(values)) }
    }

    fun setRemoteSubscriptionAutoUpdate(enabled: Boolean) {
        val current = Settings.current()
        val subscription = RemoteVpnSubscription.fromJson(current.remoteVpnSubscription) ?: return
        Settings.update {
            it.copy(remoteVpnSubscription = subscription.copy(autoUpdate = enabled).toJson())
        }
    }

    fun renameRemoteSubscription(name: String) {
        val current = Settings.current()
        val subscription = RemoteVpnSubscription.fromJson(current.remoteVpnSubscription) ?: return
        Settings.update {
            it.copy(remoteVpnSubscription = subscription.copy(name = name.trim().take(80)).toJson())
        }
    }

    fun deleteRemoteSubscription() {
        val current = Settings.current()
        val subscription = RemoteVpnSubscription.fromJson(current.remoteVpnSubscription) ?: return
        val ids = subscription.profileIds.toSet()
        val remaining = RemoteVpnStore.profiles(current.remoteVpnProfiles)
            .filterNot { it.id in ids }
        val json = RemoteVpnStore.save(remaining)
        Settings.update {
            it.copy(
                remoteVpnProfiles = json,
                remoteVpnSubscription = "",
                remoteVpnActiveId = remaining.firstOrNull()?.id.orEmpty(),
            )
        }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun removeRemoteProfile(id: String) {
        val current = Settings.current()
        val json = RemoteVpnStore.remove(current.remoteVpnProfiles, id)
        val active = RemoteVpnStore.profiles(json).firstOrNull()?.id.orEmpty()
        Settings.update {
            it.copy(
                remoteVpnProfiles = json,
                remoteVpnActiveId = if (it.remoteVpnActiveId == id) active else it.remoteVpnActiveId,
            )
        }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun setRemoteActive(id: String) {
        Settings.update { it.copy(remoteVpnActiveId = id) }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun setShowVpnInBottomBar(enabled: Boolean) {
        Settings.update { it.copy(showVpnInBottomBar = enabled) }
    }

    fun setRemoteVpnEnabled(enabled: Boolean) {
        Settings.update { it.copy(remoteVpnEnabled = enabled) }
        restartIfRunning()
    }

    fun setRemoteServices(csv: String) {
        Settings.update { it.copy(remoteVpnServices = csv) }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun setRemoteDomains(text: String) {
        Settings.update { it.copy(remoteVpnDomains = text) }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun setRemoteBalance(enabled: Boolean) {
        Settings.update { it.copy(remoteVpnBalance = enabled) }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun setRemoteAllTraffic(enabled: Boolean) {
        Settings.update { it.copy(remoteVpnAllTraffic = enabled) }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun setRemoteAuto(enabled: Boolean) {
        Settings.update { it.copy(remoteVpnAuto = enabled) }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun setRemotePerConnection(enabled: Boolean) {
        Settings.update { it.copy(remoteVpnPerConnection = enabled) }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun renameRemoteProfile(id: String, name: String) {
        val trimmed = name.trim().take(60)
        if (trimmed.isEmpty()) return
        val current = Settings.current()
        val profile = RemoteVpnStore.profiles(current.remoteVpnProfiles)
            .firstOrNull { it.id == id } ?: return
        Settings.update {
            it.copy(remoteVpnProfiles = RemoteVpnStore.merge(it.remoteVpnProfiles, profile.copy(name = trimmed)))
        }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    fun setRemoteAllowInsecure(enabled: Boolean) {
        Settings.update { it.copy(remoteVpnAllowInsecure = enabled) }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    /** DNS-серверы именно для sing-box: несколько адресов через запятую. */
    fun setRemoteDns(text: String) {
        Settings.update { it.copy(remoteVpnDns = text.trim()) }
        if (Settings.current().remoteVpnEnabled) restartIfRunning()
    }

    /**
     * Включает дополнительный список в per-domain обход для текущей сети.
     * [mode] — off/global/custom, [args] — аргументы для custom.
     */
    fun setExtraListMode(listId: String, mode: String, args: String = "") {
        val key = NetworkInfo.current(getApplication()).matchKey
        val current = PerDomain.extraConfigFor(
            Settings.current().perDomainExtraLists,
            key,
        ).toMutableMap()
        if (mode == PerDomain.ExtraConfig.OFF) {
            current.remove(listId)
        } else {
            current[listId] = PerDomain.ExtraConfig(mode, args)
        }
        val json = PerDomain.saveExtraForNetwork(
            Settings.current().perDomainExtraLists,
            key,
            current,
        )
        Settings.update {
            it.copy(
                perDomainEnabled = if (mode == PerDomain.ExtraConfig.OFF) it.perDomainEnabled else true,
                perDomainExtraLists = json,
            )
        }
        restartIfRunning()
    }

    /** Новые аргументы применяются перезапуском туннеля, а не полным выключением. */
    private fun restartIfRunning() {
        // ERROR тоже перезапускаем: иначе выбор стратегии после падения движка
        // выглядит применённым, но туннель остаётся выключенным.
        if (dpi.value.phase != EnginePhase.STOPPED) {
            DpiEngine.restart()
        }
    }

    fun updateSettings(transform: (io.github.robin19666.zapretmanager.core.AppSettings) -> io.github.robin19666.zapretmanager.core.AppSettings) {
        val before = io.github.robin19666.zapretmanager.core.Settings.current()
        io.github.robin19666.zapretmanager.core.Settings.update(transform)
        val after = io.github.robin19666.zapretmanager.core.Settings.current()
        // Выключили автозапуск — снимаем и «движок должен работать», иначе
        // следующий запуск приложения всё равно поднимет движки.
        if (before.autostartOnLaunch && !after.autostartOnLaunch) {
            io.github.robin19666.zapretmanager.core.EngineMemory.setDpiWanted(getApplication(), false)
        }
        if (before.autostartTgOnLaunch && !after.autostartTgOnLaunch) {
            io.github.robin19666.zapretmanager.core.EngineMemory.setTgWanted(getApplication(), false)
        }
        if (before.tgAutoApply && !after.tgAutoApply) {
            io.github.robin19666.zapretmanager.core.LogBus.i("Telegram", "Автоприменение ссылки выключено")
        }
    }

    fun refreshUpdates() = UpdateManager.refresh(getApplication(), force = true)

    /** Проверка при запуске приложения — не чаще раза в 12 часов. */
    fun refreshUpdatesOnLaunch() = UpdateManager.refreshOnLaunch(getApplication())

    fun updateComponent(id: String) = UpdateManager.updateComponent(getApplication(), id)

    fun updateAllComponents() = UpdateManager.updateAllComponents(getApplication())

    /** «Обновить всё»: компоненты + скачивание и установка APK. */
    fun updateEverything() = UpdateManager.updateEverything(getApplication())

    fun installAppUpdate() =
        UpdateManager.installAppUpdate(getApplication()) { _, _ -> }

    fun downloadAppUpdate() = UpdateManager.downloadAppUpdate(getApplication()) { _, _ -> }

    fun dismissInstallerNotice() = UpdateManager.dismissInstallerNotice()

    fun clearLog() = LogBus.clear()
}