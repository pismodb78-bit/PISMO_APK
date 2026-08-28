package com.pismo.messenger.ui

import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pismo.messenger.data.ServerRepository
import com.pismo.messenger.data.ServerRoleInfo
import com.pismo.messenger.databinding.ActivityServerRolesBinding
import kotlinx.coroutines.launch

/**
 * Управление ролями сервера — ПЕРЕНЕСЕНО из testapk (pismodb78-bit/testapk).
 *
 * Раньше на Android таблица server_roles только СОЗДАВАЛАСЬ автоматически
 * (см. ServerRepository.ensureTables), а создать роль/назначить её права/
 * выдать участнику можно было ТОЛЬКО прямым SQL-запросом к БД — никакого
 * UI для этого не существовало. Десктоп-версия таким UI тоже не блещет
 * (управление ролями там тоже минимальное), поэтому здесь сделан
 * прямолинейный список + диалог редактирования — этого достаточно, чтобы
 * реально пользоваться правами (canManage/canChannels/canBan/canKick/
 * canMute), не трогая БД руками.
 */
class ServerRolesActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SERVER_ID = "server_id"
        const val EXTRA_OWNER_ID = "owner_id"
    }

    private lateinit var b: ActivityServerRolesBinding
    private lateinit var adapter: ServerRoleAdapter
    private var serverId = -1
    private var ownerId = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityServerRolesBinding.inflate(layoutInflater)
        setContentView(b.root)

        serverId = intent.getIntExtra(EXTRA_SERVER_ID, -1)
        ownerId = intent.getIntExtra(EXTRA_OWNER_ID, -1)

        adapter = ServerRoleAdapter(onClick = ::editRoleDialog)
        b.rvRoles.layoutManager = LinearLayoutManager(this)
        b.rvRoles.adapter = adapter

        b.tvBack.setOnClickListener { finish() }
        b.btnAddRole.setOnClickListener { createRoleDialog() }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            val list = runCatching { ServerRepository.roles(serverId) }.getOrDefault(emptyList())
            adapter.submit(list)
            b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun createRoleDialog() {
        val input = EditText(this).apply { hint = "Название роли" }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Новая роль")
            .setView(container)
            .setPositiveButton("Создать") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isBlank()) return@setPositiveButton
                lifecycleScope.launch {
                    runCatching { ServerRepository.createRole(serverId, name) }
                        .onSuccess { load() }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** Редактирование роли: название + 5 галочек прав + удаление роли. */
    private fun editRoleDialog(role: ServerRoleInfo) {
        val nameInput = EditText(this).apply { setText(role.name) }
        val cbManage = CheckBox(this).apply { text = "Управление сервером"; isChecked = role.canManage }
        val cbChannels = CheckBox(this).apply { text = "Управление каналами"; isChecked = role.canChannels }
        val cbBan = CheckBox(this).apply { text = "Банить участников"; isChecked = role.canBan }
        val cbKick = CheckBox(this).apply { text = "Исключать участников"; isChecked = role.canKick }
        val cbMute = CheckBox(this).apply { text = "Отключать микрофон другим"; isChecked = role.canMute }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(nameInput)
            addView(cbManage); addView(cbChannels); addView(cbBan); addView(cbKick); addView(cbMute)
        }
        AlertDialog.Builder(this)
            .setTitle("Роль")
            .setView(container)
            .setPositiveButton("Сохранить") { _, _ ->
                val updated = role.copy(
                    name = nameInput.text.toString().trim().ifBlank { role.name },
                    canManage = cbManage.isChecked, canChannels = cbChannels.isChecked,
                    canBan = cbBan.isChecked, canKick = cbKick.isChecked, canMute = cbMute.isChecked
                )
                lifecycleScope.launch {
                    runCatching { ServerRepository.updateRole(updated) }
                        .onSuccess { load() }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
            .setNeutralButton("Удалить роль") { _, _ ->
                lifecycleScope.launch {
                    runCatching { ServerRepository.deleteRole(role.id) }
                        .onSuccess { load() }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
