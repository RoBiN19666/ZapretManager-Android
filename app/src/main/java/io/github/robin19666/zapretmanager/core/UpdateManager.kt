package io.github.robin19666.zapretmanager.core

import android.content.Context
import androidx.core.content.edit
import io.github.robin19666.zapretmanager.BuildConfig
import io.github.robin19666.zapretmanager.byedpi.Strategies
import io.github.robin19666.zapretmanager.tgproxy.TgNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

enum class ComponentStatus { UNKNOWN, CHECKING, UP_TO_DATE, UPDATE_AVAILABLE, UPDATED, ERROR }

data class ComponentInfo(
    val id: String,
    val title: String,
    val description: String,
    val localVersion: String = "—",
    val remoteVersion: String? = null,
    val status: ComponentStatus = ComponentStatus.UNKNOWN,
    val note: String = "",
    val builtin: Boolean = false,
)

data class UpdateUiState(
    val components: List<ComponentInfo> = emptyList(),
    val appUpdate: UpdateInfo? = null,
    val checking: Boolean = false,
    val updating: Boolean = false,
    val progress: Float = -1f,
    val progressText: String = "",
    /** Системный установщик уже открыт — в интерфейсе показываем «Идёт обновление…». */
    val installerOpen: Boolean = false,
    /** APK этой версии уже лежит в кэше: предлагаем «Установить», а не качать заново. */
    val downloaded: Boolean = false,
    val message: String = "",
    val lastCheck: Long = 0L,
)

/**
 * Автообновление компонентов из оригинальных репозиториев:
 *  • стратегии byedpi и списки сайтов — romanvht/ByeByeDPI;
 *  • пул Cloudflare-доменов — Flowseal/tg-ws-proxy;
 *  • сам APK менеджера — RoBiN19666/ZapretManager-Android.
 */
object UpdateManager {
    private const val STRATEGIES_PATH = "app/src/main/assets/proxytest_strategies.list"
    private const val SITES_PATH = "app/src/main/assets"

    /** Автопроверка при запуске — не чаще раза в 12 часов. */
    private const val AUTO_CHECK_INTERVAL_MS = 12 * 60 * 60 * 1000L
    private const val AUTO_CHECK_PREFS = "update_check"
    private const val KEY_LAST_CHECK = "last_check"

    private val sites = listOf(
        "proxytest_youtube.sites" to "Сайты YouTube",
        "proxytest_googlevideo.sites" to "Сайты Googlevideo",
        "proxytest_discord.sites" to "Сайты Discord",
        "proxytest_telegram.sites" to "Сайты Telegram",
        "proxytest_general.sites" to "Общий список сайтов",
        "proxytest_social.sites" to "Соцсети",
        "proxytest_cloudflare.sites" to "Cloudflare",
        "proxytest_türkiye.sites" to "Türkiye",
    )

    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    private fun componentDir(context: Context) = File(context.filesDir, "components").apply { mkdirs() }

    private fun autoCheckPrefs(context: Context) =
        context.getSharedPreferences(AUTO_CHECK_PREFS, Context.MODE_PRIVATE)

    /** Когда проверяли обновления в последний раз (0 — ещё ни разу). */
    fun lastCheckAt(context: Context): Long = autoCheckPrefs(context).getLong(KEY_LAST_CHECK, 0L)

    private fun markChecked(context: Context) {
        autoCheckPrefs(context).edit { putLong(KEY_LAST_CHECK, System.currentTimeMillis()) }
    }

    /**
     * Пора ли проверять обновления при запуске: в первый раз — всегда,
     * дальше — не чаще раза в 12 часов.
     */
    internal fun shouldAutoCheck(lastCheckAt: Long, now: Long = System.currentTimeMillis()): Boolean =
        lastCheckAt <= 0L || now - lastCheckAt >= AUTO_CHECK_INTERVAL_MS

    private fun readMeta(context: Context): JSONObject = ComponentMeta.read(context)

    private fun localStrategiesVersion(context: Context): String {
        val meta = readMeta(context).optJSONObject("strategies")
        return meta?.optString("version").orEmpty().ifBlank { "встроенные" }
    }

