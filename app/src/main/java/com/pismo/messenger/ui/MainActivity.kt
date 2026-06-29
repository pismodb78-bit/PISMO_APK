package com.pismo.messenger.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pismo.messenger.data.Conversation
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var adapter: ConversationAdapter
    private var incomingPoll: kotlinx.coroutines.Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        adapter = ConversationAdapter(onClick = ::openChat, onLongClick = ::conversationActions)
        b.rvConversations.layoutManager = LinearLayoutManager(this)
        b.rvConversations.adapter = adapter

        b.btnNewGroup.setOnClickListener {
            startActivity(Intent(this, CreateGroupActivity::class.java))
        }
        b.btnMenu.setOnClickListener { showMenu() }
        b.tvLogout.visibility = View.GONE
    }

    override fun onResume() {
        super.onResume()
        refreshHeader()
        loadData()
        startIncomingCallPolling()
    }

    override fun onPause() {
        super.onPause()
        incomingPoll?.cancel()
    }

    private fun refreshHeader() {
        b.tvTitle.text = Session.effectiveName.ifBlank { "Личные сообщения" }
        if (Session.isImpersonating) {
            b.tvImpersonate.visibility = View.VISIBLE
            b.tvImpersonate.text = "Режим: за ${Session.impersonatedName} — нажмите чтобы выйти"
            b.tvImpersonate.setOnClickListener {
                Session.stopImpersonating(); refreshHeader(); loadData()
            }
        } else {
            b.tvImpersonate.visibility = View.GONE
        }
    }

    private fun showMenu() {
        val items = mutableListOf("Мой профиль", "Сменить пароль", "Настройки подключения")
        if (Session.isAdmin && !Session.isImpersonating) items.add("Войти за пользователя")
        if (Session.isImpersonating) items.add("Выйти из режима пользователя")
        items.add("Выход")
        AlertDialog.Builder(this)
            .setItems(items.toTypedArray()) { _, i ->
                when (items[i]) {
                    "Мой профиль" -> startActivity(Intent(this, ProfileActivity::class.java))
                    "Сменить пароль" -> startActivity(Intent(this, ChangePasswordActivity::class.java))
                    "Настройки подключения" -> startActivity(Intent(this, SettingsActivity::class.java))
                    "Войти за пользователя" -> chooseImpersonation()
                    "Выйти из режима пользователя" -> { Session.stopImpersonating(); refreshHeader(); loadData() }
                    "Выход" -> logout()
                }
            }
            .show()
    }

    private fun logout() {
        Session.clear()
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    private fun chooseImpersonation() {
        lifecycleScope.launch {
            val users = runCatching { Repository.loadAllUsers(Session.userId) }.getOrDefault(emptyList())
            if (users.isEmpty()) { toast("Нет пользователей"); return@launch }
            val names = users.map { it.displayName }.toTypedArray()
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Войти за пользователя")
                .setItems(names) { _, i ->
                    Session.impersonate(users[i].id, users[i].displayName)
                    refreshHeader(); loadData()
                }
                .show()
        }
    }

    private fun loadData() {
        b.progress.visibility = View.VISIBLE
        b.tvEmpty.visibility = View.GONE
        lifecycleScope.launch {
            try {
                val list = Repository.loadConversations(Session.effectiveId, Session.isAdmin && !Session.isImpersonating)
                adapter.submit(list)
                b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: Exception) {
                toast("Ошибка загрузки: ${e.message}")
            } finally {
                b.progress.visibility = View.GONE
            }
        }
    }

    private fun openChat(c: Conversation) {
        startActivity(Intent(this, ChatActivity::class.java).apply {
            putExtra(ChatActivity.EXTRA_ID, c.id)
            putExtra(ChatActivity.EXTRA_TITLE, c.title)
            putExtra(ChatActivity.EXTRA_IS_GROUP, c.isGroup)
        })
    }

    private fun conversationActions(c: Conversation) {
        if (c.isGroup) {
            AlertDialog.Builder(this)
                .setTitle(c.title)
                .setItems(arrayOf("Открыть", "Информация о группе")) { _, i ->
                    if (i == 0) openChat(c) else startActivity(
                        Intent(this, GroupMembersActivity::class.java).apply {
                            putExtra(GroupMembersActivity.EXTRA_GROUP_ID, c.id)
                            putExtra(GroupMembersActivity.EXTRA_GROUP_NAME, c.title)
                        })
                }
                .show()
            return
        }
        lifecycleScope.launch {
            val blocked = Repository.isBlocked(Session.effectiveId, c.id)
            val items = arrayOf(
                "Открыть", "Профиль", "📞 Позвонить", "📹 Видеозвонок",
                if (blocked) "Разблокировать" else "Заблокировать",
                "Удалить переписку"
            )
            AlertDialog.Builder(this@MainActivity)
                .setTitle(c.title)
                .setItems(items) { _, i ->
                    when (i) {
                        0 -> openChat(c)
                        1 -> startActivity(Intent(this@MainActivity, ProfileActivity::class.java)
                            .putExtra(ProfileActivity.EXTRA_USER_ID, c.id))
                        2 -> call(c, false)
                        3 -> call(c, true)
                        4 -> toggleBlock(c, blocked)
                        5 -> deleteConversation(c)
                    }
                }
                .show()
        }
    }

    private fun call(c: Conversation, video: Boolean) {
        startActivity(Intent(this, CallActivity::class.java).apply {
            putExtra(CallActivity.EXTRA_PEER_ID, c.id)
            putExtra(CallActivity.EXTRA_PEER_NAME, c.title)
            putExtra(CallActivity.EXTRA_VIDEO, video)
            putExtra(CallActivity.EXTRA_OUTGOING, true)
        })
    }

    private fun toggleBlock(c: Conversation, blocked: Boolean) {
        lifecycleScope.launch {
            runCatching {
                if (blocked) Repository.unblock(Session.effectiveId, c.id)
                else Repository.block(Session.effectiveId, c.id)
            }.onSuccess { toast(if (blocked) "Разблокирован" else "Заблокирован"); loadData() }
                .onFailure { toast("Ошибка: ${it.message}") }
        }
    }

    private fun deleteConversation(c: Conversation) {
        AlertDialog.Builder(this)
            .setMessage("Удалить ВСЮ переписку с ${c.title}?")
            .setPositiveButton("Удалить") { _, _ ->
                lifecycleScope.launch {
                    runCatching { Repository.deleteConversation(Session.effectiveId, c.id) }
                        .onSuccess { toast("Переписка удалена"); loadData() }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // входящие звонки — опрос call_sessions
    private fun startIncomingCallPolling() {
        incomingPoll?.cancel()
        incomingPoll = lifecycleScope.launch {
            while (kotlinx.coroutines.isActive) {
                val call = Repository.pollIncomingCall(Session.effectiveId)
                if (call != null) {
                    incomingPoll?.cancel()
                    startActivity(Intent(this@MainActivity, CallActivity::class.java).apply {
                        putExtra(CallActivity.EXTRA_SESSION_ID, call.id)
                        putExtra(CallActivity.EXTRA_PEER_ID, call.callerId)
                        putExtra(CallActivity.EXTRA_PEER_NAME, call.callerName)
                        putExtra(CallActivity.EXTRA_VIDEO, call.hasVideo)
                        putExtra(CallActivity.EXTRA_OUTGOING, false)
                    })
                    break
                }
                kotlinx.coroutines.delay(2500)
            }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
