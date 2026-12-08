package io.github.robin19666.zapretmanager.byedpi

import android.content.Context
import io.github.robin19666.zapretmanager.core.LogBus
import io.github.robin19666.zapretmanager.core.NetworkSnapshot
import io.github.robin19666.zapretmanager.core.SiteCheck
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Сохранённый прогон теста стратегий для одной сети.
 *
 * [matchKey] — тот же ключ, по которому `NetworkProfiles` узнаёт сеть:
 * `wifi:<SSID>`, `wifi:gw:<шлюз>`, `mobile:<оператор>` или `none`.
 */
data class StrategyTestRun(
    val matchKey: String,
    val label: String = "",
    val kind: String = "",
    val savedAt: Long,
    val results: List<StrategyTestResult> = emptyList(),
    /**
     * true — прогон дошёл до конца (в том числе был отменён пользователем);
     * false — процесс убили посреди перебора, и результаты неполные.
     */
    val complete: Boolean = true,
)

/** Сохранённый прогон автоподбора параметров для одной сети. */
data class AutoTestRun(
    val matchKey: String,
    val label: String = "",
    val kind: String = "",
    val savedAt: Long,
    val results: List<AutoResult> = emptyList(),
    /** См. [StrategyTestRun.complete]. */
    val complete: Boolean = true,
)

/**
 * Результаты последних прогонов — теста стратегий и автоподбора — в
 * `files/run-results.json`, **отдельно для каждой сети**.
 *
 * Раньше результаты жили только в `StateFlow`: после перезапуска приложения или
 * убийства процесса они исчезали, и найденную стратегию приходилось искать
 * повторным прогоном. Теперь снимок пишется на диск после каждого проверенного
 * кандидата, поэтому переживает и перезапуск, и смерть процесса. По окончании
 * прогон помечается завершённым ([StrategyTestRun.complete]) — так при
 * следующем запуске видно, что список неполный.
 *
 * Сеть — та же, что у профилей настроек (`NetworkInfo`): Wi-Fi по SSID (или
 * шлюзу), мобильная по оператору. У каждой сети свой последний прогон, новый
 * прогон в той же сети заменяет только её результаты. Старые сети вытесняются
 * по времени, чтобы файл не рос бесконечно.
 */
object RunHistory {
    private const val FILE_NAME = "run-results.json"
    private const val FORMAT = 2
    private const val KEY_TEST = "test"
    private const val KEY_AUTO = "auto"

    /**
     * Результатов на одну сеть. Полный список — это несколько десятков встроенных
     * стратегий плюс до 200 своих конфигураций, поэтому 500 с запасом покрывает
     * любой реальный прогон.
     */
    internal const val MAX_RESULTS = 500

    /**
     * Сколько сетей помним. Домашний Wi-Fi, рабочий, мобильный оператор и
     * пара кафе — с запасом; более старые сети вытесняются по времени прогона,
     * чтобы файл не пух от каждой встреченной точки доступа.
     */
    internal const val MAX_NETWORKS = 8

    /** Файл правят и тест стратегий, и автоподбор — read-modify-write должен быть атомарным. */
    private val lock = Any()

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun testRun(context: Context, matchKey: String): StrategyTestRun? = synchronized(lock) {
        readLocked(context).test[matchKey]
    }

    fun autoRun(context: Context, matchKey: String): AutoTestRun? = synchronized(lock) {
        readLocked(context).auto[matchKey]
    }

    /**
     * Сохраняет прогон теста стратегий для сети [snapshot]. В той же сети старые
     * результаты заменяются, в других — остаются нетронутыми.
     */
    fun saveTest(
        context: Context,
        snapshot: NetworkSnapshot,
        results: List<StrategyTestResult>,
        complete: Boolean,
        savedAt: Long = System.currentTimeMillis(),
    ) {
        if (results.isEmpty()) return
        val run = StrategyTestRun(
            matchKey = snapshot.matchKey,
            label = snapshot.label,
            kind = snapshot.kind,
            savedAt = savedAt,
            results = results.take(MAX_RESULTS),
            complete = complete,
        )
        update(context) { it.copy(test = cap(it.test + (run.matchKey to run)) { r -> r.savedAt }) }
    }

    /** Сохраняет прогон автоподбора для сети [snapshot]. */
    fun saveAuto(
        context: Context,
        snapshot: NetworkSnapshot,
        results: List<AutoResult>,
        complete: Boolean,
        savedAt: Long = System.currentTimeMillis(),
    ) {
        if (results.isEmpty()) return
        val run = AutoTestRun(
            matchKey = snapshot.matchKey,
            label = snapshot.label,
            kind = snapshot.kind,
            savedAt = savedAt,
            results = results.take(MAX_RESULTS),
            complete = complete,
        )
        update(context) { it.copy(auto = cap(it.auto + (run.matchKey to run)) { r -> r.savedAt }) }
    }

