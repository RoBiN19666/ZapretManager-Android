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