package ru.enot.calllock

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * Проверки, ради которых существует эта первая сборка. Каждая отвечает
 * на вопрос из плана, на который нельзя ответить по документации.
 */
object Diagnostics {

    /** Кнопка питания во время разговора завершает вызов вместо гашения экрана. */
    private const val KEY_INCALL_POWER = "incall_power_button_behavior"
    private const val BEHAVIOR_HANGUP = 2

    fun hasPhonePermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED

    fun isBatteryUnrestricted(ctx: Context): Boolean {
        return try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(ctx.packageName)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * true — Power кладёт трубку. Это ломает выбранный способ разблокировки,
     * поэтому проверяется отдельным пунктом.
     */
    fun powerButtonHangsUp(ctx: Context): Boolean {
        return try {
            Settings.Secure.getInt(ctx.contentResolver, KEY_INCALL_POWER, 1) == BEHAVIOR_HANGUP
        } catch (e: Exception) {
            false
        }
    }

    fun proximityDescription(ctx: Context): String {
        return try {
            val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val s = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
            if (s == null) {
                "нет — экран у уха сам гаснуть не будет"
            } else {
                "есть: " + s.name + ", до " + s.maximumRange + " см"
            }
        } catch (e: Exception) {
            "не удалось проверить: " + e
        }
    }

    fun keyguardDescription(ctx: Context): String {
        return try {
            val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            val secure = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                km.isDeviceSecure
            } else {
                @Suppress("DEPRECATION")
                km.isKeyguardSecure
            }
            if (secure) {
                "PIN или графический ключ — после звонка понадобится ввод"
            } else {
                "нет или свайп — экран разблокируется одним движением"
            }
        } catch (e: Exception) {
            "не удалось проверить: " + e
        }
    }
}
