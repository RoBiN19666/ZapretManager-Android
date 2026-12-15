package io.github.robin19666.zapretmanager.byedpi

import io.github.robin19666.zapretmanager.core.LogBus

/**
 * JNI-обёртка над libzapretnative.so (byedpi + hev-socks5-tunnel).
 * Библиотека грузится лениво: без неё интерфейс продолжает работать и честно
 * сообщает причину, почему ускорение недоступен.
 */
object Native {
    private var loaded = false
    private var loadError: String? = null

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        if (loadError != null) return false
        return try {
            System.loadLibrary("zapretnative")
            loaded = true
            LogBus.i("Движок", "Нативная библиотека загружена: ${runCatching { buildInfo() }.getOrDefault("?")}")
            true
        } catch (t: Throwable) {
            loadError = t.message ?: t.javaClass.simpleName
            LogBus.e("Движок", "Не удалось загрузить libzapretnative.so: $loadError")
            false
        }
    }

    fun unavailableReason(): String? = loadError

    /**
     * Проверка «движок жив» без риска уронить процесс. Если библиотека не
     * загрузилась (или в ней нет нужного символа), JNI бросает
     * UnsatisfiedLinkError — раньше это валило сервис `:native` и движок
     * оставался лежать; теперь считаем, что он не работает, и пишем причину.
     */
    fun isByedpiRunning(): Boolean = ensureLoaded() && runCatching { byedpiRunning() }.getOrElse { t ->
        loadError = t.message ?: t.javaClass.simpleName
        LogBus.e("Движок", "byedpiRunning недоступен: ${loadError}")
        false
    }

    /**
     * byedpi должен слушать только loopback. Проверка по сокету защищает от
     * ситуации, когда порт 1080 заняло другое приложение или параметры bind
     * всё же просочились из аргументов.
     */
    fun isByedpiListeningOnLoopback(port: Int): Boolean =
        ensureLoaded() && runCatching { byedpiListenLoopback(port) }.getOrDefault(false)

    fun isTunnelRunning(): Boolean = ensureLoaded() && runCatching { tunnelRunning() }.getOrDefault(false)

    fun startByedpiSafe(args: Array<String>): Int = runCatching { startByedpi(args) }.getOrElse { t ->
        loadError = t.message ?: t.javaClass.simpleName
        LogBus.e("Движок", "startByedpi недоступен: ${loadError}")
        -1
    }

    fun stopByedpiSafe(): Int = runCatching { stopByedpi() }.getOrDefault(-1)

    external fun startByedpi(args: Array<String>): Int
    external fun stopByedpi(): Int
    external fun byedpiRunning(): Boolean
    external fun byedpiListenLoopback(port: Int): Boolean
    external fun tunnelRunning(): Boolean
    external fun startTunnel(config: String, fd: Int): Int
    external fun stopTunnel()
    external fun lastError(): String
    external fun buildInfo(): String
}
