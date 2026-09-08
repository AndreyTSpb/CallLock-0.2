package ru.enot.calllock

import android.app.Notification
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager

/**
 * Держит таймеры, слушает включение и выключение экрана, вызывает
 * блокировку.
 *
 * В постоянном режиме (по умолчанию) висит в шторке всё время: на Qin F22
 * прошивка выгружает процесс, и разбудить его broadcast'ом не получается —
 * звонок проходит мимо приложения. В обычном режиме поднимается на время
 * звонка и уходит.
 *
 * Датчик приближения намеренно не используется: на Qin F22 он дребезжит
 * и доверять его показаниям нельзя — собственно, ради этого приложение
 * и написано.
 */
class CallGuardService : Service() {

    companion object {
        const val IDLE = "IDLE"
        const val RINGING = "RINGING"
        const val OFFHOOK = "OFFHOOK"

        const val DIR_IN = "входящий"
        const val DIR_OUT = "исходящий"

        private const val ACTION_START = "ru.enot.calllock.START"
        private const val ACTION_STOP = "ru.enot.calllock.STOP"
        private const val ACTION_ENSURE = "ru.enot.calllock.ENSURE"
        private const val EXTRA_DIRECTION = "direction"
        private const val EXTRA_DISARM = "disarm"

        private const val CHANNEL = "guard"
        private const val NOTIF_ID = 42

        /**
         * Минимальный промежуток между двумя блокировками. Опасения насчёт
         * мигающего чёрного экрана на прошивках Duoqin не подтвердились,
         * поэтому порог опущен — он больше не мешает коротким повторам.
         */
        private const val MIN_LOCK_INTERVAL_MS = 2_500L

        /** Окно, в котором выключение экрана считается нашей работой. */
        private const val OUR_SCREEN_OFF_WINDOW_MS = 1_500L

        /** Дубли одного состояния приходят вплотную: broadcast + слушатель. */
        private const val DUPLICATE_WINDOW_MS = 1_500L

        /** Пауза перед вторым чтением состояния телефонии. */
        private const val RECHECK_MS = 400L

        /** Сколько раз подряд пробуем заблокировать, прежде чем сдаться. */
        private const val MAX_LOCK_FAILURES = 5

        /** Как часто сторож сверяется с телефонией во время охраны. */
        private const val WATCHDOG_MS = 15_000L

        /**
         * Выставляется СИНХРОННО в момент отправки интента, а не в onCreate.
         * Иначе на очень коротком звонке IDLE успевает прийти раньше, чем
         * сервис создан, команда остановки не отправляется — и экран гаснет
         * уже после отбоя.
         */
        @Volatile
        private var wanted = false

        @Volatile
        private var lastDeliverAt = 0L

        /** Когда команда остановки была отправлена — чтобы не дублировать её. */
        @Volatile
        private var stopDispatchedAt = 0L

        /**
         * Единая точка обработки состояния звонка: и для broadcast'а,
         * и для слушателя телефонии внутри сервиса.
         *
         * @return true, если отсюда была отправлена команда остановки —
         * тогда сервису не нужно останавливать себя вторым способом.
         */
        @Synchronized
        fun deliver(context: Context, state: String, source: String): Boolean {
            val ctx = context.applicationContext
            val prefs = Prefs(ctx)
            val prev = prefs.lastState
            val now = SystemClock.elapsedRealtime()

            if (state == prev) {
                // Дубль: broadcast и слушатель телефонии говорят одно и то же.
                if (now - lastDeliverAt < DUPLICATE_WINDOW_MS) return false

                // Далёкий по времени повтор не-IDLE состояния без запущенного
                // сервиса — значит прошлый звонок закончился, пока процесс был
                // убит, и IDLE до нас не дошёл. Считаем это новым звонком.
                if (state == IDLE || wanted) return false
                Journal.always(
                    ctx,
                    "повтор " + state + " без активного сервиса — считаю новым звонком (" + source + ")"
                )
            } else {
                Journal.always(ctx, "переход " + prev + " -> " + state + "  (" + source + ")")
            }

            lastDeliverAt = now
            prefs.lastState = state

            when (state) {
                RINGING -> {
                    // Входящий только звонит. Экран нужен, чтобы ответить.
                }

                OFFHOOK -> {
                    val direction = if (prev == RINGING) DIR_IN else DIR_OUT
                    // Повтор OFFHOOK (перезапуск процесса посреди разговора)
                    // не должен переписать направление уже идущего звонка.
                    if (prev != OFFHOOK) prefs.lastDirection = direction
                    wanted = true
                    startCompat(
                        ctx,
                        Intent(ctx, CallGuardService::class.java)
                            .setAction(ACTION_START)
                            .putExtra(EXTRA_DIRECTION, direction)
                    )
                }

                IDLE -> {
                    if (wanted) {
                        // Флаг снимаем только если команда действительно ушла:
                        // иначе сервис останется в foreground навсегда, а
                        // самоостановка через слушателя будет уже выключена.
                        val sent = startCompat(
                            ctx,
                            Intent(ctx, CallGuardService::class.java).setAction(ACTION_STOP)
                        )
                        if (sent) {
                            wanted = false
                            stopDispatchedAt = now
                        }
                        return sent
                    }
                }
            }
            return false
        }

        /**
         * Поднять сервис на постоянное дежурство. Вызывается при загрузке
         * устройства и при каждом открытии приложения — повторный вызов
         * для уже живого сервиса безвреден.
         */
        fun ensureRunning(ctx: Context) {
            val app = ctx.applicationContext
            val prefs = Prefs(app)
            if (!prefs.enabled || !prefs.persistent) return
            startCompat(
                app,
                Intent(app, CallGuardService::class.java).setAction(ACTION_ENSURE)
            )
        }

        /**
         * Остановка сервиса с экрана приложения.
         *
         * @param disarm снимать ли охрану с текущего звонка. Выключение
         * блокировки — да, снимать. Выключение постоянного режима — нет:
         * эта настройка про дежурство между звонками, а не про текущий.
         */
        fun requestStop(ctx: Context, disarm: Boolean = true) {
            val app = ctx.applicationContext
            val sent = startCompat(
                app,
                Intent(app, CallGuardService::class.java)
                    .setAction(ACTION_STOP)
                    .putExtra(EXTRA_DISARM, disarm)
            )
            if (sent && disarm) wanted = false
        }

        /** Сброс памяти о звонке: зовётся с экрана, когда звонка точно нет. */
        fun forget() {
            wanted = false
            lastDeliverAt = 0L
            stopDispatchedAt = 0L
        }

        private fun startCompat(ctx: Context, i: Intent): Boolean {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ctx.startForegroundService(i)
                } else {
                    ctx.startService(i)
                }
                true
            } catch (e: Exception) {
                Journal.always(ctx, "не удалось запустить сервис: " + e)
                false
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private val locker: Locker = AdminLocker

    private var guarding = false
    private var direction = DIR_OUT
    private var lockedByUs = false
    private var lastStartId = 0
    private var failedLocks = 0

    private var lastLockAt = 0L
    private var ignoreScreenUntil = 0L

    private var screenReceiver: BroadcastReceiver? = null
    private var telephony: TelephonyManager? = null
    private var phoneListener: PhoneStateListener? = null

    private var destroyed = false

    private var idleTicks = 0

    private val lockTask = Runnable { doLock() }
    private val watchdogTask = Runnable { watchdog() }
    private val recheckTask = Runnable { recheckCall() }

    // ------------------------------------------------------------------ жизнь

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Journal.always(this, "сервис запущен")
        registerScreen()
        registerTelephony()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Обязательно и первым делом: сервис, поднятый через
        // startForegroundService, обязан выйти в foreground за 5 секунд,
        // иначе система убьёт процесс.
        if (!startForegroundCompat()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        lastStartId = startId

        when (intent?.action) {
            ACTION_START -> {
                // Направление берём только при первом старте: дубль broadcast'а
                // не должен превратить входящий в исходящий.
                if (!guarding) {
                    direction = intent.getStringExtra(EXTRA_DIRECTION) ?: DIR_OUT
                }
                if (callIsOver()) {
                    // Одному чтению не верим: на MTK телефония и broadcast'ы
                    // могут расходиться на доли секунды, а ошибка здесь стоит
                    // целого звонка без защиты.
                    Journal.log(this, "телефония говорит, что звонка нет — перепроверю")
                    handler.removeCallbacks(recheckTask)
                    handler.postDelayed(recheckTask, RECHECK_MS)
                } else {
                    startGuard()
                }
            }

            ACTION_STOP -> {
                // Снимаем охрану, только если так велели или звонок правда
                // кончился: иначе выключение постоянного режима посреди
                // разговора оставило бы его без защиты.
                if (intent.getBooleanExtra(EXTRA_DISARM, true) || callIsOver()) {
                    stopGuard("звонок завершён")
                }
                standDown(startId)
            }

            ACTION_ENSURE -> {
                Journal.log(this, "постоянный режим: сервис на посту")
                if (!restoreGuardIfCallGoesOn()) showNotification(guarding)
            }

            else -> {
                // Сюда же приводит перезапуск системой после START_STICKY —
                // интент при этом пустой.
                if (!restoreGuardIfCallGoesOn()) {
                    Journal.log(this, "сервис поднят без действия")
                    stopGuard("нет действия")
                    standDown(startId)
                }
            }
        }
        // В постоянном режиме просим систему поднимать нас обратно.
        return if (prefs.persistent) START_STICKY else START_NOT_STICKY
    }

    /**
     * Сервис подняли на пустом интенте, а разговор идёт — значит процесс
     * убили посреди звонка. Другого повода включить охрану уже не будет:
     * состояние телефонии больше не изменится.
     *
     * @return true, если охрану восстановили.
     */
    private fun restoreGuardIfCallGoesOn(): Boolean {
        if (guarding) return true
        if (callIsOver() || prefs.lastState != OFFHOOK) return false

        direction = prefs.lastDirection
        Journal.always(this, "разговор продолжается (" + direction + "), восстанавливаю охрану")
        startGuard()
        return guarding
    }

    /**
     * Страховка от вечной охраны. Если и broadcast, и слушатель телефонии
     * пропустят завершение звонка, сервис останется охранять несуществующий
     * разговор. Сторож сверяется с телефонией и снимает охрану — но только
     * после двух подтверждений подряд, чтобы одно ложное чтение не сняло
     * защиту с живого звонка.
     */
    private fun watchdog() {
        if (!guarding) return

        if (callIsOver()) {
            idleTicks++
            if (idleTicks >= 2) {
                Journal.always(this, "сторож: звонка нет — снимаю охрану")
                stopGuard("звонка нет (сторож)")
                standDown(lastStartId)
                return
            }
        } else {
            idleTicks = 0
        }
        handler.postDelayed(watchdogTask, WATCHDOG_MS)
    }

    /**
     * Звонок кончился. В постоянном режиме сервис остаётся дежурить,
     * в обычном — уходит. Во время живого разговора не уходит никогда.
     */
    private fun standDown(startId: Int) {
        handler.removeCallbacks(recheckTask)

        if (guarding) {
            // Разговор ещё идёт — уходить нельзя ни в каком режиме.
            showNotification(true)
            return
        }

        // Условие то же, что у ensureRunning, иначе сервис может остаться
        // висеть в шторке при выключенной блокировке.
        if (prefs.enabled && prefs.persistent) {
            showNotification(false)
            Journal.log(this, "жду следующего звонка")
        } else {
            stopSelfSafely(startId)
        }
    }

    override fun onDestroy() {
        destroyed = true
        lastStartId = 0
        if (wanted && !callIsOver()) {
            // Диагностика гонки: старый экземпляр умирает уже после того,
            // как начался следующий звонок.
            Journal.always(this, "ВНИМАНИЕ: сервис уничтожен во время активного звонка")
        }
        // Сервис могли убить и не через ACTION_STOP — прибираемся здесь тоже.
        stopGuard("сервис уничтожен")
        handler.removeCallbacksAndMessages(null)
        unregisterScreen()
        unregisterTelephony()
        // wanted здесь НЕ трогаем: уничтожение старого экземпляра может
        // приехать уже после того, как начался следующий звонок.
        Journal.log(this, "сервис остановлен")
        super.onDestroy()
    }

    /** Второе чтение состояния телефонии после ACTION_START. */
    private fun recheckCall() {
        if (destroyed) return
        if (callIsOver()) {
            Journal.always(this, "звонок действительно завершён — охрану не включаю")
            stopGuard("звонка нет")
            standDown(lastStartId)
        } else {
            Journal.log(this, "звонок всё-таки идёт, включаю охрану")
            startGuard()
        }
    }

    private fun stopSelfSafely(startId: Int) {
        handler.removeCallbacks(recheckTask)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (e: Exception) {
            // не критично
        }
        // Именно с startId: если параллельно пришёл старт нового звонка,
        // сервис не должен умереть вместе с только что начатой охраной.
        stopSelf(startId)
    }

    private fun keyguardLocked(): Boolean {
        return try {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            km.isKeyguardLocked
        } catch (e: Exception) {
            false
        }
    }

    /** Реальное состояние телефонии, а не то, что мы запомнили. */
    private fun callIsOver(): Boolean {
        return try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            @Suppress("DEPRECATION")
            tm.callState == TelephonyManager.CALL_STATE_IDLE
        } catch (e: Exception) {
            false
        }
    }

