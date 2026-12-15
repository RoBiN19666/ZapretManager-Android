package io.github.robin19666.zapretmanager.byedpi

import android.content.Context
import io.github.robin19666.zapretmanager.core.LogBus
import java.io.File

/**
 * Стратегия ускорения соединения — набор аргументов byedpi (ciadpi).
 * Встроенный набор работает сразу, список из upstream заменяет его после
 * обновления компонентов.
 */
data class Strategy(
    val id: String,
    val title: String,
    val args: String,
    val origin: String = "builtin",
    val note: String = "",
)

object Strategies {
    const val FILE_NAME = "strategies.list"
    const val CUSTOM_FILE = "strategies-custom.list"
    const val BUNDLED_FILE = "strategies-upstream.list"
    const val FAKE_SNI = "www.google.com"
    const val MIN_DOWNLOADED = 5

    /**
     * Курируемый набор. Аргументы взяты из открытого списка ByeByeDPI
     * (romanvht/ByeByeDPI, assets/proxytest_strategies.list) и проверены на
     * совместимость с byedpi 0.16+.
     */
    val builtin: List<Strategy> = listOf(
        Strategy(
            id = "general",
            title = "Базовая (OOB)",
            args = "-o1 -a1 -r-5+se",
            note = "Стартовая стратегия: out-of-band байт и разбиение TLS-записи",
        ),
        Strategy(
            id = "oob",
            title = "OOB + split",
            args = "-d1 -d3:5:3+s -r1+s -a1",
            note = "Смещение первого сегмента и разбиение записи",
        ),
        Strategy(
            id = "split",
            title = "Множественное разбиение",
            args = "-q2 -s4 -s3+s -r3+s -s5+s -s6+s -s7+s -s9+s -Mh,d,r -a1",
            note = "Несколько точек разбиения и перемешивание регистра",
        ),
        Strategy(
            id = "multi",
            title = "Многоступенчатая",
            args = "-o1 -a1 -At,r,s,c -s1 -s5+s -s10+s -s15+s -s20+s -r1+s -a1 -At,r,s,c -s1 -s5+s -s10+s -s15+s -s20+s -a1",
            note = "Повторяющиеся наборы для упорных провайдеров",
        ),
        Strategy(
            id = "fake-tls",
            title = "Fake TLS + split",
            args = "-n {sni} -Qr -s1+sm -f-204 -a1 -At,r,s,c -d1 -s3+s -s5+s -a1 -At,r,s,c -o2 -f-43 -a1 -At,r,s,c -r6 -Mh -s1+s -s3+sm -a1",
            note = "Поддельный ClientHello с указанным SNI",
        ),
        Strategy(
            id = "tls-off",
            title = "Fake TLS (без Qr)",
            args = "-n {sni} -Qr -f-205 -a1 -At,r,s,c -s1:3:2+sm -a1 -At,r,s,c -s5:8:2+sm -a1 -At,r,s,c -d3 -q7 -r6 -Mh -f-43 -a1",
            note = "Вариант для сетей, режущих первый пакет",
        ),
        Strategy(
            id = "long-split",
            title = "Длинное разбиение",
            args = "-d1+s -s50+s -a1 -At,r,s,c -f20 -r2+s -a1 -At,r,s,c -d2 -s1+s -s5+s -s10+s -s15+s -s25+s -s35+s -s50+s -s60+s -a1",
            note = "Для медленных и «рваных» соединений",
        ),
        Strategy(
            id = "disorder",
            title = "Disorder + fake",
            args = "-o1 -a1 -At,r,s,c -f-1 -a1 -At,r,s,c -d1+sm -a1 -At,r,s,c -n {sni} -Qr -f1 -d1+sm -s2+sm -S -a1",
            note = "Отправка сегментов в обратном порядке",
        ),
    )

