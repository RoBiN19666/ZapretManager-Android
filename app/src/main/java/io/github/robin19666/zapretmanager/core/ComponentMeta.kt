package io.github.robin19666.zapretmanager.core

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * `files/components/meta.json` — установленные версии компонентов.
 *
 * Файл правят два владельца (`UpdateManager` и `CfDomains`), причём второй —
 * ещё и из процесса `:tg`. Прямое чтение-изменение-запись теряло поля: например,
 * обновление стратегий затирало метку времени пула CF-доменов. Внутри процесса
 * правку защищает мьютекс, между процессами — файловая блокировка, а `.tmp`-файл
 * защищает от обрезанного JSON при аварийном завершении.
 */
object ComponentMeta {
    const val FILE_PATH = "components/meta.json"

    private val lock = Any()

    private fun file(context: Context): File = File(context.filesDir, FILE_PATH)

    fun read(context: Context): JSONObject = synchronized(lock) { readLocked(context) }

    private fun readLocked(context: Context): JSONObject =
        runCatching { JSONObject(file(context).readText()) }.getOrDefault(JSONObject())

    /** Атомарная правка: чтение, изменение и запись под одним замком. */
    fun update(context: Context, block: (JSONObject) -> Unit) {
        synchronized(lock) {
            runCatching {
                val target = file(context)
                target.parentFile?.mkdirs()
                // synchronized защищает только этот процесс. :tg пишет тот же
                // meta.json из другого процесса, поэтому нужна еще и блокировка
                // файла. Иначе два .tmp-файла с одним именем могли затереть друг
                // друга и потерять обновлённые поля.
                val lockFile = File(target.parentFile, "${target.name}.lock")
                RandomAccessFile(lockFile, "rw").use { raf ->
                    raf.channel.lock().use {
                        val json = readLocked(context)
                        block(json)
                        val temp = File(target.parentFile, "${target.name}.tmp")
                        temp.writeText(json.toString(2))
                        if (!temp.renameTo(target)) {
                            target.writeText(json.toString(2))
                            temp.delete()
                        }
                    }
                }
            }.onFailure {
                LogBus.w("Компоненты", "Не удалось сохранить meta.json: ${it.message}")
            }
        }
    }
}
