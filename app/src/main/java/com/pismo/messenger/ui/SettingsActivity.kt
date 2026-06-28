package com.pismo.messenger.ui

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.data.Db
import com.pismo.messenger.data.Prefs
import com.pismo.messenger.databinding.ActivitySettingsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {

    private lateinit var b: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.etHost.setText(Db.host)
        b.etPort.setText(Db.port.toString())
        b.etDatabase.setText(Db.database)
        b.etUser.setText(Db.user)
        b.etPassword.setText(Db.password)

        b.tvBack.setOnClickListener { finish() }
        b.btnSave.setOnClickListener { save() }
        b.btnTest.setOnClickListener { test() }
    }

    private fun apply() {
        Prefs.saveConnection(
            this,
            b.etHost.text.toString().trim(),
            b.etPort.text.toString().trim().toIntOrNull() ?: 3306,
            b.etDatabase.text.toString().trim(),
            b.etUser.text.toString().trim(),
            b.etPassword.text.toString()
        )
    }

    private fun save() {
        apply()
        Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun test() {
        apply()
        status("Проверка…")
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { Db.open().use { it.isValid(5) } }.getOrDefault(false)
            }
            status(if (ok) "✓ Соединение успешно" else "✗ Не удалось подключиться")
        }
    }

    private fun status(msg: String) {
        b.tvStatus.text = msg
        b.tvStatus.visibility = View.VISIBLE
    }
}