    /**
     * Наборы из документации самого byedpi (README и dist/linux/byedpi.conf).
     * Автор движка рекомендует их как стартовые — независимо от ByeByeDPI.
     */
    val authorPresets: List<Strategy> = listOf(
        Strategy(
            id = "author-default",
            title = "Авторский набор byedpi",
            args = "--split 1 --disorder 3+s --mod-http=h,d --auto=torst --tlsrec 1+s",
            origin = "author",
            note = "Конфиг из dist/linux/byedpi.conf",
        ),
        Strategy(
            id = "author-disorder",
            title = "Disorder 1 + auto=torst",
            args = "--disorder 1 --auto=torst --tlsrec 1+s",
            origin = "author",
            note = "Пример из README byedpi",
        ),
        Strategy(
            id = "author-fake",
            title = "Fake -1, TTL 8",
            args = "--fake -1 --ttl 8",
            origin = "author",
            note = "Пример из README byedpi",
        ),
        Strategy(
            id = "author-oob",
            title = "OOB 1 + auto=torst",
            args = "--oob 1 --auto=torst",
            origin = "author",
            note = "OOB-байт для первого сегмента",
        ),
        Strategy(
            id = "author-split-disorder",
            title = "Split 1 + disorder 3+s",
            args = "--split 1 --disorder 3+s --mod-http=h,d",
            origin = "author",
            note = "Без TLS-модификаций — для HTTP и MTProto",
        ),
    )

    private fun componentFile(context: Context): File =
        File(context.filesDir, "components/$FILE_NAME")

    private fun customFile(context: Context): File =
        File(context.filesDir, "components/$CUSTOM_FILE")

    /**
     * Все доступные стратегии: встроенные, авторские byedpi, список ByeByeDPI и
     * свои (импортированные). Дубликаты по аргументам отбрасываются, чтобы один
     * и тот же набор не появлялся дважды.
     */
    fun all(context: Context): List<Strategy> {
        val result = ArrayList<Strategy>()
        val seen = HashSet<String>()
        fun add(list: List<Strategy>) {
            list.forEach { strategy ->
                if (seen.add(strategy.args.trim())) result += strategy
            }
        }
        add(builtin)
        add(authorPresets)
        // Свои именованные конфигурации идут раньше загруженных списков: если у
        // пользователя есть свой вариант с теми же аргументами, показываем его.
        add(loadNamed(context))
        add(loadDownloaded(context))
        add(loadImported(context))
        return result
    }

    /** Свои конфигурации с именами ([CustomPresets]) в виде обычных стратегий. */
    fun loadNamed(context: Context): List<Strategy> =
        CustomPresets.all(context).map { preset ->
            Strategy(
                id = preset.id,
                title = preset.name,
                args = preset.args,
                origin = "custom",
                note = preset.args,
            )
        }

    fun byId(context: Context, id: String): Strategy? =
        all(context).firstOrNull { it.id == id }
            // Именованная конфигурация с аргументами, совпадающими со встроенной,
            // отбрасывается дедупликацией в all(). Но её id всё равно должен
            // находиться: иначе выбор в «Моих конфигурациях» молча падал бы на
            // базовую стратегию.
            ?: CustomPresets.all(context).firstOrNull { it.id == id }?.let { preset ->
                Strategy(
                    id = preset.id,
                    title = preset.name,
                    args = preset.args,
                    origin = "custom",
                    note = preset.args,
                )
            }

    fun resolve(context: Context, id: String): Strategy =
        byId(context, id) ?: all(context).firstOrNull() ?: builtin.first()

    /** Идентификатор «своих аргументов»: они приоритетнее выбранной стратегии. */
    const val CUSTOM_ARG_ID = "custom-args"

    /** Текущая конфигурация так, как её видит движок и пользователь. */
    data class ActiveTuning(
        val id: String,
        val title: String,
        val args: String,
        val note: String,
        val custom: Boolean,
    )

    /**
     * Что реально применяется: `customArgs` (автоподбор или ручной ввод) важнее
     * выбранной стратегии — ровно так строятся токены для byedpi. Раньше карточки
     * показывали «базовую» стратегию, хотя туннель работал на подобранных
     * аргументах.
     */
    fun active(context: Context, strategyId: String, customArgs: String): ActiveTuning =
        activeFor(byId(context, strategyId), customArgs)