    private fun baseComponents(context: Context): List<ComponentInfo> {
        val meta = readMeta(context)
        val list = ArrayList<ComponentInfo>()

        list += ComponentInfo(
            id = "strategies",
            title = "Стратегии byedpi",
            description = "Список стратегий из ByeByeDPI (${Strategies.all(context).size} шт.)",
            localVersion = localStrategiesVersion(context),
            status = ComponentStatus.UNKNOWN,
        )
        list += ComponentInfo(
            id = "sites",
            title = "Списки сайтов для теста",
            description = "${sites.size} файлов доменов из ByeByeDPI",
            localVersion = meta.optJSONObject("sites")?.optString("version").orEmpty().ifBlank { "встроенные" },
            status = ComponentStatus.UNKNOWN,
        )
        list += ComponentInfo(
            id = "cf_domains",
            title = "Пул CF-доменов Telegram",
            description = "Домены Cloudflare Proxy из Flowseal/tg-ws-proxy",
            localVersion = meta.optJSONObject("cf_domains")?.optString("version").orEmpty().ifBlank { "встроенный" },
            status = ComponentStatus.UNKNOWN,
        )
        list += ComponentInfo(
            id = "byedpi_engine",
            title = "Движок ускорения (byedpi)",
            description = "Собирается вместе с приложением из hufrea/byedpi",
            localVersion = "встроен",
            status = ComponentStatus.UP_TO_DATE,
            builtin = true,
            note = "Обновляется вместе с приложением",
        )
        list += ComponentInfo(
            id = "tgws_engine",
            title = "Движок Telegram (Go)",
            description = "libtgwsproxy из Regstar2/tg-ws-proxy-android",
            localVersion = "встроен",
            status = ComponentStatus.UP_TO_DATE,
            builtin = true,
            note = "Обновляется вместе с приложением",
        )
        return list
    }

    /**
     * Проверка при запуске приложения: не чаще раза в 12 часов.
     *
     * Без этого лимита каждый холодный старт дёргал GitHub (два запроса коммитов
     * и релизы), а уведомление о новой версии снова подавало звук. Ручная кнопка
     * «Проверить» идёт мимо лимита — она вызывает [refresh] напрямую.
     */
    fun refreshOnLaunch(context: Context) {
        val app = context.applicationContext
        val last = lastCheckAt(app)
        if (!shouldAutoCheck(last)) {
            val since = System.currentTimeMillis() - last
            val hoursLeft = (AUTO_CHECK_INTERVAL_MS - since + 3_599_999L) / 3_600_000L
            LogBus.d("Обновление", "Автопроверка пропущена: следующая примерно через $hoursLeft ч")
            val current = _state.value
            // Локальные версии известны и без сети — показываем их, чтобы список не пустел.
            // Уже полученные в этом процессе данные (например, после поворота) не затираем.
            _state.value = current.copy(
                components = current.components.ifEmpty { baseComponents(app) },
                lastCheck = current.lastCheck.takeIf { it > 0L } ?: last,
                message = "Проверено недавно: обновления проверяются не чаще раза в 12 часов",
            )
            return
        }
        refresh(app, force = true)
    }

