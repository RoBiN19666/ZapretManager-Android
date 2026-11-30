package io.github.robin19666.zapretmanager

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.robin19666.zapretmanager.byedpi.AutoCandidate
import io.github.robin19666.zapretmanager.byedpi.AutoResult
import io.github.robin19666.zapretmanager.byedpi.AutoTestRun
import io.github.robin19666.zapretmanager.byedpi.Autotuner
import io.github.robin19666.zapretmanager.byedpi.RunHistory
import io.github.robin19666.zapretmanager.byedpi.StrategyApply
import io.github.robin19666.zapretmanager.byedpi.StrategyTestResult
import io.github.robin19666.zapretmanager.byedpi.StrategyTestRun
import io.github.robin19666.zapretmanager.byedpi.StrategyTester
import io.github.robin19666.zapretmanager.core.NetworkInfo
import io.github.robin19666.zapretmanager.core.NetworkSnapshot
import io.github.robin19666.zapretmanager.core.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Чистая часть RunHistory: формат файла, сети и терпимость к битым записям. */
class RunHistoryTest {
    private val history = RunHistory

    private fun testResult(
        id: String,
        title: String = "Стратегия $id",
        args: String = "-d1",
        passed: Int = 3,
    ) = StrategyTestResult(id, title, args, passed, 4, 120)

    private fun autoResult(label: String, args: String = "-s1") =
        AutoResult(AutoCandidate(label, args), 3, 4, 90, "YouTube: timeout")

    private fun testRun(
        key: String,
        label: String = key,
        savedAt: Long = 1_700_000_000_000,
        results: List<StrategyTestResult> = listOf(testResult("$key-result")),
    ) = StrategyTestRun(key, label, "wifi", savedAt, results, complete = true)

    private fun autoRun(
        key: String,
        label: String = key,
        savedAt: Long = 1_700_000_100_000,
        results: List<AutoResult> = listOf(autoResult("$key-result")),
    ) = AutoTestRun(key, label, "mobile", savedAt, results, complete = false)

    private fun snapshot(test: Boolean = true, auto: Boolean = true) = RunHistory.Snapshot(
        test = if (test) mapOf("x" to testRun("x")) else emptyMap(),
        auto = if (auto) mapOf("y" to autoRun("y")) else emptyMap(),
    )

    @Test
    fun runsOfDifferentNetworksSurviveRoundTrip() {
        val wifi = testRun("wifi:Home", "Дом")
        val mts = testRun("mobile:МТС", "МТС", savedAt = 1_700_000_500_000)
        // Двухсимочный телефон: у каждого оператора свой набор результатов.
        val mega = testRun("mobile:Мегафон", "Мегафон", savedAt = 1_700_000_600_000)
        val restored = history.parse(
            history.serialize(
                RunHistory.Snapshot(
                    test = mapOf(
                        wifi.matchKey to wifi,
                        mts.matchKey to mts,
                        mega.matchKey to mega,
                    ),
                    auto = mapOf("mobile:МТС" to autoRun("mobile:МТС", "МТС")),
                ),
            ),
        )
        assertEquals(3, restored.test.size)
        assertEquals(wifi, restored.test["wifi:Home"])
        assertEquals(mts, restored.test["mobile:МТС"])
        assertEquals(mega, restored.test["mobile:Мегафон"])
        assertEquals("МТС", restored.auto["mobile:МТС"]?.label)
    }

    @Test
    fun newestNetworksAreKeptWhenOverLimit() {
        val runs = (1..RunHistory.MAX_NETWORKS + 4).associate { index ->
            val key = "wifi:Net$index"
            key to testRun(key, savedAt = 1_700_000_000_000 + index)
        }
        val restored = history.parse(history.serialize(RunHistory.Snapshot(test = runs)))
        assertEquals(RunHistory.MAX_NETWORKS, restored.test.size)
        // Вытесняются самые старые сети, свежие остаются.
        assertFalse(restored.test.containsKey("wifi:Net1"))
        assertTrue(restored.test.containsKey("wifi:Net${RunHistory.MAX_NETWORKS + 4}"))
    }