    /** Чистая часть [active] — без контекста, чтобы её можно было покрыть тестами. */
    internal fun activeFor(strategy: Strategy?, customArgs: String): ActiveTuning {
        val args = customArgs.trim()
        if (args.isNotEmpty()) {
            return ActiveTuning(
                id = CUSTOM_ARG_ID,
                title = "Свои параметры",
                args = args,
                note = "Автоподбор или ручной ввод: аргументы заменяют готовую стратегию",
                custom = true,
            )
        }
        val selected = strategy ?: builtin.first()
        return ActiveTuning(selected.id, selected.title, selected.args, selected.note, false)
    }

    /** Человекочитаемый источник стратегии — для бейджа в списке. */
    fun originLabel(origin: String): String = when (origin) {
        "builtin" -> "встроенная"
        "author" -> "byedpi"
        "custom" -> "свои"
        else -> "ByeByeDPI"
    }

    fun counts(context: Context): Map<String, Int> {
        val list = all(context)
        return list.groupingBy { originLabel(it.origin) }.eachCount()
    }

    /**
     * Аргументы командной строки byedpi (без имени программы и без --ip/--port).
     *
     * Список стратегий приходит из сети (ByeByeDPI), поэтому аргументы,
     * меняющие адрес/порт прослушивания или уводящие процесс в daemon,
     * отбрасываются. Финальные --ip/--port всё равно добавляются в сервисе.
     */
    fun tokens(context: Context, strategyId: String, customArgs: String): List<String> {
        val raw = customArgs.trim().ifBlank { resolve(context, strategyId).args }
        return tokensOf(raw)
    }

    /** Токены из готовой строки аргументов — для per-domain групп. */
    fun tokensOf(rawArgs: String): List<String> {
        val parsed = rawArgs.trim()
            .replace("{sni}", FAKE_SNI)
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
        val filtered = filterTokens(parsed)
        if (filtered.dropped.isNotEmpty()) {
            LogBus.w("Стратегии", "Отброшены недопустимые аргументы byedpi: ${filtered.dropped}")
        }
        return filtered.tokens
    }

    /**
     * Описание короткой опции byedpi: берёт ли она значение и запрещена ли.
     *
     * Фильтр обязан разбирать именно грамматику getopt, а не только смотреть на
     * первый символ токена. Иначе `-Ni 0.0.0.0` (бандл `-N` + `-i`), `--i`
     * (сокращение getopt) или опция, съевшая финальный `--ip`, обходили защиту.
     */
    private data class OptionSpec(val takesValue: Boolean, val blocked: Boolean = false)

    private val SHORT_OPTIONS: Map<Char, OptionSpec> = mapOf(
        'D' to OptionSpec(false, true), // daemon
        'w' to OptionSpec(true, true),  // pidfile
        'N' to OptionSpec(false),
        'X' to OptionSpec(false),
        'U' to OptionSpec(false),
        'h' to OptionSpec(false),
        'v' to OptionSpec(false),
        'i' to OptionSpec(true, true),  // listen address
        'p' to OptionSpec(true, true),  // listen port
        'E' to OptionSpec(false, true), // transparent mode
        'I' to OptionSpec(true),
        'b' to OptionSpec(true),
        'c' to OptionSpec(true),
        'x' to OptionSpec(true),
        'F' to OptionSpec(false),
        'A' to OptionSpec(true),
        'L' to OptionSpec(true),
        'u' to OptionSpec(true),
        'T' to OptionSpec(true),
        'W' to OptionSpec(true),
        'B' to OptionSpec(true),
        'y' to OptionSpec(true, true),  // cache-file: запись в произвольный файл
        'K' to OptionSpec(true),
        'H' to OptionSpec(true),
        'V' to OptionSpec(true),
        'R' to OptionSpec(true),
        's' to OptionSpec(true),
        'd' to OptionSpec(true),
        'o' to OptionSpec(true),
        'q' to OptionSpec(true),
        'f' to OptionSpec(true),
        'S' to OptionSpec(false),
        'n' to OptionSpec(true),
        't' to OptionSpec(true),
        'l' to OptionSpec(true),
        'O' to OptionSpec(true),
        'Q' to OptionSpec(true),
        'e' to OptionSpec(true),
        'M' to OptionSpec(true),
        'r' to OptionSpec(true),
        'm' to OptionSpec(true),
        'a' to OptionSpec(true),
        'g' to OptionSpec(true),
        'Z' to OptionSpec(false),
        'z' to OptionSpec(true),
        'Y' to OptionSpec(false),
        'P' to OptionSpec(true),
        'j' to OptionSpec(true),
        'C' to OptionSpec(true),
        '0' to OptionSpec(false),
        '#' to OptionSpec(true),
        '/' to OptionSpec(true),
    )

