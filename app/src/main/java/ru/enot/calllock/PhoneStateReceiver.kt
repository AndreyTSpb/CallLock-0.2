package ru.enot.calllock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager

/**
 * Точка входа приложения во время звонка.
 *
 * PHONE_STATE входит в список исключений из ограничений на неявные broadcast'ы
 * (Android 8+), поэтому приходит даже выгруженному приложению и сам поднимает
 * процесс. Именно поэтому постоянный фоновый сервис не нужен.
 */
class PhoneStateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return

        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
        if (state.isNullOrEmpty()) {
            Journal.log(context, "broadcast PHONE_STATE без состояния")
            return
        }

        Journal.log(context, "broadcast PHONE_STATE = " + state)
        CallGuardService.deliver(context, state, "broadcast")
    }
}