    @Test
    fun resultsPerNetworkAreCapped() {
        val entries = (0 until RunHistory.MAX_RESULTS + 50).joinToString(",") { index ->
            """{"id":"s$index","title":"S$index","args":"-d$index","passed":1,"total":1}"""
        }
        val parsed = history.parse(
            """{"test":{"wifi:Home":{"matchKey":"wifi:Home","results":[$entries]}}}""",
        ).test["wifi:Home"]
        assertEquals(RunHistory.MAX_RESULTS, parsed?.results?.size)
    }

    @Test
    fun brokenJsonAndLegacyFormatAreIgnored() {
        assertTrue(history.parse("не json").test.isEmpty())
        assertTrue(history.parse("").auto.isEmpty())
        // Пустой прогон без результатов не считается сохранённым.
        assertTrue(history.parse("""{"test":{"wifi:Home":{"results":[]}}}""").test.isEmpty())
        // Старый формат (один прогон без разбивки по сетям) не ломает чтение.
        val legacy = """
            {"format":1,"test":{"savedAt":1,"network":"Дом","complete":true,
            "results":[{"id":"x","title":"X","args":"-d1","passed":1,"total":1}]}}
        """.trimIndent()
        assertTrue(history.parse(legacy).test.isEmpty())
    }

    @Test
    fun missingFieldsGetDefaults() {
        val run = history.parse(
            """{"auto":{"mobile:MTS":{"results":[{"args":"-s1"}]}}}""",
        ).auto["mobile:MTS"]
        assertEquals("mobile:MTS", run?.matchKey)
        assertEquals(0L, run?.savedAt)
        assertEquals("", run?.label)
        assertTrue(run?.complete == true)
    }

    @Test
    fun entriesWithoutIdentityAreSkipped() {
        val parsed = history.parse(
            """{"test":{"wifi:Home":{"results":[
                {"args":"-d1"},
                {"id":"ok","title":"OK","args":"-s1"}
            ]}}}""",
        ).test["wifi:Home"]
        assertEquals(listOf("ok"), parsed?.results?.map { it.strategyId })
    }

    @Test
    fun serializerKeepsEmptySectionsOut() {
        val json = history.serialize(snapshot(test = true, auto = false))
        assertTrue(json.contains("\"test\""))
        assertFalse(json.contains("\"auto\""))
        val restored = history.parse(json)
        assertEquals(1, restored.test.size)
        assertTrue(restored.auto.isEmpty())
    }
}