    private val LONG_OPTIONS: Map<String, OptionSpec> = mapOf(
        "daemon" to SHORT_OPTIONS.getValue('D'),
        "pidfile" to SHORT_OPTIONS.getValue('w'),
        "no-domain" to SHORT_OPTIONS.getValue('N'),
        "no-ipv6" to SHORT_OPTIONS.getValue('X'),
        "no-udp" to SHORT_OPTIONS.getValue('U'),
        "help" to SHORT_OPTIONS.getValue('h'),
        "version" to SHORT_OPTIONS.getValue('v'),
        "ip" to SHORT_OPTIONS.getValue('i'),
        "port" to SHORT_OPTIONS.getValue('p'),
        "transparent" to SHORT_OPTIONS.getValue('E'),
        "conn-ip" to SHORT_OPTIONS.getValue('I'),
        "buf-size" to SHORT_OPTIONS.getValue('b'),
        "max-conn" to SHORT_OPTIONS.getValue('c'),
        "debug" to SHORT_OPTIONS.getValue('x'),
        "tfo" to SHORT_OPTIONS.getValue('F'),
        "auto" to SHORT_OPTIONS.getValue('A'),
        "auto-mode" to SHORT_OPTIONS.getValue('L'),
        "cache-ttl" to SHORT_OPTIONS.getValue('u'),
        "tcp-timeout" to SHORT_OPTIONS.getValue('T'),
        "tls-timeout" to SHORT_OPTIONS.getValue('W'),
        "copy" to SHORT_OPTIONS.getValue('B'),
        "cache-file" to SHORT_OPTIONS.getValue('y'),
        "proto" to SHORT_OPTIONS.getValue('K'),
        "hosts" to SHORT_OPTIONS.getValue('H'),
        "pf" to SHORT_OPTIONS.getValue('V'),
        "round" to SHORT_OPTIONS.getValue('R'),
        "split" to SHORT_OPTIONS.getValue('s'),
        "disorder" to SHORT_OPTIONS.getValue('d'),
        "oob" to SHORT_OPTIONS.getValue('o'),
        "disoob" to SHORT_OPTIONS.getValue('q'),
        "fake" to SHORT_OPTIONS.getValue('f'),
        "md5sig" to SHORT_OPTIONS.getValue('S'),
        "fake-sni" to SHORT_OPTIONS.getValue('n'),
        "ttl" to SHORT_OPTIONS.getValue('t'),
        "fake-data" to SHORT_OPTIONS.getValue('l'),
        "fake-offset" to SHORT_OPTIONS.getValue('O'),
        "fake-tls-mod" to SHORT_OPTIONS.getValue('Q'),
        "oob-data" to SHORT_OPTIONS.getValue('e'),
        "mod-http" to SHORT_OPTIONS.getValue('M'),
        "tlsrec" to SHORT_OPTIONS.getValue('r'),
        "tlsminor" to SHORT_OPTIONS.getValue('m'),
        "udp-fake" to SHORT_OPTIONS.getValue('a'),
        "def-ttl" to SHORT_OPTIONS.getValue('g'),
        "wait-send" to SHORT_OPTIONS.getValue('Z'),
        "await-int" to SHORT_OPTIONS.getValue('z'),
        "drop-sack" to SHORT_OPTIONS.getValue('Y'),
        "protect-path" to SHORT_OPTIONS.getValue('P'),
        "ipset" to SHORT_OPTIONS.getValue('j'),
        "connect-to" to SHORT_OPTIONS.getValue('C'),
        "rst" to SHORT_OPTIONS.getValue('0'),
        "comment" to SHORT_OPTIONS.getValue('#'),
        "cache-merge" to SHORT_OPTIONS.getValue('/'),
    )

