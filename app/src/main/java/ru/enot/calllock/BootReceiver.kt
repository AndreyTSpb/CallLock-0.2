package ru.enot.calllock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Отмечает загрузку в журнале и поднимает сервис, если включён постоянный
 * режим. Если записи о загрузке в журнале не появляется — значит прошивка
 * не даёт приложению стартовать и нужен автозапуск в её настройках.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Prefs(context).lastState = CallGuardService.IDLE
        CallGuardService.forget()
        Journal.always(context, "устройство загружено, приложение получило BOOT_COMPLETED")
        CallGuardService.ensureRunning(context)
    }
}