    fun refresh(context: Context, force: Boolean = false) {
        if (_state.value.installerOpen) {
            // Любая успешная проверка означает, что установка либо прошла, либо отменена.
            _state.value = _state.value.copy(installerOpen = false)
        }
        if (_state.value.checking) return
        val app = context.applicationContext
        // Отмечаем время сразу: даже неудачная попытка не должна повторяться на каждом старте.
        markChecked(app)
        _state.value = _state.value.copy(checking = true, message = "", components = baseComponents(app))
        ZmScope.launch {
            val updated = baseComponents(app).toMutableList()

            // Стратегии и сайты: версия = SHA коммита, изменившего файл.
            val strategiesCommit = GitHub.pathCommit(BuildConfig.BYEDPI_REPO, STRATEGIES_PATH)
            updated[0] = updated[0].let { component ->
                val remote = strategiesCommit?.first?.take(7)
                val local = component.localVersion
                component.copy(
                    remoteVersion = remote,
                    status = when {
                        remote == null -> ComponentStatus.UNKNOWN
                        local == remote -> ComponentStatus.UP_TO_DATE
                        else -> ComponentStatus.UPDATE_AVAILABLE
                    },
                )
            }
            val sitesCommit = GitHub.pathCommit(BuildConfig.BYEDPI_REPO, SITES_PATH)
            updated[1] = updated[1].let { component ->
                val remote = sitesCommit?.first?.take(7)
                component.copy(
                    remoteVersion = remote,
                    status = when {
                        remote == null -> ComponentStatus.UNKNOWN
                        component.localVersion == remote -> ComponentStatus.UP_TO_DATE
                        else -> ComponentStatus.UPDATE_AVAILABLE
                    },
                )
            }
            // CF-домены: версия = SHA-256 содержимого.
            val cfRemote = runCatching {
                val text = Net.getText("${CfDomains.URL}?t=${System.currentTimeMillis()}")
                val file = File(componentDir(app), "cf-domains.remote")
                file.writeText(text)
                val count = text.lineSequence().count { it.isNotBlank() && !it.startsWith("#") }
                "${text.hashCode().toUInt().toString(16)} ($count доменов)" to file
            }.getOrNull()
            updated[2] = updated[2].let { component ->
                val remote = cfRemote?.first
                component.copy(
                    remoteVersion = remote,
                    status = when {
                        remote == null -> ComponentStatus.ERROR
                        component.localVersion == remote -> ComponentStatus.UP_TO_DATE
                        else -> ComponentStatus.UPDATE_AVAILABLE
                    },
                )
            }

            _state.value = _state.value.copy(
                components = updated,
                checking = false,
                message = "Проверка завершена",
                lastCheck = System.currentTimeMillis(),
            )

            if (Settings.current().checkUpdatesOnStart || force) {
                checkAppUpdate(app)
            }

            // Автообновление компонентов: не чаще раза в 6 часов.
            val meta = readMeta(app)
            val lastAuto = meta.optLong("last_auto_update", 0L)
            val available = updated.filter { it.status == ComponentStatus.UPDATE_AVAILABLE && !it.builtin }
            if (Settings.current().autoUpdateComponents &&
                available.isNotEmpty() &&
                System.currentTimeMillis() - lastAuto > 6 * 60 * 60 * 1000L
            ) {
                ComponentMeta.update(app) { meta ->
                    meta.put("last_auto_update", System.currentTimeMillis())
                }
                LogBus.i("Обновление", "Автообновление компонентов: ${available.joinToString { it.id }}")
                updateAllComponents(app)
            }
        }
    }

    fun checkAppUpdate(context: Context) {
        val app = context.applicationContext
        ZmScope.launch {
            val info = runCatching { ApkUpdater(app).check() }.getOrElse {
                _state.value = _state.value.copy(message = "Не удалось проверить обновление: ${it.message}")
                null
            }
            // Если APK этой версии уже скачан (установку отменили) — сразу
            // предлагаем «Установить», а не качать файл повторно.
            val ready = info != null &&
                runCatching { ApkUpdater(app).downloaded(info) != null }.getOrDefault(false)
            _state.value = _state.value.copy(appUpdate = info, downloaded = ready)
            if (info != null) {
                _state.value = _state.value.copy(
                    message = if (ready) "Версия ${info.version} уже скачана" else "Доступна версия ${info.version}",
                )
                Notifications.notifyUpdate(app, info.version, "Нажмите, чтобы открыть «Обновления»")
            }
        }
    }

    fun updateComponent(context: Context, id: String) {
        val app = context.applicationContext
        _state.value = _state.value.copy(updating = true, progress = -1f, message = "Обновление…")
        ZmScope.launch {
            try {
                when (id) {
                    "strategies" -> updateStrategies(app)
                    "sites" -> updateSites(app)
                    "cf_domains" -> updateCfDomains(app)
                    else -> Unit
                }
                _state.value = _state.value.copy(message = "Компонент обновлён")
            } catch (t: Throwable) {
                _state.value = _state.value.copy(message = "Ошибка обновления: ${t.message}")
                LogBus.e("Обновление", "Компонент $id: ${t.message}")
            } finally {
                _state.value = _state.value.copy(updating = false, progress = -1f)
                refresh(app)
            }
        }
    }

    fun updateAllComponents(context: Context) {
        val app = context.applicationContext
        if (_state.value.updating) return
        _state.value = _state.value.copy(updating = true, progress = -1f, message = "Обновление всех компонентов…")
        ZmScope.launch {
            val failed = updateComponentSet(app)
            _state.value = _state.value.copy(
                updating = false,
                progress = -1f,
                message = if (failed.isEmpty()) "Компоненты обновлены" else failureMessage(failed),
            )
            refresh(app)
        }
    }

    private fun failureMessage(failed: List<String>): String =
        "Не удалось обновить: " + failed.joinToString { componentTitle(it) }

