package io.github.robin19666.zapretmanager.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL

data class SiteCheck(
    val name: String,
    val host: String,
    val ok: Boolean,
    val millis: Long,
    val detail: String,
)

/**
 * Быстрая проверка доступности сервисов.
 *
 * Если ускорение соединения включён, запросы идут через SOCKS5-порт byedpi — то есть
 * ровно тем путём, которым ходит обычный трафик, с применением desync.
 * Без туннеля проверяется прямое соединение.
 *
 * Telegram здесь сознательно нет: `web.telegram.org` — обычный HTTPS-сайт, он не
 * показывает, работает ли MTProto в приложении. Для Telegram есть отдельная
 * проверка локального прокси на экране «Прокси».
 */
object NetCheck {
    private data class Target(
        val name: String,
        val url: String,
        val host: String,
        /** Какой код действительно означает «сервис доступен». */
        val expected: IntRange,
    )

    private val targets = listOf(
        Target("YouTube", "https://www.youtube.com/generate_204", "youtube.com", 204..204),
        Target("Discord", "https://discord.com/api/v9/gateway", "discord.com", 200..299),
        Target("Cloudflare", "https://cp.cloudflare.com/generate_204", "cloudflare.com", 204..204),
        // robots.txt — маленький стабильный ответ 200 без авторизации и редиректов.
        // Проверяем именно www.instagram.com: DPI обычно смотрит на SNI этого домена.
        Target("Instagram", "https://www.instagram.com/robots.txt", "instagram.com", 200..299),
    )

    /**
     * @param socksPort порт byedpi: запросы к сервисам пойдут через туннель с desync.
     * @param timeoutMs таймаут одного запроса.
     * @param quick первые три цели: для сторожа и чернового прохода автоподбора,
     *   финальная проверка и тест стратегий всегда идут по всем целям.
     */
    suspend fun run(
        socksPort: Int? = null,
        timeoutMs: Int = 7_000,
        quick: Boolean = false,
    ): List<SiteCheck> = withContext(Dispatchers.IO) {
        val proxy = if (socksPort != null && socksPort > 0) {
            Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))
        } else {
            Proxy.NO_PROXY
        }
        val list = if (quick) targets.take(3) else targets
        // Проверки независимы, поэтому идут параллельно: одна медленная цель
        // больше не растягивает весь прогон и не «съедает» таймаут остальных.
        coroutineScope {
            list.map { target ->
                async { checkWithRetry(target, proxy, timeoutMs) }
            }.awaitAll()
        }
    }

    /**
     * Один быстрый повтор только для «мгновенных» сбоев (reset/refused). Долгий
     * таймаут не повторяем: это не случайность, а заблокированный путь, и второй
     * такой же таймаут лишь удлинил бы перебор стратегий.
     */
    private suspend fun checkWithRetry(target: Target, proxy: Proxy, timeoutMs: Int): SiteCheck {
        val first = checkOnce(target, proxy, timeoutMs)
        // Код ответа уже получен — повтор не изменит 403/редирект, только замедлит
        // перебор. Повторяем лишь сетевые сбои, которые успели произойти быстро.
        if (first.ok || first.detail.startsWith("HTTP") || first.millis >= timeoutMs / 2) {
            return first
        }
        delay(250)
        return checkOnce(target, proxy, timeoutMs)
    }

    private fun checkOnce(target: Target, proxy: Proxy, timeoutMs: Int): SiteCheck {
        val started = System.currentTimeMillis()
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(target.url).openConnection(proxy) as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                requestMethod = "GET"
                setRequestProperty("User-Agent", "ZapretManager-Android")
                setRequestProperty("Cache-Control", "no-cache")
            }
            val code = connection.responseCode
            val elapsed = System.currentTimeMillis() - started
            val ok = code in target.expected
            SiteCheck(
                name = target.name,
                host = target.host,
                ok = ok,
                millis = elapsed,
                detail = if (ok) {
                    "HTTP $code"
                } else {
                    // Раньше любой 2xx–4xx считался успехом, поэтому редирект
                    // провайдера на заглушку или 403 от DPI выглядели как «работает».
                    "HTTP $code, ожидался ${expectedText(target.expected)}"
                },
            )
        } catch (t: Throwable) {
            SiteCheck(
                name = target.name,
                host = target.host,
                ok = false,
                millis = System.currentTimeMillis() - started,
                detail = t.message?.take(50) ?: t.javaClass.simpleName,
            )
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun expectedText(range: IntRange): String =
        if (range.first == range.last) range.first.toString() else "${range.first}..${range.last}"

    /**
     * TCP-проверка локального прокси Telegram.
     *
     * Это единственный честный «дешёвый» признак: MTProto-рукопожатие требует
     * реального клиента, поэтому проверяем, что порт принимает соединения, и
     * добавляем статус маршрута от рантайма, если он известен.
     */
    suspend fun checkTgProxy(port: Int, routeReady: Boolean? = null): SiteCheck =
        withContext(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            val detail = when (routeReady) {
                true -> "порт открыт, маршрут подтверждён"
                false -> "порт открыт, маршрут не подтверждён"
                null -> "порт открыт"
            }
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 1500)
                }
                SiteCheck(
                    "Telegram-прокси",
                    "127.0.0.1:$port",
                    // Открытый порт без подтверждённого маршрута — это ещё не рабочий прокси.
                    ok = routeReady != false,
                    System.currentTimeMillis() - started,
                    detail,
                )
            } catch (t: Throwable) {
                SiteCheck(
                    "Telegram-прокси",
                    "127.0.0.1:$port",
                    false,
                    System.currentTimeMillis() - started,
                    t.message?.take(50) ?: "недоступен",
                )
            }
        }
}
