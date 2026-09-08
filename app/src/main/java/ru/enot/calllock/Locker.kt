package ru.enot.calllock

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context

/**
 * Способ погасить и заблокировать экран.
 *
 * Сейчас реализация одна — через администратора устройства. Интерфейс нужен,
 * чтобы план Б (оверлей, поглощающий касания) и план В (служба специальных
 * возможностей) подключались одной строкой, не трогая логику звонка.
 */
interface Locker {
    /** Готов ли способ к работе — выданы ли нужные права. */
    fun isReady(ctx: Context): Boolean

    /** Человекочитаемая причина, если не готов. */
    fun readyProblem(ctx: Context): String

    fun lock(ctx: Context): Boolean

    /**
     * Вызывается при завершении звонка — оверлею нужно убрать себя.
     * Обязан быть идемпотентным: может прийти дважды подряд.
     */
    fun release(ctx: Context) {}
}

object AdminLocker : Locker {

    fun component(ctx: Context): ComponentName =
        ComponentName(ctx.applicationContext, LockAdminReceiver::class.java)

    fun dpm(ctx: Context): DevicePolicyManager =
        ctx.applicationContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    fun isAdminActive(ctx: Context): Boolean = try {
        dpm(ctx).isAdminActive(component(ctx))
    } catch (e: Exception) {
        false
    }

    override fun isReady(ctx: Context): Boolean = isAdminActive(ctx)

    override fun readyProblem(ctx: Context): String = "не включён администратор устройства"

    override fun lock(ctx: Context): Boolean {
        return try {
            dpm(ctx).lockNow()
            Journal.always(ctx, "lockNow() выполнен")
            true
        } catch (e: SecurityException) {
            Journal.always(ctx, "lockNow() отказано: " + e.message)
            false
        } catch (e: Exception) {
            Journal.always(ctx, "lockNow() ошибка: " + e)
            false
        }
    }

    fun removeAdmin(ctx: Context) {
        try {
            dpm(ctx).removeActiveAdmin(component(ctx))
        } catch (e: Exception) {
            Journal.always(ctx, "не удалось отключить администратора: " + e)
        }
    }
}