    // ---------------------------------------------------------------- логика

    private fun startGuard() {
        if (guarding) {
            Journal.log(this, "охрана уже включена")
            return
        }

        if (!prefs.enabled) {
            Journal.log(this, "блокировка выключена в настройках — только наблюдаю")
            return
        }
        if (direction == DIR_OUT && !prefs.lockOutgoing) {
            Journal.log(this, "исходящие блокировать не велено")
            return
        }
        if (direction == DIR_IN && !prefs.lockIncoming) {
            Journal.log(this, "входящие блокировать не велено")
            return
        }
        if (!locker.isReady(this)) {
            Journal.always(this, "блокировка недоступна: " + locker.readyProblem(this))
            return
        }

        guarding = true
        failedLocks = 0
        idleTicks = 0
        showNotification(true)
        handler.removeCallbacks(watchdogTask)
        handler.postDelayed(watchdogTask, WATCHDOG_MS)
        val delay = if (direction == DIR_OUT) prefs.delayOutgoingMs else prefs.delayIncomingMs
        Journal.always(this, "разговор (" + direction + "), блокировка через " + delay + " мс")
        schedule(delay)
    }

    private fun stopGuard(reason: String) {
        if (guarding) Journal.log(this, "охрана снята: " + reason)
        guarding = false
        handler.removeCallbacks(lockTask)
        handler.removeCallbacks(recheckTask)
        handler.removeCallbacks(watchdogTask)
        locker.release(this)
        if (lockedByUs && prefs.wakeOnCallEnd) wakeScreen()
        lockedByUs = false
        lastLockAt = 0L
        failedLocks = 0
    }