    private fun componentTitle(id: String): String = when (id) {
        "strategies" -> "стратегии"
        "sites" -> "списки сайтов"
        "cf_domains" -> "пул CF-доменов"
        else -> id
    }

    /**
     * Обновляет все компоненты и возвращает список тех, что не удались.
     * Раньше ошибки проглатывались, и интерфейс одинаково сообщал «Компоненты
     * обновлены» — даже когда не обновилось ничего.
     */
    private suspend fun updateComponentSet(context: Context): List<String> {
        val failed = ArrayList<String>()
        for (id in listOf("strategies", "sites", "cf_domains")) {
            runCatching {
                when (id) {
                    "strategies" -> updateStrategies(context)
                    "sites" -> updateSites(context)
                    "cf_domains" -> updateCfDomains(context)
                }
            }.onFailure {
                failed += id
                LogBus.w("Обновление", "$id: ${it.message}")
            }
        }
        return failed
    }

    /**
     * «Обновить всё»: сначала компоненты, затем — если есть новая версия — скачивание
     * и запуск установщика APK. Раньше кнопка обновляла только списки и стратегии.
     */
    fun updateEverything(context: Context) {
        val app = context.applicationContext
        if (_state.value.updating) return
        _state.value = _state.value.copy(updating = true, progress = -1f, message = "Обновление компонентов…")
        ZmScope.launch {
            try {
                val failed = updateComponentSet(app)

                _state.value = _state.value.copy(message = "Проверка обновления приложения…")
                val updater = ApkUpdater(app)
                val info = runCatching { updater.check() }.getOrNull()
                _state.value = _state.value.copy(appUpdate = info)

                val componentsNote = if (failed.isEmpty()) "Компоненты обновлены. " else failureMessage(failed) + ". "
                when {
                    info == null -> {
                        _state.value = _state.value.copy(
                            message = componentsNote + "Приложение актуально",
                        )
                    }
                    !updater.canInstall() -> {
                        _state.value = _state.value.copy(
                            message = componentsNote + "Разрешите установку приложения в настройках",
                        )
                    }
                    else -> {
                        _state.value = _state.value.copy(
                            message = "Скачивание приложения ${info.version}",
                            progress = 0f,
                        )
                        resetSpeed()
                        val file = updater.download(info) { downloaded, total ->
                            val fraction = if (total > 0) downloaded.toFloat() / total else -1f
                            _state.value = _state.value.copy(
                                progress = fraction,
                                progressText = progressText(downloaded, total),
                            )
                        }
                        _state.value = _state.value.copy(
                            message = "Подтвердите установку ${info.version} в системном окне",
                        )
                        launchInstaller(app, updater, info.version, file)
                    }
                }
            } catch (t: Throwable) {
                LogBus.e("Обновление", "Обновить всё: ${t.message}")
                _state.value = _state.value.copy(message = "Ошибка: ${t.message}")
            } finally {
                _state.value = _state.value.copy(updating = false, progress = -1f)
                refresh(app)
            }
        }
    }

    private suspend fun updateStrategies(context: Context) = withContext(Dispatchers.IO) {
        val url = "https://raw.githubusercontent.com/${BuildConfig.BYEDPI_REPO}/master/$STRATEGIES_PATH"
        val text = Net.getText(url)
        val count = Strategies.saveDownloaded(context, text)
        val sha = GitHub.pathCommit(BuildConfig.BYEDPI_REPO, STRATEGIES_PATH)?.first?.take(7) ?: "unknown"
        ComponentMeta.update(context) { meta ->
            meta.put(
                "strategies",
                JSONObject().put("version", sha).put("count", count).put("at", System.currentTimeMillis()),
            )
        }
        LogBus.i("Обновление", "Стратегии: $count шт., версия $sha")
    }

