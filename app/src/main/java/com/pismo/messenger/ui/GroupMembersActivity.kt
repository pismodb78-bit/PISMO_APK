package com.pismo.messenger.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.data.User
import com.pismo.messenger.databinding.ActivityGroupMembersBinding
import com.pismo.messenger.databinding.ItemMemberBinding
import com.pismo.messenger.util.AvatarLoader
import kotlinx.coroutines.launch

class GroupMembersActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_GROUP_ID = "gid"
        const val EXTRA_GROUP_NAME = "gname"
    }

    private lateinit var b: ActivityGroupMembersBinding
    private var groupId = 0
    private var iAmAdmin = false
    private var creatorId = -1
    private val members = ArrayList<User>()
    private lateinit var adapter: MemberAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityGroupMembersBinding.inflate(layoutInflater)
        setContentView(b.root)

        groupId = intent.getIntExtra(EXTRA_GROUP_ID, 0)
        b.tvTitle.text = intent.getStringExtra(EXTRA_GROUP_NAME) ?: "Участники"

        adapter = MemberAdapter()
        b.rvMembers.layoutManager = LinearLayoutManager(this)
        b.rvMembers.adapter = adapter

        b.tvBack.setOnClickListener { finish() }
        b.btnAdd.setOnClickListener { addMember() }
        b.btnLeave.setOnClickListener { leave() }
        b.btnDelete.setOnClickListener { deleteGroup() }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        lifecycleScope.launch {
            iAmAdmin = Repository.isGroupAdmin(groupId, Session.effectiveId) || Session.isAdmin
            creatorId = Repository.groupCreator(groupId)
            val list = runCatching { Repository.loadGroupMembers(groupId) }.getOrDefault(emptyList())
            members.clear(); members.addAll(list)
            adapter.notifyDataSetChanged()
            val canDelete = Session.isAdmin || creatorId == Session.effectiveId
            b.btnDelete.visibility = if (canDelete) View.VISIBLE else View.GONE
            b.btnAdd.visibility = if (iAmAdmin) View.VISIBLE else View.GONE
        }
    }

    private fun addMember() {
        lifecycleScope.launch {
            val candidates = runCatching { Repository.usersNotInGroup(groupId) }.getOrDefault(emptyList())
            if (candidates.isEmpty()) { toast("Все пользователи уже в группе"); return@launch }
            val names = candidates.map { it.displayName }
            com.pismo.messenger.util.ContextMenu.show(b.btnAdd, names, title = "Добавить участника") { i ->
                lifecycleScope.launch {
                    runCatching { Repository.addGroupMember(groupId, candidates[i].id) }
                        .onSuccess { toast("Добавлен"); load() }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
        }
    }

    private fun memberActions(u: User, anchor: View) {
        if (!iAmAdmin || u.id == Session.effectiveId) return
        val actions = mutableListOf<String>()
        actions += if (u.isGroupAdmin) "Снять администратора" else "Назначить администратором"
        actions += "Удалить из группы"
        com.pismo.messenger.util.ContextMenu.show(anchor, actions, title = u.displayName) { i ->
            lifecycleScope.launch {
                runCatching {
                    when (i) {
                        0 -> Repository.setGroupAdmin(groupId, u.id, !u.isGroupAdmin)
                        1 -> Repository.removeGroupMember(groupId, u.id)
                        else -> Unit
                    }
                }.onSuccess { load() }.onFailure { toast("Ошибка: ${it.message}") }
            }
        }
    }

    private fun leave() {
        AlertDialog.Builder(this)
            .setMessage("Выйти из группы?")
            .setPositiveButton("Выйти") { _, _ ->
                lifecycleScope.launch {
                    runCatching { Repository.leaveGroup(groupId, Session.effectiveId) }
                        .onSuccess { toast("Вы вышли из группы"); finish() }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun deleteGroup() {
        AlertDialog.Builder(this)
            .setMessage("Удалить группу и все её сообщения? Это нельзя отменить.")
            .setPositiveButton("Удалить") { _, _ ->
                lifecycleScope.launch {
                    runCatching { Repository.deleteGroup(groupId) }
                        .onSuccess { toast("Группа удалена"); finish() }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private inner class MemberAdapter : RecyclerView.Adapter<MemberAdapter.VH>() {
        inner class VH(val mb: ItemMemberBinding) : RecyclerView.ViewHolder(mb.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val mb = ItemMemberBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            com.pismo.messenger.util.ContextMenu.attachTouchTracking(mb.root)
            return VH(mb)
        }

        override fun getItemCount() = members.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val u = members[position]
            holder.mb.tvName.text = u.displayName + if (u.id == Session.effectiveId) " (вы)" else ""
            holder.mb.tvAdmin.visibility = if (u.isGroupAdmin) View.VISIBLE else View.GONE
            AvatarLoader.applyWithPhoto(holder.mb.tvAvatar, u.displayName, u.id)
            holder.mb.root.setOnClickListener { memberActions(u, it) }
        }
    }
}
