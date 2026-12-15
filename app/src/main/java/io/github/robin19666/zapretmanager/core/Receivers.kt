package io.github.robin19666.zapretmanager.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.IntentCompat
import io.github.robin19666.zapretmanager.byedpi.ByeDpiVpnService
import io.github.robin19666.zapretmanager.byedpi.DpiEngine
import io.github.robin19666.zapretmanager.tgproxy.TgProxyService

/** Автозапуск после перезагрузки — только если пользователь включил это в настройках. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        Settings.init(context)
        val settings = Settings.current()

        // После перезагрузки не поднимаем движок, который работал до неё, если
        // пользователь не включил автозапуск: иначе KeepAlive обходил бы настройку.
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
            if (!settings.autostartDpi) EngineMemory.setDpiWanted(context, false)
            if (!settings.autostartTg) EngineMemory.setTgWanted(context, false)
        }

        // Штатное обновление: открываем приложение и возвращаем движки, которые работали.
        if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val update = UpdateState.pending(context)
            if (update != null) {
                UpdateState.clear(context)
                Notifications.cancelInstalling(context)
                val version = runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull().orEmpty()
                Notifications.notifyUpdated(context, version)
                LogBus.i(
                    "Обновление",
                    "Установлено $version. Возвращаю движки: DPI=${update.dpiWasRunning}, Telegram=${update.tgWasRunning}",
                )
                runCatching {
                    context.startActivity(
                        Intent(context, io.github.robin19666.zapretmanager.ui.MainActivity::class.java)
                            .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
                            )
                    )
                }
                if (update.dpiWasRunning) {
                    runCatching {
                        if (DpiEngine.prepareIntent(context) == null) ByeDpiVpnService.start(context)
                    }.onFailure { Log.w("BootReceiver", "dpi после обновления: ${it.message}") }
                }
                if (update.tgWasRunning) {
                    runCatching { TgProxyService.start(context) }
                        .onFailure { Log.w("BootReceiver", "tg после обновления: ${it.message}") }
                }
                KeepAlive.ensure(context)
                return
            }
        }

        LogBus.i("Автозапуск", "Событие $action: ускорение=${settings.autostartDpi}, прокси=${settings.autostartTg}")

        if (settings.autostartDpi) {
            runCatching {
                val pending = DpiEngine.prepareIntent(context)
                if (pending == null) {
                    ByeDpiVpnService.start(context)
                } else {
                    LogBus.w("Автозапуск", "Нет VPN-разрешения — ускорение не запущен")
                }
            }.onFailure { Log.e("BootReceiver", "dpi: ${it.message}") }
        }
        if (settings.autostartTg) {
            runCatching { TgProxyService.start(context) }
                .onFailure { Log.e("BootReceiver", "tg: ${it.message}") }
        }
        // Будильники не переживают перезагрузку: восстанавливаем сторож.
        KeepAlive.ensure(context)
    }
}

/** Результат установки APK из системного установщика. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val status = intent?.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, -1) ?: -1
        val message = intent?.getStringExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (status) {
            android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = intent?.let {
                    IntentCompat.getParcelableExtra(it, Intent.EXTRA_INTENT, Intent::class.java)
                }
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirm) }
                }
            }
            android.content.pm.PackageInstaller.STATUS_SUCCESS -> {
                LogBus.i("Обновление", "APK установлен: ${message.orEmpty()}")
                val version = runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull().orEmpty()
                Notifications.notifyUpdated(context, version)
                // Best effort: попробуем открыть приложение; если система
                // заблокирует — останется уведомление с contentIntent.
                UpdateState.scheduleRelaunch(context)
            }
            else ->
                LogBus.e("Обновление", "Установка не удалась ($status): ${message.orEmpty()}")
        }
    }
}
