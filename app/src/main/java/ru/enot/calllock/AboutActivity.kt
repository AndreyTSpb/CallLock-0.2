package ru.enot.calllock

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast

/**
 * Экран «О программе». Версию берём у системы, а не из BuildConfig, — так она
 * гарантированно совпадает с тем, что реально установлено на телефоне.
 */
class AboutActivity : Activity() {

    companion object {
        const val REPO_URL = "https://github.com/AndreyTSpb/CallLock-0.2"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)

        findViewById<TextView>(R.id.tvAboutVersion).text =
            getString(R.string.about_version, installedVersion())

        findViewById<TextView>(R.id.tvRepoUrl).text = REPO_URL

        findViewById<Button>(R.id.btnRepo).setOnClickListener { openRepo() }
        findViewById<Button>(R.id.btnCopyRepo).setOnClickListener { copyRepo() }
        findViewById<Button>(R.id.btnAboutBack).setOnClickListener { finish() }
    }

    private fun installedVersion(): String {
        return try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (e: Exception) {
            "?"
        }
    }

    private fun openRepo() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL)))
        } catch (e: Exception) {
            // На телефоне без браузера ссылку открыть нечем — тогда хотя бы
            // положим её в буфер обмена.
            copyRepo()
        }
    }

    private fun copyRepo() {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("CallLock", REPO_URL))
            toast(getString(R.string.about_copied))
        } catch (e: Exception) {
            toast(getString(R.string.about_copy_failed))
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
