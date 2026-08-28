package com.pismo.messenger.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pismo.messenger.data.ServerMember
import com.pismo.messenger.data.ServerRepository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityServerMembersBinding
import kotlinx.coroutines.launch

class ServerMembersActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SERVER_ID = "server_id"
        const val EXTRA_OWNER_ID = "owner_id"
    }

    private lateinit var b: ActivityServerMembersBinding
    private lateinit var adapter: ServerMemberAdapter
    private var serverId = -1
    private var ownerId = -1
    private var canKick = false
    private var canBan = false
    /** ПЕРЕНЕСЕНО из testapk — право назначать роли участникам ("Роли"
     *  в меню сервера доступны isOwner||canManage, назначение роли
     *  участнику здесь использует то же условие). */
    private var canManage = false
    private var isOwnerMe = false
    private var roles: List<com.pismo.messenger.data.ServerRoleInfo> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityServerMembersBinding.inflate(layoutInflater)
        setContentView(b.root)

        serverId = intent.getIntExtra(EXTRA_SERVER_ID, -1)
        ownerId = intent.getIntExtra(EXTRA_OWNER_ID, -1)

        adapter = ServerMemberAdapter(ownerId, onLongClick = ::memberActions)
        b.rvMembers.layoutManager = LinearLayoutManager(this)
        b.rvMembers.adapter = adapter

        b.tvBack.setOnClickListener { finish() }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            val perm = runCatching {
                ServerRepository.myPermissions(serverId, Session.effectiveId, ownerId == Session.effectiveId)
            }.getOrNull()
            canKick = perm?.canKick == true
            canBan = perm?.canBan == true
            canManage = perm?.canManage == true
            isOwnerMe = ownerId == Session.effectiveId
            roles = runCatching { ServerRepository.roles(serverId) }.getOrDefault(emptyList())
            try {
                adapter.submit(ServerRepository.members(serverId))
            } catch (e: Exception) {
                toast("Ошибка: ${e.message}")
            }
        }
    }

    private fun memberActions(m: ServerMember, anchor: android.view.View) {
        if (m.userId == ownerId || m.userId == Session.effectiveId) return
        // "Назначить роль" — ПЕРЕНЕСЕНО из testapk. Раньше роль можно было
        // выдать только прямым SQL — здесь то же меню, что кик/бан.
        val canAssignRole = isOwnerMe || canManage
        if (!canKick && !canBan && !canAssignRole) return
        val actions = buildList {
            if (canAssignRole) add("Назначить роль")
            if (canKick) add("Исключить")
            if (canBan) add("Забанить")
        }
        if (actions.isEmpty()) return
        com.pismo.messenger.util.ContextMenu.show(anchor, actions, title = m.displayName) { i ->
            when (actions[i]) {
                "Назначить роль" -> assignRoleDialog(m)
                "Исключить" -> lifecycleScope.launch {
                    runCatching { ServerRepository.kickMember(serverId, m.userId) }; load()
                }
                "Забанить" -> lifecycleScope.launch {
                    runCatching { ServerRepository.banMember(serverId, m.userId) }; load()
                }
            }
        }
    }

    private fun assignRoleDialog(m: ServerMember) {
        if (roles.isEmpty()) {
            toast("На сервере пока нет ролей — создайте их в меню сервера → «Роли»")
            return
        }
        val names = (listOf("— без роли —") + roles.map { it.name }).toTypedArray()
        val currentIdx = roles.indexOfFirst { it.id == m.roleId }.let { if (it < 0) 0 else it + 1 }
        AlertDialog.Builder(this)
            .setTitle("Роль для ${m.displayName}")
            .setSingleChoiceItems(names, currentIdx) { dialog, which ->
                val roleId = if (which == 0) null else roles[which - 1].id
                lifecycleScope.launch {
                    runCatching { ServerRepository.assignRole(serverId, m.userId, roleId) }
                    load()
                }
                dialog.dismiss()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