/**
 * Хранение результатов на диске (по сетям) и применение стратегии тапом.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru")
class RunResultsApplyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        // Settings — синглтон: перепривязываем к контексту текущего теста.
        Settings.reload(context)
        StrategyTester.clear(context)
        Autotuner.clear(context)
        RunHistory.clearAll(context)
    }

    @Test
    fun strategyTestResultEnablesThatStrategy() {
        val result = StrategyTestResult("general", "Базовая (OOB)", "-o1 -a1 -r-5+se", 4, 4, 120)
        assertEquals(StrategyApply.STRATEGY, StrategyTester.applyResult(context, result))
        assertEquals("general", Settings.current().strategyId)
        assertEquals("", Settings.current().customArgs)
    }

    @Test
    fun removedStrategyFallsBackToItsArguments() {
        // Так выглядит результат, чья стратегия пропала после обновления списка.
        val result = StrategyTestResult("s42-gone", "42. -d1 -s1", "-d1 -s1", 2, 4, 300)
        assertEquals(StrategyApply.ARGS, StrategyTester.applyResult(context, result))
        assertEquals("-d1 -s1", Settings.current().customArgs)
    }

    @Test
    fun resultWithoutStrategyOrArgumentsChangesNothing() {
        val result = StrategyTestResult("gone", "Пропавшая", "", 0, 0, 0)
        assertEquals(StrategyApply.MISSING, StrategyTester.applyResult(context, result))
        assertEquals("general", Settings.current().strategyId)
        assertEquals("", Settings.current().customArgs)
    }

    private fun wifi(label: String, key: String = "wifi:$label") =
        NetworkSnapshot(NetworkSnapshot.KIND_WIFI, key, label)

    private fun mobile(operator: String) =
        NetworkSnapshot(NetworkSnapshot.KIND_MOBILE, "mobile:$operator", operator)

    @Test
    fun savedRunsAreKeptPerNetworkAndClearedOneByOne() {
        RunHistory.saveTest(
            context = context,
            snapshot = wifi("Дом"),
            results = listOf(StrategyTestResult("general", "Базовая", "-o1 -a1", 3, 4, 120)),
            complete = false,
            savedAt = 777_000L,
        )
        RunHistory.saveTest(
            context = context,
            snapshot = mobile("МТС"),
            results = listOf(StrategyTestResult("split", "Split", "-s1", 4, 4, 300)),
            complete = true,
            savedAt = 888_000L,
        )

        assertEquals(1, RunHistory.testRun(context, "wifi:Дом")?.results?.size)
        assertEquals("Split", RunHistory.testRun(context, "mobile:МТС")?.results?.first()?.title)

        // Очистка одной сети не задевает другую.
        RunHistory.clearTest(context, "wifi:Дом")
        assertNull(RunHistory.testRun(context, "wifi:Дом"))
        assertEquals(1, RunHistory.testRun(context, "mobile:МТС")?.results?.size)

        RunHistory.clearTest(context, "mobile:МТС")
        assertNull(RunHistory.testRun(context, "mobile:МТС"))
    }

    @Test
    fun restoredRunShowsNetworkAndCanBeCleared() {
        val snapshot = wifi("Дом")
        RunHistory.saveTest(
            context = context,
            snapshot = snapshot,
            results = listOf(StrategyTestResult("general", "Базовая", "-o1 -a1", 3, 4, 120)),
            complete = false,
            savedAt = 777_000L,
        )
        // В Robolectric активной сети нет, поэтому restore ищет ключ «none»;
        // прямой срез для «Дома» проверяем через сам RunHistory ниже.
        assertEquals("Дом", RunHistory.testRun(context, snapshot.matchKey)?.label)

        // Берём именно текущую сеть: в Robolectric она может быть не «none»,
        // а восстановление всегда смотрит на текущую.
        val current = NetworkInfo.current(context)
        RunHistory.saveTest(
            context = context,
            snapshot = current,
            results = listOf(StrategyTestResult("general", "Базовая", "-o1 -a1", 2, 4, 150)),
            complete = false,
            savedAt = 555_000L,
        )
        StrategyTester.restore(context)
        val state = StrategyTester.state.value
        assertEquals(1, state.results.size)
        assertEquals(current.matchKey, state.networkKey)
        assertEquals(555_000L, state.savedAt)
        assertTrue("прерванный прогон должен быть помечен", state.interrupted)
        // Кнопка «Лучшую» работает сразу после перезапуска, без нового прогона.
        assertEquals("general", state.best?.strategyId)

        StrategyTester.clear(context)
        assertTrue(StrategyTester.state.value.results.isEmpty())
        assertNull(RunHistory.testRun(context, current.matchKey))
    }

    @Test
    fun autotuneResultsArePerNetworkAndRestored() {
        val current = NetworkInfo.current(context)
        RunHistory.saveAuto(
            context = context,
            snapshot = current,
            results = listOf(AutoResult(AutoCandidate("split 1", "-s1"), 3, 4, 90, "YouTube: timeout")),
            complete = true,
            savedAt = 1_000L,
        )
        Autotuner.restore(context)
        val state = Autotuner.state.value
        assertFalse(state.interrupted)
        assertEquals(1_000L, state.savedAt)
        assertEquals("-s1", state.best?.candidate?.args)

        Autotuner.clear(context)
        assertTrue(Autotuner.state.value.results.isEmpty())
        assertNull(RunHistory.autoRun(context, current.matchKey))
    }
}
