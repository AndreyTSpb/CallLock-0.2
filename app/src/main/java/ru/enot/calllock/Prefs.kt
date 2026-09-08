package ru.enot.calllock

import android.content.Context
import android.content.SharedPreferences

/**
 * Настройки. Значения по умолчанию выбраны по плану:
 * исходящий блокируется через 5 секунд (успеть услышать гудки и нажать
 * громкую связь), входящий — через 2 секунды после ответа.
 */
class Prefs(ctx: Context) {

    private val sp: SharedPreferences =
        ctx.applicationContext.getSharedPreferences("calllock", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    var lockOutgoing: Boolean
        get() = sp.getBoolean("lock_outgoing", true)
        set(v) = sp.edit().putBoolean("lock_outgoing", v).apply()

    var lockIncoming: Boolean
        get() = sp.getBoolean("lock_incoming", true)
        set(v) = sp.edit().putBoolean("lock_incoming", v).apply()

    /** Повторная блокировка после того, как человек разбудил экран кнопкой. */
    var relock: Boolean
        get() = sp.getBoolean("relock", true)
        set(v) = sp.edit().putBoolean("relock", v).apply()

    /**
     * Постоянный режим: сервис висит в шторке всё время и не ждёт, пока его
     * поднимет broadcast. На Qin F22 без этого приложение просто не узнаёт
     * о звонке — прошивка выгружает процесс и события до него не доходят.
     */
    var persistent: Boolean
        get() = sp.getBoolean("persistent", true)
        set(v) = sp.edit().putBoolean("persistent", v).apply()

    /**
     * Подробный журнал. Выключенный не заглушает всё: ошибки и важные
     * события пишутся всегда, иначе разбирать будущие сбои будет не по чему.
     */
    var debugLog: Boolean
        get() = sp.getBoolean("debug_log", true)
        set(v) = sp.edit().putBoolean("debug_log", v).apply()

    var wakeOnCallEnd: Boolean
        get() = sp.getBoolean("wake_on_end", false)
        set(v) = sp.edit().putBoolean("wake_on_end", v).apply()

    /** Задержки в секундах — так их удобнее вводить с цифровой клавиатуры. */
    var delayOutgoingSec: Int
        get() = sp.getInt("delay_out_s", 5)
        set(v) = sp.edit().putInt("delay_out_s", clamp(v)).apply()

    var delayIncomingSec: Int
        get() = sp.getInt("delay_in_s", 2)
        set(v) = sp.edit().putInt("delay_in_s", clamp(v)).apply()

    var relockSec: Int
        get() = sp.getInt("relock_s", 4)
        set(v) = sp.edit().putInt("relock_s", clamp(v)).apply()

    val delayOutgoingMs: Long get() = delayOutgoingSec * 1000L
    val delayIncomingMs: Long get() = delayIncomingSec * 1000L
    val relockMs: Long get() = relockSec * 1000L

    private fun clamp(v: Int): Int = if (v < 0) 0 else if (v > 120) 120 else v

    /**
     * Направление текущего звонка. На диске, потому что если процесс убили
     * посреди разговора, восстановить его больше неоткуда.
     */
    var lastDirection: String
        get() = sp.getString("last_direction", CallGuardService.DIR_OUT) ?: CallGuardService.DIR_OUT
        set(v) = sp.edit().putString("last_direction", v).apply()

    /**
     * Последнее известное состояние звонка. Хранится на диске, потому что
     * процесс может быть убит между RINGING и OFFHOOK, а без предыдущего
     * состояния не отличить входящий от исходящего.
     */
    var lastState: String
        get() = sp.getString("last_state", CallGuardService.IDLE) ?: CallGuardService.IDLE
        set(v) = sp.edit().putString("last_state", v).apply()
}
