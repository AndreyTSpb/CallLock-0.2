package ru.enot.calllock

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Журнал событий.
 *
 * На этом этапе он важнее самой блокировки: прошивка MT6739 может присылать
 * состояния звонка не так, как стоковый Android, и увидеть это можно только
 * по живым звонкам. Файл лежит в каталоге приложения на внешней памяти —
 * его видно любым файловым менеджером и можно вытащить через adb без рута.
 *
 * Запись идёт в отдельном потоке: она приходится ровно на момент звонка,
 * а eMMC на Go Edition медленная.
 */
object Journal {

    private const val TAG = "CallLock"
    private const val MAX_BYTES = 128 * 1024L

    private val stamp = SimpleDateFormat("dd.MM HH:mm:ss.SSS", Locale.US)

    private val writer: Handler by lazy {
        val t = HandlerThread("journal")
        t.start()
        Handler(t.looper)
    }

    fun file(ctx: Context): File {
        val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        return File(dir, "journal.log")
    }

    @Volatile
    private var verbose: Boolean? = null

    /** Вызывается с экрана, когда галочку переключили. */
    fun setVerbose(value: Boolean) {
        verbose = value
    }

    private fun isVerbose(ctx: Context): Boolean {
        val cached = verbose
        if (cached != null) return cached
        val value = Prefs(ctx).debugLog
        verbose = value
        return value
    }

    /** Подробная хроника. Пишется, только когда сбор журнала включён. */
    fun log(ctx: Context, message: String) {
        if (!isVerbose(ctx)) return
        write(ctx, message)
    }

    /**
     * Важное: ошибки, смена прав, изменение настроек. Пишется всегда,
     * независимо от галочки — иначе потом не с чем будет разбираться.
     */
    fun always(ctx: Context, message: String) {
        write(ctx, message)
    }

    private fun write(ctx: Context, message: String) {
        // Время берём здесь, а не в фоне, иначе порядок строк поедет.
        // SimpleDateFormat не потокобезопасен — форматируем под замком.
        val line = synchronized(stamp) { stamp.format(Date()) } + "  " + message
        Log.i(TAG, line)
        val app = ctx.applicationContext
        writer.post { append(app, line) }
    }

    @Synchronized
    private fun append(ctx: Context, line: String) {
        try {
            val f = file(ctx)
            f.parentFile?.mkdirs()
            f.appendText(line + "\n")
            if (f.length() > MAX_BYTES) trim(f)
        } catch (e: Exception) {
            Log.w(TAG, "не удалось записать журнал: " + e)
        }
    }

    /** Последние [lines] строк, новые снизу. */
    @Synchronized
    fun tail(ctx: Context, lines: Int): String {
        return try {
            val f = file(ctx)
            if (!f.exists()) return "журнал пуст"
            val all = f.readLines()
            if (all.isEmpty()) "журнал пуст" else all.takeLast(lines).joinToString("\n")
        } catch (e: Exception) {
            "не удалось прочитать журнал: " + e
        }
    }

    @Synchronized
    fun readAll(ctx: Context): String {
        return try {
            val f = file(ctx)
            if (f.exists()) f.readText() else ""
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * Очистка идёт через ту же очередь, что и запись: иначе уже поставленные
     * в очередь строки допишутся после неё и журнал очистится не полностью.
     */
    fun clear(ctx: Context) {
        val app = ctx.applicationContext
        writer.post {
            synchronized(Journal) {
                try {
                    file(app).writeText("")
                } catch (e: Exception) {
                    Log.w(TAG, "не удалось очистить журнал: " + e)
                }
            }
        }
    }

    private fun trim(f: File) {
        try {
            val kept = f.readLines().takeLast(600)
            f.writeText(kept.joinToString("\n") + "\n")
        } catch (e: Exception) {
            f.writeText("")
        }
    }
}