    data class TokenFilterResult(val tokens: List<String>, val dropped: List<String>)

    /**
     * Оставляет только заранее известные опции byedpi с их значениями.
     *
     * Важны три свойства:
     *  * запрещённые опции удаляются целиком, включая значение;
     *  * опция, которой не хватает значения в конце строки, удаляется — иначе
     *    она съест добавленный сервисом `--ip 127.0.0.1`;
     *  * «висячие» значения и неизвестные опции не остаются перед финальными
     *    `--ip/--port`: они могли бы остановить разбор getopt до них.
     */
    internal fun filterTokens(parsed: List<String>): TokenFilterResult {
        val kept = ArrayList<String>(parsed.size)
        val dropped = ArrayList<String>()
        var index = 0
        while (index < parsed.size) {
            val token = parsed[index]

            if (token == "--") {
                dropped += token
                index++
                continue
            }

            if (token.startsWith("--")) {
                val equal = token.indexOf('=')
                val name = if (equal >= 0) token.substring(2, equal) else token.substring(2)
                val attached = if (equal >= 0) token.substring(equal + 1) else null
                val spec = LONG_OPTIONS[name]
                when {
                    spec == null -> {
                        // Сокращения getopt (--po) и неизвестные опции запрещены.
                        dropped += token
                        index++
                    }
                    spec.takesValue && !spec.blocked -> {
                        if (attached != null) {
                            kept += token
                            index++
                        } else if (index + 1 < parsed.size) {
                            kept += token
                            kept += parsed[index + 1]
                            index += 2
                        } else {
                            dropped += token
                            index++
                        }
                    }
                    spec.takesValue -> {
                        dropped += token
                        if (attached == null && index + 1 < parsed.size) {
                            dropped += parsed[index + 1]
                            index += 2
                        } else {
                            index++
                        }
                    }
                    // Опция без значения не имеет права быть с "=значением".
                    attached != null || spec.blocked -> {
                        dropped += token
                        index++
                    }
                    else -> {
                        kept += token
                        index++
                    }
                }
                continue
            }

            if (token.startsWith("-") && token.length > 1) {
                val cluster = token.substring(1)
                var pos = 0
                var safe = true
                var consumeNext = false
                var blockedNeedsNext = false
                while (pos < cluster.length) {
                    val spec = SHORT_OPTIONS[cluster[pos]]
                    if (spec == null) {
                        safe = false
                        break
                    }
                    if (spec.blocked) {
                        safe = false
                        // Если значение запрещённой опции идёт отдельным токеном,
                        // забираем и его, чтобы оно не осталось висячим.
                        blockedNeedsNext = spec.takesValue && pos == cluster.lastIndex
                        break
                    }
                    if (spec.takesValue) {
                        val attached = pos < cluster.lastIndex
                        if (!attached) {
                            // Значение идёт следующим токеном. Если его нет —
                            // опцию нельзя оставлять: она съест финальный --ip.
                            if (index + 1 >= parsed.size) {
                                safe = false
                            } else {
                                consumeNext = true
                            }
                        }
                        pos = cluster.length
                    } else {
                        pos++
                    }
                }

                if (safe) {
                    kept += token
                    if (consumeNext) kept += parsed[index + 1]
                    index += if (consumeNext) 2 else 1
                } else {
                    dropped += token
                    if (blockedNeedsNext && index + 1 < parsed.size) {
                        dropped += parsed[index + 1]
                        index += 2
                    } else {
                        index++
                    }
                }
                continue
            }

            // Одиночный токен без дефиса не является опцией. В командной строке
            // byedpi он не нужен, но может остановить getopt перед --ip/--port.
            dropped += token
            index++
        }
        return TokenFilterResult(kept, dropped)
    }

