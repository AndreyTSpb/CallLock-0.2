package ru.enot.calllock

import android.Manifest
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.TelephonyManager
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs

    /** Экран отрисован и переключателям можно верить. */
    private var uiReady = false

    private lateinit var swEnabled: Switch
    private lateinit var swOutgoing: Switch
    private lateinit var swIncoming: Switch
    private lateinit var swRelock: Switch
    private lateinit var swWake: Switch
    private lateinit var swPersistent: Switch
    private lateinit var swDebug: Switch

    private lateinit var etOut: EditText
    private lateinit var etIn: EditText
    private lateinit var etRelock: EditText

    private lateinit var tvVersion: TextView
    private lateinit var tvPerm: TextView
    private lateinit var tvAdmin: TextView
    private lateinit var tvBattery: TextView
    private lateinit var tvPowerBtn: TextView
    private lateinit var tvProximity: TextView
    private lateinit var tvKeyguard: TextView
    private lateinit var tvJournal: TextView
    private lateinit var tvJournalPath: TextView

    private lateinit var btnPerm: Button
    private lateinit var btnAdmin: Button
    private lateinit var btnBattery: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        swEnabled = findViewById(R.id.swEnabled)
        swOutgoing = findViewById(R.id.swOutgoing)
        swIncoming = findViewById(R.id.swIncoming)
        swRelock = findViewById(R.id.swRelock)
        swWake = findViewById(R.id.swWake)
        swPersistent = findViewById(R.id.swPersistent)
        swDebug = findViewById(R.id.swDebug)

        etOut = findViewById(R.id.etOut)
        etIn = findViewById(R.id.etIn)
        etRelock = findViewById(R.id.etRelock)
        showDelays()

        tvVersion = findViewById(R.id.tvVersion)
        tvPerm = findViewById(R.id.tvPerm)
        tvAdmin = findViewById(R.id.tvAdmin)
        tvBattery = findViewById(R.id.tvBattery)
        tvPowerBtn = findViewById(R.id.tvPowerBtn)
        tvProximity = findViewById(R.id.tvProximity)
        tvKeyguard = findViewById(R.id.tvKeyguard)
        tvJournal = findViewById(R.id.tvJournal)
        tvJournalPath = findViewById(R.id.tvJournalPath)

        btnPerm = findViewById(R.id.btnPerm)
        btnAdmin = findViewById(R.id.btnAdmin)
        btnBattery = findViewById(R.id.btnBattery)

        bind(swEnabled, "блокировка") {
            prefs.enabled = it
            if (it) CallGuardService.ensureRunning(this) else CallGuardService.requestStop(this)
        }
        bind(swOutgoing, "исходящие") { prefs.lockOutgoing = it }
        bind(swIncoming, "входящие") { prefs.lockIncoming = it }
        bind(swRelock, "повторная блокировка") { prefs.relock = it }
        bind(swWake, "экран после звонка") { prefs.wakeOnCallEnd = it }
        bind(swPersistent, "постоянный режим") {
            prefs.persistent = it
            // disarm = false: настройка про дежурство между звонками,
            // текущий разговор она защиты не лишает.
            if (it) CallGuardService.ensureRunning(this)
            else CallGuardService.requestStop(this, disarm = false)
        }

        bind(swDebug, "подробный журнал") {
            prefs.debugLog = it
            Journal.setVerbose(it)
            // Отметку пишем через always, иначе выключение журнала не
            // оставило бы следа именно там, где он потом понадобится.
            Journal.always(this, getString(if (it) R.string.debug_on else R.string.debug_off))
        }

        findViewById<Button>(R.id.btnSaveDelays).setOnClickListener { saveDelays() }
        findViewById<Button>(R.id.btnTest).setOnClickListener { runTest() }
        btnPerm.setOnClickListener { askPermission() }
        btnAdmin.setOnClickListener { addAdmin() }
        btnBattery.setOnClickListener { openBatterySettings() }
        findViewById<Button>(R.id.btnPowerBtn).setOnClickListener {
            open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnRefresh).setOnClickListener { refresh() }
        findViewById<Button>(R.id.btnCopy).setOnClickListener { copyJournal() }
        findViewById<Button>(R.id.btnClear).setOnClickListener {
            Journal.clear(this)
            // Очистка выполняется в фоновой очереди — обновляем экран следом.
            ui.postDelayed({ refresh() }, 200L)
        }
        findViewById<Button>(R.id.btnAbout).setOnClickListener {
            open(Intent(this, AboutActivity::class.java))
        }
        findViewById<Button>(R.id.btnAdminOff).setOnClickListener {
            AdminLocker.removeAdmin(this)
            ui.postDelayed({ refresh() }, 400)
        }

        tvVersion.text = "версия " + installedVersion()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // Каждое открытие приложения заодно поднимает сервис, если тот
        // был выгружен прошивкой.
        CallGuardService.ensureRunning(this)
    }

    override fun onDestroy() {
        // Отложенные задачи держат ссылку на уничтоженный экран.
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ------------------------------------------------------------- состояние

    /**
     * Слушатель кладётся в tag переключателя: при обновлении экрана его надо
     * временно снять, иначе программная установка галочки выглядит как
     * действие пользователя.
     */
    private fun bind(sw: Switch, name: String, apply: (Boolean) -> Unit) {
        val listener = CompoundButton.OnCheckedChangeListener { _, checked ->
            // Пока экран не показан целиком, галочки может двигать сама
            // система — восстанавливая состояние вью. Такие «нажатия»
            // игнорируем, иначе настройки перезаписываются сами собой.
            if (!uiReady) return@OnCheckedChangeListener
            apply(checked)
            Journal.always(this, "настройка «" + name + "» -> " + checked)
        }
        sw.tag = listener
        sw.setOnCheckedChangeListener(listener)
    }

    private fun refresh() {
        syncCallState()
        setChecked(swEnabled, prefs.enabled)
        setChecked(swOutgoing, prefs.lockOutgoing)
        setChecked(swIncoming, prefs.lockIncoming)
        setChecked(swRelock, prefs.relock)
        setChecked(swWake, prefs.wakeOnCallEnd)
        setChecked(swPersistent, prefs.persistent)
        setChecked(swDebug, prefs.debugLog)

        val perm = Diagnostics.hasPhonePermission(this)
        mark(tvPerm, "Разрешение на телефон", perm, if (perm) "выдано" else "не выдано")
        btnPerm.isEnabled = !perm

        val admin = AdminLocker.isAdminActive(this)
        mark(tvAdmin, "Администратор устройства", admin, if (admin) "активен" else "не активен")
        btnAdmin.isEnabled = !admin

        val battery = Diagnostics.isBatteryUnrestricted(this)
        mark(tvBattery, "Экономия батареи", battery, if (battery) "отключена" else "включена, может мешать")
        btnBattery.isEnabled = !battery

        val hangs = Diagnostics.powerButtonHangsUp(this)
        mark(
            tvPowerBtn, "Кнопка питания в разговоре", !hangs,
            if (hangs) "ЗАВЕРШАЕТ ВЫЗОВ — выключите это" else "гасит экран, всё верно"
        )

        // Приложение датчиком не пользуется — строка справочная.
        info(tvProximity, "Датчик приближения (не используется)", Diagnostics.proximityDescription(this))
        info(tvKeyguard, "Блокировка экрана", Diagnostics.keyguardDescription(this))

        tvJournalPath.text = Journal.file(this).absolutePath
        tvJournal.text = Journal.tail(this, 40)

        uiReady = true
    }

    /**
     * Если человек открыл приложение и звонка нет, запомненное состояние
     * обязано быть IDLE. Это чинит случай, когда процесс убили посреди
     * разговора и завершение звонка приложение не увидело.
     */
    private fun syncCallState() {
        if (!callIsIdle() || prefs.lastState == CallGuardService.IDLE) return

        // Одному чтению не верим: если телефония на миг соврёт во время
        // настоящего разговора, мы снимем защиту с живого звонка.
        ui.postDelayed({
            if (!isFinishing && callIsIdle() && prefs.lastState != CallGuardService.IDLE) {
                Journal.log(this, "состояние сброшено в IDLE: звонка нет")
                prefs.lastState = CallGuardService.IDLE
                CallGuardService.forget()
                // Если сервис по какой-то причине завис — добиваем его отсюда.
                CallGuardService.requestStop(this)
            }
        }, 400L)
    }

    private fun callIsIdle(): Boolean {
        return try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            @Suppress("DEPRECATION")
            tm.callState == TelephonyManager.CALL_STATE_IDLE
        } catch (e: Exception) {
            // нет разрешения — не страшно, разберёмся по broadcast'ам
            false
        }
    }

    private fun setChecked(sw: Switch, value: Boolean) {
        val listener = sw.tag as? CompoundButton.OnCheckedChangeListener
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = value
        sw.setOnCheckedChangeListener(listener)
    }

    private fun mark(tv: TextView, title: String, good: Boolean, detail: String) {
        tv.text = (if (good) "✓ " else "✗ ") + title + ": " + detail
        tv.setTextColor(getColor(if (good) R.color.ok else R.color.bad))
    }

    private fun info(tv: TextView, title: String, detail: String) {
        tv.text = "· " + title + ": " + detail
        tv.setTextColor(getColor(R.color.ink))
    }

    // -------------------------------------------------------------- действия

    /**
     * Поля заполняются только по команде, а не в refresh(): иначе набранное
     * значение затрётся при каждом возврате на экран.
     */
    private fun showDelays() {
        etOut.setText(prefs.delayOutgoingSec.toString())
        etIn.setText(prefs.delayIncomingSec.toString())
        etRelock.setText(prefs.relockSec.toString())
    }

    private fun saveDelays() {
        prefs.delayOutgoingSec = read(etOut, prefs.delayOutgoingSec)
        prefs.delayIncomingSec = read(etIn, prefs.delayIncomingSec)
        prefs.relockSec = read(etRelock, prefs.relockSec)
        showDelays()
        Journal.always(
            this,
            "задержки: исходящий " + prefs.delayOutgoingSec +
                " с, входящий " + prefs.delayIncomingSec +
                " с, повтор " + prefs.relockSec + " с"
        )
        toast(getString(R.string.toast_saved))
    }

    private fun read(field: EditText, fallback: Int): Int {
        return field.text.toString().trim().toIntOrNull() ?: fallback
    }

    /** Версия у системы, а не из кода — так она всегда соответствует APK. */
    private fun installedVersion(): String {
        return try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (e: Exception) {
            "?"
        }
    }

    private fun runTest() {
        if (!AdminLocker.isAdminActive(this)) {
            toast(getString(R.string.toast_need_admin))
            return
        }
        Journal.log(this, "тест: блокировка через 3 секунды")
        toast(getString(R.string.toast_test))
        ui.postDelayed({ AdminLocker.lock(this) }, 3000L)
    }

    private fun askPermission() {
        requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), 1)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Journal.log(this, "результат запроса разрешения получен")
        refresh()
    }

    private fun addAdmin() {
        val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AdminLocker.component(this))
            .putExtra(
                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                getString(R.string.admin_description)
            )
        open(i)
    }

    private fun openBatterySettings() {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:" + packageName)
        )
        if (!open(direct, silent = true)) {
            open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun open(intent: Intent, silent: Boolean = false): Boolean {
        return try {
            startActivity(intent)
            true
        } catch (e: Exception) {
            if (!silent) toast(getString(R.string.toast_no_screen))
            Journal.always(this, "не удалось открыть экран настроек: " + e)
            false
        }
    }

    private fun copyJournal() {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("CallLock", Journal.readAll(this)))
            toast(getString(R.string.toast_copied))
        } catch (e: Exception) {
            toast("не удалось скопировать")
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