    /** Убирает результаты теста только для одной сети. */
    fun clearTest(context: Context, matchKey: String) = update(context) { it.copy(test = it.test - matchKey) }

    /** Убирает результаты автоподбора только для одной сети. */
    fun clearAuto(context: Context, matchKey: String) = update(context) { it.copy(auto = it.auto - matchKey) }

    fun clearAll(context: Context) {
        synchronized(lock) {
            runCatching { file(context).delete() }
        }
    }

    // ---- Хранение -----------------------------------------------------------

    internal data class Snapshot(
        val test: Map<String, StrategyTestRun> = emptyMap(),
        val auto: Map<String, AutoTestRun> = emptyMap(),
    )

    private fun update(context: Context, transform: (Snapshot) -> Snapshot) {
        synchronized(lock) {
            runCatching { writeLocked(context, transform(readLocked(context))) }
                .onFailure {
                    LogBus.w("Стратегии", "Не удалось сохранить результаты прогона: ${it.message}")
                }
        }
    }

    private fun readLocked(context: Context): Snapshot {
        val target = file(context)
        if (!target.isFile) return Snapshot()
        return runCatching { parse(target.readText()) }
            .onFailure { LogBus.w("Стратегии", "Результаты прогона повреждены: ${it.message}") }
            .getOrDefault(Snapshot())
    }

    private fun writeLocked(context: Context, snapshot: Snapshot) {
        val target = file(context)
        if (snapshot.test.isEmpty() && snapshot.auto.isEmpty()) {
            runCatching { target.delete() }
            return
        }
        target.parentFile?.mkdirs()
        val text = serialize(snapshot)
        // Атомарная замена: обрыв записи не должен оставлять обрезанный JSON.
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeText(text)
        if (!temp.renameTo(target)) {
            target.writeText(text)
            temp.delete()
        }
    }

    // ---- Чистая часть (покрыта тестами) -------------------------------------

    internal fun parse(text: String): Snapshot {
        if (text.isBlank()) return Snapshot()
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return Snapshot()
        return Snapshot(
            test = parseTestSection(root.optJSONObject(KEY_TEST)),
            auto = parseAutoSection(root.optJSONObject(KEY_AUTO)),
        )
    }

    internal fun serialize(snapshot: Snapshot): String {
        val root = JSONObject().put("format", FORMAT)
        if (snapshot.test.isNotEmpty()) {
            root.put(KEY_TEST, JSONObject().apply {
                snapshot.test.forEach { (key, run) -> put(key, testRunJson(run)) }
            })
        }
        if (snapshot.auto.isNotEmpty()) {
            root.put(KEY_AUTO, JSONObject().apply {
                snapshot.auto.forEach { (key, run) -> put(key, autoRunJson(run)) }
            })
        }
        return root.toString(2)
    }

    private fun testRunJson(run: StrategyTestRun): JSONObject = JSONObject()
        .put("matchKey", run.matchKey)
        .put("label", run.label)
        .put("kind", run.kind)
        .put("savedAt", run.savedAt)
        .put("complete", run.complete)
        .put("results", JSONArray().apply {
            run.results.forEach { result ->
                put(
                    JSONObject()
                        .put("id", result.strategyId)
                        .put("title", result.title)
                        .put("args", result.args)
                        .put("passed", result.passed)
                        .put("total", result.total)
                        .put("ms", result.averageMs)
                        .put("note", result.note)
                        .put("checks", checksJson(result.checks)),
                )
            }
        })

    private fun autoRunJson(run: AutoTestRun): JSONObject = JSONObject()
        .put("matchKey", run.matchKey)
        .put("label", run.label)
        .put("kind", run.kind)
        .put("savedAt", run.savedAt)
        .put("complete", run.complete)
        .put("results", JSONArray().apply {
            run.results.forEach { result ->
                put(
                    JSONObject()
                        .put("label", result.candidate.label)
                        .put("args", result.candidate.args)
                        .put("passed", result.passed)
                        .put("total", result.total)
                        .put("ms", result.averageMs)
                        .put("note", result.note)
                        .put("checks", checksJson(result.checks)),
                )
            }
        })