    /**
     * Список стратегий ByeByeDPI.
     *
     * Берём скачанный файл, а если его ещё нет (первый запуск без сети, обновление
     * компонентов не проходило) — встроенную копию из `assets`. Раньше в такой
     * ситуации оставались только 13 встроенных и авторских наборов, и тест
     * стратегий показывал «13» вместо полного списка.
     */
    fun loadDownloaded(context: Context): List<Strategy> {
        val file = componentFile(context)
        if (file.exists()) {
            val parsed = runCatching { parse(file.readText(), "upstream", "s") }
                .onFailure { LogBus.w("Стратегии", "Список стратегий повреждён: ${it.message}") }
                .getOrDefault(emptyList())
            if (parsed.size >= MIN_DOWNLOADED) return parsed
            LogBus.w("Стратегии", "Скачанный список слишком короткий — беру встроенный")
        }
        return loadBundled(context)
    }

    /** Встроенная копия списка ByeByeDPI (GPL-3.0), используется до первого обновления. */
    private fun loadBundled(context: Context): List<Strategy> = runCatching {
        context.assets.open(BUNDLED_FILE).bufferedReader().use { reader ->
            parse(reader.readText(), "upstream", "b")
        }
    }.onFailure {
        LogBus.w("Стратегии", "Встроенный список недоступен: ${it.message}")
    }.getOrDefault(emptyList())

    fun loadImported(context: Context): List<Strategy> {
        val file = customFile(context)
        if (!file.exists()) return emptyList()
        return runCatching { parse(file.readText(), "custom", "c") }
            .onFailure { LogBus.w("Стратегии", "Свой список повреждён: ${it.message}") }
            .getOrDefault(emptyList())
    }

    fun parse(text: String, origin: String = "upstream", idPrefix: String = "s"): List<Strategy> {
        val result = ArrayList<Strategy>()
        var index = 0
        text.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            // Стратегия byedpi всегда начинается с флага: так отсекается HTML и мусор
            // при неудачном скачивании списка.
            if (!line.startsWith("-")) return@forEach
            index++
            val flags = line.split(Regex("\\s+")).filter { it.startsWith("-") }
            val label = flags.take(3).joinToString(" ").ifBlank { "набор аргументов" }
            result += Strategy(
                id = "$idPrefix$index-${line.hashCode().toUInt().toString(16).take(4)}",
                title = "$index. $label",
                args = line,
                origin = origin,
                note = summarize(line),
            )
        }
        return result
    }

    private fun summarize(args: String): String {
        val flags = args.split(Regex("\\s+")).filter { it.startsWith("-") }
        return flags.take(4).joinToString(" ") + if (flags.size > 4) " …" else ""
    }

    fun saveDownloaded(context: Context, text: String): Int {
        val parsed = parse(text)
        if (parsed.size < MIN_DOWNLOADED) {
            throw IllegalStateException("В списке только ${parsed.size} стратегий — похоже, это не тот файл")
        }
        val file = componentFile(context)
        file.parentFile?.mkdirs()
        file.writeText(text)
        LogBus.i("Стратегии", "Загружено стратегий: ${parsed.size}")
        return parsed.size
    }

    /** Свои стратегии: по одной строке аргументов, как в списке ByeByeDPI. */
    fun saveImported(context: Context, text: String): Int {
        val parsed = parse(text, "custom", "c")
        if (parsed.isEmpty()) {
            throw IllegalStateException("Не найдено ни одной строки с аргументами — они должны начинаться с «-»")
        }
        val file = customFile(context)
        file.parentFile?.mkdirs()
        file.writeText(parsed.joinToString("\n") { it.args })
        LogBus.i("Стратегии", "Импортировано своих стратегий: ${parsed.size}")
        return parsed.size
    }

    fun clearImported(context: Context) {
        customFile(context).delete()
        LogBus.i("Стратегии", "Свой список стратегий очищен")
    }
}