    private suspend fun updateSites(context: Context) = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, "components/sites").apply { mkdirs() }
        for ((name, label) in sites) {
            val encodedName = java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            val url = "https://raw.githubusercontent.com/${BuildConfig.BYEDPI_REPO}/master/$SITES_PATH/$encodedName"
            try {
                val text = Net.getText(url)
                val id = name.removePrefix("proxytest_").removeSuffix(".sites")
                // Исходная копия всегда обновляется, а правки пользователя не затираются.
                SiteLists.saveBaseline(context, id, text)
                val target = File(dir, name)
                if (!target.exists()) {
                    target.writeText(SiteLists.normalize(text).domains.joinToString("\n"))
                }
            } catch (t: Throwable) {
                LogBus.w("Обновление", "$label: ${t.message}")
            }
        }
        val sha = GitHub.pathCommit(BuildConfig.BYEDPI_REPO, SITES_PATH)?.first?.take(7) ?: "unknown"
        ComponentMeta.update(context) { meta ->
            meta.put("sites", JSONObject().put("version", sha).put("at", System.currentTimeMillis()))
        }
        LogBus.i("Обновление", "Списки сайтов обновлены (${sites.size} файлов), версия $sha")
    }

    private suspend fun updateCfDomains(context: Context) = withContext(Dispatchers.IO) {
        val text = Net.getText("${CfDomains.URL}?t=${System.currentTimeMillis()}")
        val domains = text.lineSequence().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toList()
        if (domains.size < 3) throw IllegalStateException("Слишком короткий список доменов: ${domains.size}")
        val file = File(componentDir(context), "cf-domains.txt")
        file.writeText(domains.joinToString("\n"))
        // Go-рантайм живёт в процессе :tg и применит список при следующем запуске.
        ComponentMeta.update(context) { meta ->
            meta.put(
                "cf_domains",
                JSONObject()
                    .put("version", "${text.hashCode().toUInt().toString(16)} (${domains.size} доменов)")
                    .put("at", System.currentTimeMillis()),
            )
        }
        LogBus.i("Обновление", "Пул CF-доменов обновлён: ${domains.size} шт.")
    }

    /**
     * Устанавливает уже скачанный APK. Если файла нет (например, кэш вычистили
     * системой) — качаем заново, поэтому кнопка всегда приводит к установке.
     */
    fun installAppUpdate(context: Context, onProgress: (Float, String) -> Unit) {
        val app = context.applicationContext
        val info = _state.value.appUpdate ?: return
        val updater = ApkUpdater(app)
        val existing = updater.downloaded(info)
        if (existing == null) {
            _state.value = _state.value.copy(downloaded = false)
            downloadAppUpdate(context, onProgress)
            return
        }
        _state.value = _state.value.copy(updating = true, message = "Установка ${info.version}")
        ZmScope.launch {
            try {
                _state.value = _state.value.copy(
                    message = "Подтвердите установку ${info.version} в системном окне",
                )
                launchInstaller(app, updater, info.version, existing)
                _state.value = _state.value.copy(
                    updating = false,
                    progress = -1f,
                    progressText = "",
                    installerOpen = true,
                    message = "",
                )
            } catch (t: Throwable) {
                LogBus.e("Обновление", "Не удалось запустить установщик: ${t.message}")
                _state.value = _state.value.copy(
                    updating = false,
                    progress = -1f,
                    message = "Ошибка: ${t.message}",
                )
            }
        }
    }

    fun downloadAppUpdate(context: Context, onProgress: (Float, String) -> Unit) {
        val app = context.applicationContext
        val info = _state.value.appUpdate ?: return
        _state.value = _state.value.copy(
            updating = true,
            progress = 0f,
            progressText = "",
            installerOpen = false,
            message = "Скачивание APK",
        )
        ZmScope.launch {
            try {
                val updater = ApkUpdater(app)
                var lastAt = 0L
                var lastBytes = 0L
                var speed = 0.0
                var lastTextAt = 0L
                val file = updater.download(info) { downloaded, total ->
                    val now = System.currentTimeMillis()
                    if (lastAt == 0L) {
                        lastAt = now
                        lastBytes = downloaded
                    }
                    val seconds = (now - lastAt) / 1000.0
                    if (seconds >= 0.25) {
                        val instant = (downloaded - lastBytes) / seconds
                        speed = if (speed <= 0.0) instant else speed * 0.7 + instant * 0.3
                        lastAt = now
                        lastBytes = downloaded
                    }
                    val fraction = if (total > 0) downloaded.toFloat() / total else -1f
                    val text = downloadProgressText(downloaded, total, speed)
                    onProgress(fraction, text)
                    // Обновляем текст не чаще трёх раз в секунду и обязательно в конце.
                    if (now - lastTextAt >= 300 || (total > 0 && downloaded >= total)) {
                        lastTextAt = now
                        _state.value = _state.value.copy(progress = fraction, progressText = text)
                    }
                }
                _state.value = _state.value.copy(
                    downloaded = true,
                    message = "Подтвердите установку ${info.version} в системном окне",
                )
                launchInstaller(app, updater, info.version, file)
                // Установщик открыт: в приложении держим понятный статус, пока
                // пользователь не подтвердит установку (или не вернётся назад).
                _state.value = _state.value.copy(
                    updating = false,
                    progress = -1f,
                    progressText = "",
                    installerOpen = true,
                    message = "",
                )
            } catch (t: Throwable) {
                LogBus.e("Обновление", "Не удалось скачать обновление: ${t.message}")
                _state.value = _state.value.copy(
                    updating = false,
                    progress = -1f,
                    message = "Ошибка: ${t.message}",
                )
            }
        }
    }

    /**
     * Запускает установщик, помечая обновление как штатное: после установки приложение
     * не будет ругаться «аварийно завершился», а движки восстановятся.
     */
    private suspend fun launchInstaller(
        context: Context,
        updater: ApkUpdater,
        version: String,
        file: java.io.File,
    ) {
        val dpiWasRunning = io.github.robin19666.zapretmanager.byedpi.DpiEngine.state.value.running
        val tgWasRunning = io.github.robin19666.zapretmanager.tgproxy.TgProxyController.state.value.running
        UpdateState.markInstalling(context, dpiWasRunning, tgWasRunning)
        Notifications.notifyInstalling(context, version)
        val started = updater.install(file)
        val fallback = !started && updater.installViaIntent(file)
        if (!started && !fallback) {
            UpdateState.clear(context)
            Notifications.cancelInstalling(context)
            _state.value = _state.value.copy(message = "Не удалось открыть установщик — разрешите установку")
        } else {
            LogBus.i("Обновление", "Установщик открыт: ждём подтверждения пользователя")
        }
    }

    private var lastBytes = 0L
    private var lastAt = 0L

    private fun resetSpeed() {
        lastBytes = 0L
        lastAt = System.currentTimeMillis()
    }

    /** «12,3 МБ / 20,4 МБ · 1,2 МБ/с · ~7 с» — видно, что загрузка идёт, а не висит. */
    /**
     * Текст под прогресс-баром: сколько скачано, скорость и сколько осталось.
     * Чистая функция — покрыта тестами.
     */
    internal fun downloadProgressText(downloaded: Long, total: Long, bytesPerSecond: Double): String = buildString {
        append(Versions.humanBytes(downloaded))
        if (total > 0) append(" из ").append(Versions.humanBytes(total))
        if (bytesPerSecond > 1.0) {
            append(" · ").append(Versions.humanBytes(bytesPerSecond.toLong())).append("/с")
            if (total > downloaded) {
                val left = ((total - downloaded) / bytesPerSecond).toInt().coerceAtLeast(1)
                append(" · осталось ").append(remainingText(left))
            }
        }
    }

    /** Длительность в человеческом виде: «42 с», «2 мин 5 с», «1 ч 3 мин». */
    internal fun remainingText(seconds: Int): String = when {
        seconds < 60 -> "$seconds с"
        seconds < 3600 -> "${seconds / 60} мин ${seconds % 60} с"
        else -> "${seconds / 3600} ч ${(seconds % 3600) / 60} мин"
    }

    /** Скрыть баннер «Идёт обновление…», если установка отменена. */
    fun dismissInstallerNotice() {
        if (_state.value.installerOpen) {
            _state.value = _state.value.copy(installerOpen = false, message = "")
        }
    }

    private fun progressText(downloaded: Long, total: Long): String {
        val now = System.currentTimeMillis()
        val dt = now - lastAt
        val speed = if (dt in 1..5_000 && downloaded >= lastBytes) {
            (downloaded - lastBytes) * 1000 / dt
        } else {
            0L
        }
        if (dt > 500) {
            lastBytes = downloaded
            lastAt = now
        }
        return buildString {
            append(Versions.humanBytes(downloaded))
            append(" / ")
            append(Versions.humanBytes(total))
            if (speed > 0) {
                append(" · ")
                append(Versions.humanBytes(speed))
                append("/с")
                if (total > downloaded) {
                    val eta = (total - downloaded) / speed
                    if (eta in 1..3_600) {
                        append(" · ~")
                        append(eta)
                        append(" с")
                    }
                }
            }
        }
    }

    fun canInstall(context: Context): Boolean = ApkUpdater(context).canInstall()
    fun installPermissionIntent(context: Context): android.content.Intent = ApkUpdater(context).openInstallPermission()
}
