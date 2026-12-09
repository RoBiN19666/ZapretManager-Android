package io.github.robin19666.zapretmanager.core

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.robin19666.zapretmanager.R
import io.github.robin19666.zapretmanager.byedpi.ByeDpiVpnService
import io.github.robin19666.zapretmanager.byedpi.DpiEngine
import io.github.robin19666.zapretmanager.tgproxy.TgProxyService

/**
 * Внешний «будильник» для движков.
 *
 * `START_STICKY` и foreground-уведомление помогают не всегда: ColorOS/realme UI
 * (App Quick Freeze), HyperOS и EMUI умеют выгружать процесс целиком, после чего
 * сервис не перезапускается до открытия приложения. Раз в 15 минут проверяем,
 * что порты движков реально слушают, и поднимаем нужный сервис.
 *
 * Если Android 12+ не разрешает старт foreground-сервиса из фона (нет исключения
 * из оптимизации батареи), показываем уведомление с кнопкой запуска: нажатие
 * пользователя — разрешённый старт.
 */
object KeepAlive {
    internal const val ACTION = "io.github.robin19666.zapretmanager.KEEPALIVE"
    private const val REQUEST_CODE = 7301
    private const val ALERT_REQUEST_TG = 7302
    private const val ALERT_REQUEST_DPI = 7303
    const val INTERVAL_MS = 10 * 60 * 1000L

    /** Планирует регулярную проверку, если хотя бы один движок должен работать. */
    fun ensure(context: Context) {
        val app = context.applicationContext
        if (EngineMemory.dpiWanted(app) || EngineMemory.tgWanted(app)) {
            schedule(app, INTERVAL_MS)
        } else {
            cancel(app)
        }
    }

    /** Быстрый повтор после свайпа задачи/убийства сервиса системой. */
    fun scheduleSoon(context: Context) {
        val app = context.applicationContext
        if (EngineMemory.dpiWanted(app) || EngineMemory.tgWanted(app)) {
            schedule(app, 3_000L)
        }
    }

    fun schedule(context: Context, delayMs: Long) {
        val app = context.applicationContext
        val manager = app.getSystemService(AlarmManager::class.java) ?: return
        val pending = pendingIntent(app)
        val trigger = SystemClock.elapsedRealtime() + delayMs
        runCatching {
            // Иnexact-будильник не требует SCHEDULE_EXACT_ALARM и не блокируется
            // Doze; при включённом исключении из оптимизации батареи этого хватает
            // и для старта foreground-сервиса.
            manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pending)
        }.onFailure { LogBus.w("Фон", "Не удалось запланировать проверку: ${it.message}") }
    }

    fun cancel(context: Context) {
        val app = context.applicationContext
        val manager = app.getSystemService(AlarmManager::class.java) ?: return
        runCatching { manager.cancel(pendingIntent(app)) }
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, KeepAliveReceiver::class.java).setAction(ACTION)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    internal fun startTgFromReceiver(context: Context): Boolean =
        runCatching {
            TgProxyService.start(context)
            true
        }.getOrElse {
            LogBus.w("Фон", "Не удалось поднять Telegram-прокси: ${it.javaClass.simpleName}: ${it.message}")
            notifyStartRequired(context, tg = true)
            false
        }

    internal fun startDpiFromReceiver(context: Context): Boolean =
        runCatching {
            ByeDpiVpnService.start(context)
            true
        }.getOrElse {
            LogBus.w("Фон", "Не удалось поднять ускорение: ${it.javaClass.simpleName}: ${it.message}")
            notifyStartRequired(context, tg = false)
            false
        }

    /**
     * Android 12+ мог запретить фоновый старт FGS. Показываем уведомление:
     * нажатие по нему — уже пользовательское действие, старт разрешён.
     */
    @SuppressLint("MissingPermission")
    private fun notifyStartRequired(context: Context, tg: Boolean) {
        if (!Notifications.canPost(context)) return
        val service = if (tg) TgProxyService::class.java else ByeDpiVpnService::class.java
        val action = if (tg) TgProxyService.ACTION_START else ByeDpiVpnService.ACTION_START
        val intent = Intent(context, service).setAction(action)
        val pending = PendingIntent.getForegroundService(
            context,
            if (tg) ALERT_REQUEST_TG else ALERT_REQUEST_DPI,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val label = context.getString(if (tg) R.string.channel_tgproxy else R.string.channel_tunnel)
        runCatching {
            val notification = NotificationCompat.Builder(context, Notifications.CH_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_lock)
                .setContentTitle(context.getString(R.string.notif_bg_stopped_title))
                .setContentText(context.getString(R.string.notif_bg_stopped_text, label))
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText(context.getString(R.string.notif_bg_stopped_text, label)),
                )
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(pending)
                .build()
            NotificationManagerCompat.from(context).notify(Notifications.ID_ALERT, notification)
        }.onFailure { LogBus.w("Фон", "Не удалось показать уведомление: ${it.message}") }
    }
}

/** Проверяет движки после сна/выгрузки и при свайпе задачи. */
class KeepAliveReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != KeepAlive.ACTION) return
        Settings.init(context)
        KeepAlive.schedule(context, KeepAlive.INTERVAL_MS)

        val tgWanted = EngineMemory.tgWanted(context)
        val dpiWanted = EngineMemory.dpiWanted(context)
        if (!tgWanted && !dpiWanted) {
            KeepAlive.cancel(context)
            return
        }

        if (tgWanted) {
            val port = runCatching { Settings.current().tgPort }.getOrDefault(0)
            if (port <= 0 || !Ports.isListening(port)) {
                if (EngineMemory.allowRestart(context, EngineMemory.KIND_TG)) {
                    LogBus.w("Фон", "Telegram-прокси не слушает $port — поднимаю после остановки системой")
                    KeepAlive.startTgFromReceiver(context)
                }
            }
        }

        if (dpiWanted && !Ports.isListening(ByeDpiVpnService.SOCKS_PORT)) {
            if (EngineMemory.allowRestart(context, EngineMemory.KIND_DPI)) {
                val prepared = runCatching { DpiEngine.prepareIntent(context) }.getOrNull()
                if (prepared == null) {
                    LogBus.w(
                        "Фон",
                        "Ускорение не слушает ${ByeDpiVpnService.SOCKS_PORT} — поднимаю после остановки системой",
                    )
                    KeepAlive.startDpiFromReceiver(context)
                }
            }
        }
    }
}
