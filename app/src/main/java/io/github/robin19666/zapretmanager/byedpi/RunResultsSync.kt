package io.github.robin19666.zapretmanager.byedpi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.ZmScope

/**
 * Держит результаты прогонов в соответствии с текущей сетью.
 *
 * `NetworkProfiles` уже хранит настройки по Wi-Fi/оператору, и результаты
 * прогонов устроены так же: у каждой сети свой последний тест. Наблюдатель
 * перечитывает их при смене сети (Wi-Fi ↔ мобильная, смена SSID или оператора),
 * чтобы на экране сразу были результаты именно этой сети — без перезапуска
 * приложения и без повторного прогона.
 *
 * От настройки «автопереключение профилей» не зависит: здесь меняется только
 * отображение, конфиг движка не трогается.
 */
object RunResultsSync {
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start(context: Context) {
        if (callback != null) return
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refreshAsync(app)
            override fun onLost(network: Network) = refreshAsync(app)
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = refreshAsync(app)
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }
            .onSuccess {
                callback = cb
                LogBus.d("Сеть", "Результаты прогонов привязаны к текущей сети")
            }
            .onFailure { LogBus.w("Сеть", "Не удалось подписаться на смену сети: ${it.message}") }
        // Первый показ: при старте приложения экран сразу получает срез для сети.
        refreshAsync(app)
    }

    /** Перечитывает сохранённые результаты для текущей сети. */
    fun refresh(context: Context) {
        StrategyTester.syncNetwork(context)
        Autotuner.syncNetwork(context)
    }

    private fun refreshAsync(context: Context) {
        // Колбэк сети приходит на главном потоке, а чтение JSON — файловая операция.
        ZmScope.launch { refresh(context) }
    }
}