    private fun schedule(delayMs: Long) {
        handler.removeCallbacks(lockTask)
        handler.postDelayed(lockTask, delayMs)
    }

    private fun doLock() {
        if (!guarding) return

        val now = SystemClock.elapsedRealtime()
        val since = now - lastLockAt
        if (lastLockAt != 0L && since < MIN_LOCK_INTERVAL_MS) {
            // Страховка от слишком частых повторов при маленьком relockSec.
            val wait = MIN_LOCK_INTERVAL_MS - since
            Journal.log(this, "слишком рано, жду ещё " + wait + " мс")
            schedule(wait)
            return
        }

        if (locker.lock(this)) {
            lastLockAt = now
            ignoreScreenUntil = now + OUR_SCREEN_OFF_WINDOW_MS
            lockedByUs = true
            failedLocks = 0
        } else {
            // Права могли отобрать прямо во время разговора.
            failedLocks++
            if (failedLocks >= MAX_LOCK_FAILURES) {
                Journal.always(this, "блокировка не работает, сдаюсь до конца звонка")
                stopGuard("блокировка недоступна")
            } else {
                Journal.always(this, "блокировка не удалась (" + failedLocks + "), повтор через секунду")
                schedule(1000L)
            }
        }
    }

    private fun wakeScreen() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "calllock:wake"
            )
            wl.acquire(3000L)
            Journal.log(this, "экран разбужен после звонка")
        } catch (e: Exception) {
            Journal.always(this, "не удалось разбудить экран: " + e)
        }
    }

    // ------------------------------------------------------------------ экран

    private fun registerScreen() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onScreenEvent(intent.action)
            }
        }
        val f = IntentFilter()
        f.addAction(Intent.ACTION_SCREEN_ON)
        f.addAction(Intent.ACTION_SCREEN_OFF)
        f.addAction(Intent.ACTION_USER_PRESENT)
        registerReceiver(r, f)
        screenReceiver = r
    }

    private fun unregisterScreen() {
        screenReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
                // уже снят
            }
        }
        screenReceiver = null
    }

    private fun onScreenEvent(action: String?) {
        val now = SystemClock.elapsedRealtime()

        when (action) {
            Intent.ACTION_SCREEN_OFF -> {
                val ours = now < ignoreScreenUntil
                Journal.log(this, "экран выключен" + (if (ours) " (наша блокировка)" else ""))
            }

            Intent.ACTION_USER_PRESENT -> {
                Journal.log(this, "блокировка снята пользователем")
            }

            Intent.ACTION_SCREEN_ON -> {
                if (!guarding) {
                    Journal.log(this, "экран включён (охрана не активна)")
                    return
                }

                if (lastLockAt == 0L) {
                    // Мы ещё ни разу не гасили экран: это штатное включение
                    // в начале разговора, первый таймер трогать нельзя.
                    Journal.log(this, "экран включён до первой блокировки, жду своей очереди")
                    return
                }

                val locked = if (keyguardLocked()) "экран заблокирован" else "экран разблокирован"

                if (prefs.relock) {
                    Journal.log(
                        this,
                        "экран включён (" + locked + "), повтор через " + prefs.relockMs + " мс"
                    )
                    schedule(prefs.relockMs)
                } else {
                    Journal.log(
                        this,
                        "экран включён (" + locked + "), повторная блокировка выключена"
                    )
                    handler.removeCallbacks(lockTask)
                }
            }
        }
    }

    // -------------------------------------------------------------- телефония

    private fun registerTelephony() {
        try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            @Suppress("DEPRECATION")
            val l = object : PhoneStateListener() {
                override fun onCallStateChanged(state: Int, phoneNumber: String?) {
                    val name = when (state) {
                        TelephonyManager.CALL_STATE_RINGING -> RINGING
                        TelephonyManager.CALL_STATE_OFFHOOK -> OFFHOOK
                        else -> IDLE
                    }
                    val stopSent = deliver(this@CallGuardService, name, "слушатель")

                    // Своя остановка не должна зависеть от статического флага:
                    // старый экземпляр сервиса мог его уже обнулить. Но если
                    // команда остановки уже ушла — второй раз не дублируем,
                    // иначе получится лишний цикл снятия foreground.
                    val justDispatched =
                        SystemClock.elapsedRealtime() - stopDispatchedAt < DUPLICATE_WINDOW_MS
                    if (name == IDLE && !stopSent && !justDispatched &&
                        !destroyed && lastStartId != 0
                    ) {
                        stopGuard("звонок завершён (слушатель)")
                        standDown(lastStartId)
                    }
                }
            }
            @Suppress("DEPRECATION")
            tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
            telephony = tm
            phoneListener = l
        } catch (e: Exception) {
            Journal.always(
                this,
                "ВНИМАНИЕ: слушатель телефонии недоступен, сервис не сможет " +
                    "остановиться сам: " + e
            )
        }
    }

    private fun unregisterTelephony() {
        try {
            val l = phoneListener
            @Suppress("DEPRECATION")
            if (l != null) telephony?.listen(l, PhoneStateListener.LISTEN_NONE)
        } catch (e: Exception) {
            // не критично
        }
        telephony = null
        phoneListener = null
    }

    // ---------------------------------------------------------- уведомление

    private fun showNotification(inCall: Boolean) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(inCall))
        } catch (e: Exception) {
            // не критично
        }
    }

    private fun startForegroundCompat(): Boolean {
        return try {
            startForeground(NOTIF_ID, buildNotification(guarding))
            true
        } catch (e: Exception) {
            // Не выйти в foreground — значит система вот-вот убьёт процесс.
            // Уходим сами и тихо.
            Journal.always(this, "не удалось выйти в foreground: " + e)
            false
        }
    }

    private fun buildNotification(inCall: Boolean): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL,
                getString(R.string.notif_channel),
                NotificationManager.IMPORTANCE_LOW
            )
            channel.setShowBadge(false)
            channel.enableVibration(false)
            nm.createNotificationChannel(channel)
        }

        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags = flags or PendingIntent.FLAG_IMMUTABLE
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), flags
        )

        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val title = if (inCall) R.string.notif_title else R.string.notif_title_idle
        val text = if (inCall) R.string.notif_text else R.string.notif_text_idle

        return b.setContentTitle(getString(title))
            .setContentText(getString(text))
            .setSmallIcon(R.drawable.ic_notif)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }
}
