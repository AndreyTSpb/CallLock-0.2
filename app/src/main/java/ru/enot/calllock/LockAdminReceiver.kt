package ru.enot.calllock

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent

class LockAdminReceiver : DeviceAdminReceiver() {

    override fun onEnabled(context: Context, intent: Intent) {
        Journal.always(context, "администратор устройства включён")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        Journal.always(context, "администратор устройства отключён")
    }

    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        return "Блокировка экрана во время разговора перестанет работать."
    }
}
