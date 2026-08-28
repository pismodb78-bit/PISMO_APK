package com.pismo.messenger.ui

import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.data.Db
import com.pismo.messenger.data.MediaDiskCache
import com.pismo.messenger.data.Prefs
import com.pismo.messenger.databinding.ActivitySettingsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Настройки приложения — РЕДИЗАЙН по прямой жалобе пользователя: "настройки
 * очень скучные посмотри на новый вариант письма там очень подробные
 * настройки ВСЕГО что нужно и даже порог микрофона". РАНЬШЕ здесь были
 * ТОЛЬКО поля подключения к БД (аналог технического ip.txt на десктопе).
 * Теперь добавлены разделы:
 *   - Звонки: шумоподавление, порог голоса (voice gate) — SeekBar в дБFS,
 *     то же самое, что есть внутри CallActivity.showCallSettingsDialog, но
 *     доступное заранее, до звонка (Prefs — общее хранилище для обоих мест);
 *     устройство звука по умолчанию.
 *   - Уведомления: показывать/звук.
 *   - Хранилище: показ реального размера кеша медиа (MediaDiskCache) и
 *     кнопка очистки — раньше пользователь вообще не мог посмотреть, сколько
 *     места занимает кеш картинок/кружков/голосовых, ни тем более очистить его.
 *   - Подключение к серверу — как раньше (единственный раздел, который был).
 *
 * Раздел TURN не добавлен: десктоп-клиент и Android звонят через внешний
 * LiveKit SFU-сервер (см. call/LiveKitSettings.kt), который сам решает
 * ICE/TURN на своей стороне.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var b: ActivitySettingsBinding

    private val audioDeviceChoices = listOf("Авто", "Динамик", "Наушник", "Bluetooth", "Проводная гарнитура")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)

        // ── Звонки ──
        b.swNoiseSuppression.isChecked = Prefs.callNoiseSuppression(this)
        b.swNoiseSuppression.setOnCheckedChangeListener { _, checked ->
            Prefs.setCallNoiseSuppression(this, checked)
        }

        b.swVoiceGate.isChecked = Prefs.callVoiceGateEnabled(this)
        b.swVoiceGate.setOnCheckedChangeListener { _, checked ->
            Prefs.setCallVoiceGateEnabled(this, checked)
        }

        val gateDb = Prefs.callVoiceGateDb(this)
        b.seekVoiceGate.progress = (gateDb + 60).coerceIn(0, 60)
        b.tvVoiceGateValue.text = "Порог: $gateDb дБ"
        b.seekVoiceGate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                b.tvVoiceGateValue.text = "Порог: ${progress - 60} дБ"
                if (fromUser) Prefs.setCallVoiceGateDb(this@SettingsActivity, progress - 60)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        b.spinnerAudioDevice.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, audioDeviceChoices
        )
        val currentDevice = Prefs.preferredAudioDevice(this)
        b.spinnerAudioDevice.setSelection(audioDeviceChoices.indexOf(currentDevice).coerceAtLeast(0))
        b.spinnerAudioDevice.setOnItemSelectedListener(object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                Prefs.setPreferredAudioDevice(this@SettingsActivity, audioDeviceChoices[position])
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        })

        // ── Уведомления ──
        b.swNotifications.isChecked = Prefs.notificationsEnabled(this)
        b.swNotifications.setOnCheckedChangeListener { _, checked ->
            Prefs.setNotificationsEnabled(this, checked)
        }
        b.swSounds.isChecked = Prefs.notificationSoundEnabled(this)
        b.swSounds.setOnCheckedChangeListener { _, checked ->
            Prefs.setNotificationSoundEnabled(this, checked)
        }

        // ── Хранилище ──
        refreshCacheSize()
        b.btnClearCache.setOnClickListener {
            MediaDiskCache.clear(this)
            com.pismo.messenger.data.MessageCache.clear(this)
            refreshCacheSize()
            Toast.makeText(this, "Кеш очищен", Toast.LENGTH_SHORT).show()
        }

        // ── Подключение к серверу ──
        b.etHost.setText(Db.host)
        b.etPort.setText(Db.port.toString())
        b.etDatabase.setText(Db.database)
        b.etUser.setText(Db.user)
        b.etPassword.setText(Db.password)

        b.tvBack.setOnClickListener { finish() }
        b.btnSave.setOnClickListener { save() }
        b.btnTest.setOnClickListener { test() }
    }

    private fun refreshCacheSize() {
        val mb = MediaDiskCache.sizeBytes(this) / (1024.0 * 1024.0)
        b.tvCacheSize.text = "Кеш медиа (картинки, видео-кружки, голосовые): %.1f МБ".format(mb)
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
        Db.resetPool()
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
            status(if (ok) "Соединение успешно" else "Не удалось подключиться")
        }
    }

    private fun status(msg: String) {
        b.tvStatus.text = msg
        b.tvStatus.visibility = View.VISIBLE
    }
}