    private fun parseTestSection(json: JSONObject?): Map<String, StrategyTestRun> {
        if (json == null) return emptyMap()
        val runs = LinkedHashMap<String, StrategyTestRun>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val child = json.optJSONObject(key) ?: continue
            val run = parseTestRun(child, key) ?: continue
            runs[run.matchKey] = run
        }
        return cap(runs) { it.savedAt }
    }

    private fun parseAutoSection(json: JSONObject?): Map<String, AutoTestRun> {
        if (json == null) return emptyMap()
        val runs = LinkedHashMap<String, AutoTestRun>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val child = json.optJSONObject(key) ?: continue
            val run = parseAutoRun(child, key) ?: continue
            runs[run.matchKey] = run
        }
        return cap(runs) { it.savedAt }
    }

    private fun parseTestRun(json: JSONObject, fallbackKey: String): StrategyTestRun? {
        val results = parseResults(json.optJSONArray("results")) { item ->
            val id = item.optString("id").trim()
            val title = item.optString("title").trim()
            if (id.isEmpty() && title.isEmpty()) return@parseResults null
            StrategyTestResult(
                strategyId = id.ifBlank { title },
                title = title.ifBlank { id },
                args = item.optString("args").trim(),
                passed = item.optInt("passed").coerceAtLeast(0),
                total = item.optInt("total").coerceAtLeast(0),
                averageMs = item.optLong("ms").coerceAtLeast(0L),
                note = item.optString("note"),
                checks = parseChecks(item.optJSONArray("checks")),
            )
        }
        if (results.isEmpty()) return null
        val matchKey = json.optString("matchKey").trim().ifBlank { fallbackKey.trim() }
        if (matchKey.isEmpty()) return null
        return StrategyTestRun(
            matchKey = matchKey,
            label = json.optString("label").trim(),
            kind = json.optString("kind").trim(),
            savedAt = json.optLong("savedAt").coerceAtLeast(0L),
            results = results,
            complete = json.optBoolean("complete", true),
        )
    }

    private fun parseAutoRun(json: JSONObject, fallbackKey: String): AutoTestRun? {
        val results = parseResults(json.optJSONArray("results")) { item ->
            val args = item.optString("args").trim()
            if (args.isEmpty()) return@parseResults null
            val label = item.optString("label").trim().ifBlank { args }
            AutoResult(
                candidate = AutoCandidate(label, args),
                passed = item.optInt("passed").coerceAtLeast(0),
                total = item.optInt("total").coerceAtLeast(0),
                averageMs = item.optLong("ms").coerceAtLeast(0L),
                note = item.optString("note"),
                checks = parseChecks(item.optJSONArray("checks")),
            )
        }
        if (results.isEmpty()) return null
        val matchKey = json.optString("matchKey").trim().ifBlank { fallbackKey.trim() }
        if (matchKey.isEmpty()) return null
        return AutoTestRun(
            matchKey = matchKey,
            label = json.optString("label").trim(),
            kind = json.optString("kind").trim(),
            savedAt = json.optLong("savedAt").coerceAtLeast(0L),
            results = results,
            complete = json.optBoolean("complete", true),
        )
    }

    private fun checksJson(checks: List<SiteCheck>): JSONArray = JSONArray().apply {
        checks.forEach { check ->
            put(
                JSONObject()
                    .put("name", check.name)
                    .put("host", check.host)
                    .put("ok", check.ok)
                    .put("ms", check.millis)
                    .put("detail", check.detail),
            )
        }
    }

    private fun parseChecks(array: JSONArray?): List<SiteCheck> {
        if (array == null) return emptyList()
        val checks = ArrayList<SiteCheck>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val name = item.optString("name").trim()
            if (name.isEmpty()) continue
            checks += SiteCheck(
                name = name,
                host = item.optString("host"),
                ok = item.optBoolean("ok"),
                millis = item.optLong("ms").coerceAtLeast(0L),
                detail = item.optString("detail"),
            )
        }
        return checks
    }

    /** Разбор массива результатов: битые записи пропускаются, всего не больше [MAX_RESULTS]. */
    private fun <T> parseResults(array: JSONArray?, parse: (JSONObject) -> T?): List<T> {
        if (array == null) return emptyList()
        val count = minOf(array.length(), MAX_RESULTS)
        val result = ArrayList<T>(count)
        for (index in 0 until count) {
            val item = array.optJSONObject(index) ?: continue
            parse(item)?.let { result += it }
        }
        return result
    }

    /** Оставляет [MAX_NETWORKS] самых свежих сетей. */
    private fun <T> cap(runs: Map<String, T>, savedAt: (T) -> Long): Map<String, T> {
        if (runs.size <= MAX_NETWORKS) return runs
        return runs.entries
            .sortedByDescending { savedAt(it.value) }
            .take(MAX_NETWORKS)
            .associate { it.key to it.value }
    }
}
