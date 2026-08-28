package com.pismo.messenger.ui

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pismo.messenger.data.ServerMentions
import com.pismo.messenger.data.ServerMessage
import com.pismo.messenger.data.ServerRepository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityServerChannelBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Текстовый канал сервера — чат в стиле Discord, тот же список сообщений
 *  что и в личных чатах, но источник данных — server_messages. */
class ServerChannelActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CHANNEL_ID = "channel_id"
        const val EXTRA_CHANNEL_NAME = "channel_name"
        const val EXTRA_SERVER_ID = "server_id"
        const val EXTRA_CAN_MANAGE = "can_manage"
    }

    private lateinit var b: ActivityServerChannelBinding
    private lateinit var adapter: ServerMessageAdapter
    private var channelId = -1
    private var canManage = false
    private var editingId = -1
    private var replyToId = -1
    private var pollingJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityServerChannelBinding.inflate(layoutInflater)
        setContentView(b.root)

        channelId = intent.getIntExtra(EXTRA_CHANNEL_ID, -1)
        canManage = intent.getBooleanExtra(EXTRA_CAN_MANAGE, false)
        val name = intent.getStringExtra(EXTRA_CHANNEL_NAME) ?: "канал"
        b.tvTitle.text = "# $name"

        adapter = ServerMessageAdapter(
            myId = Session.effectiveId,
            onAction = ::showMessageActions,
            onAttachmentClick = ::openAttachment,
            onToggleReaction = ::reactTo
        )
        b.rvMessages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        b.rvMessages.adapter = adapter

        b.tvBack.setOnClickListener { finish() }
        b.btnSend.setOnClickListener { onSend() }
        b.btnCancelReply.setOnClickListener { clearReplyEdit() }
        b.btnPins.setOnClickListener { showPinsList() }
    }

    /** Список закреплённых сообщений канала — ПЕРЕНЕСЕНО из testapk. */
    private fun showPinsList() {
        lifecycleScope.launch {
            val pins = runCatching {
                com.pismo.messenger.data.SocialRepository.pinnedChannel(channelId)
            }.getOrDefault(emptyList())
            if (pins.isEmpty()) {
                toast("Нет закреплённых сообщений")
                return@launch
            }
            val labels = pins.map { "${it.sender}: ${it.text.take(60)}" }
            com.pismo.messenger.util.ContextMenu.show(b.btnPins, labels, title = "Закреплённые сообщения") {}
        }
    }

    override fun onResume() {
        super.onResume()
        startPolling()
        // Отмечаем канал прочитанным при входе — ПЕРЕНЕСЕНО из testapk.
        // Раньше бейдж непрочитанного/упоминаний в списке каналов вообще
        // не считался, поэтому и сбрасывать было нечего.
        lifecycleScope.launch { runCatching { ServerRepository.markChannelRead(Session.effectiveId, channelId) } }
    }

    override fun onPause() {
        super.onPause()
        pollingJob?.cancel()
    }

    private fun startPolling() {
        pollingJob?.cancel()
        pollingJob = lifecycleScope.launch {
            while (isActive) {
                refresh()
                delay(2500)
            }
        }
    }

    private suspend fun refresh() {
        try {
            var msgs = ServerRepository.loadMessages(channelId)
            // Реакции + закреп — ПЕРЕНЕСЕНО из testapk, см. ChatActivity.refresh().
            if (msgs.isNotEmpty()) {
                val ids = msgs.map { it.id }
                val reactMap = runCatching {
                    com.pismo.messenger.data.SocialRepository.reactionsForMessages(
                        ids, com.pismo.messenger.data.Scope.SERVER, Session.effectiveId
                    )
                }.getOrDefault(emptyMap())
                val pinned = runCatching {
                    com.pismo.messenger.data.SocialRepository.pinnedIds(com.pismo.messenger.data.Scope.SERVER)
                }.getOrDefault(emptySet())
                if (reactMap.isNotEmpty() || pinned.isNotEmpty()) {
                    msgs = msgs.map { m -> m.copy(reactions = reactMap[m.id] ?: emptyList(), isPinned = m.id in pinned) }
                }
            }
            val wasEmpty = adapter.isEmpty()
            val atBottom = !b.rvMessages.canScrollVertically(1)
            adapter.submit(msgs)
            if (msgs.isNotEmpty() && (wasEmpty || atBottom)) {
                b.rvMessages.scrollToPosition(msgs.size - 1)
            }
        } catch (_: Exception) { /* следующий тик попробует снова */ }
    }

    private fun onSend() {
        val text = b.etMessage.text.toString().trim()

        if (editingId > 0) {
            if (text.isBlank()) return
            val id = editingId
            clearReplyEdit()
            b.etMessage.setText("")
            lifecycleScope.launch {
                runCatching { ServerRepository.editMessage(id, text) }
                    .onFailure { toast("Ошибка редактирования: ${it.message}") }
                refresh()
            }
            return
        }

        if (text.isBlank()) return
        val rid = replyToId
        b.etMessage.setText("")
        clearReplyEdit()

        lifecycleScope.launch {
            try {
                val newId = ServerRepository.sendMessage(channelId, Session.effectiveId, text, replyToId = rid)
                // Упоминания "@логин"/"@роль"/"@все" — ПЕРЕНЕСЕНО из testapk.
                // РАНЬШЕ бейдж упоминаний на сервере не считался вовсе (текст
                // в БД зашифрован, LIKE по нему найти "@..." не может). Здесь
                // разбираем упоминания, пока plain-текст ещё на руках.
                if (newId > 0) runCatching { ServerMentions.record(newId, channelId, Session.effectiveId, text) }
                refresh()
            } catch (e: Exception) {
                toast("Ошибка отправки: ${e.message}")
            }
        }
    }

    private fun showMessageActions(m: ServerMessage, anchor: View) {
        val mine = m.isMine(Session.effectiveId)
        // "Реакция"/"Закрепить" — ПЕРЕНЕСЕНО из testapk, см. ChatActivity
        // (та же идея, только scope=SERVER и без правки/удаления текста —
        // в server_messages нет is_deleted/edited_at, см. Models.kt).
        val actions = buildList {
            add("Ответить")
            add("Реакция")
            if (m.text.isNotBlank()) add("Копировать")
            add(if (m.isPinned) "Открепить" else "Закрепить")
            if (mine) add("Редактировать")
            if (mine || canManage) add("Удалить")
        }
        com.pismo.messenger.util.ContextMenu.show(anchor, actions) { i ->
            when (actions[i]) {
                "Ответить" -> startReply(m)
                "Реакция" -> showReactionPicker(m)
                "Закрепить", "Открепить" -> togglePin(m)
                "Копировать" -> copyText(m.text)
                "Редактировать" -> startEdit(m)
                "Удалить" -> confirmDelete(m)
            }
        }
    }

    private fun startReply(m: ServerMessage) {
        replyToId = m.id
        editingId = -1
        b.replyBar.visibility = View.VISIBLE
        b.tvReplyTitle.text = "Ответ • ${m.senderName}"
        b.tvReplyBody.text = m.text.ifBlank { "вложение" }
    }

    private fun startEdit(m: ServerMessage) {
        editingId = m.id
        replyToId = -1
        b.replyBar.visibility = View.VISIBLE
        b.tvReplyTitle.text = "Редактирование"
        b.tvReplyBody.text = m.text
        b.etMessage.setText(m.text)
        b.etMessage.setSelection(m.text.length)
    }

    private fun clearReplyEdit() {
        replyToId = -1
        editingId = -1
        b.replyBar.visibility = View.GONE
    }

    private fun confirmDelete(m: ServerMessage) {
        AlertDialog.Builder(this)
            .setMessage("Удалить сообщение?")
            .setPositiveButton("Удалить") { _, _ ->
                lifecycleScope.launch {
                    runCatching { ServerRepository.deleteMessage(m.id) }
                        .onFailure { toast("Ошибка удаления: ${it.message}") }
                    refresh()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun copyText(text: String) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("message", text))
        toast("Скопировано")
    }

    // ── реакции / закреп — ПЕРЕНЕСЕНО из testapk (см. ChatActivity, та же логика) ──
    // РЕДИЗАЙН: системные эмодзи телефона через EmojiPickerDialog, без
    // своего списка и без текстового поля ввода — см. подробный комментарий
    // в util/EmojiPicker.kt.
    private fun showReactionPicker(m: ServerMessage) {
        com.pismo.messenger.util.EmojiPickerDialog.show(this) { emoji -> reactTo(m, emoji) }
    }

    private fun reactTo(m: ServerMessage, emoji: String) {
        lifecycleScope.launch {
            runCatching {
                com.pismo.messenger.data.SocialRepository.toggleReaction(
                    m.id, com.pismo.messenger.data.Scope.SERVER, Session.effectiveId, emoji
                )
            }
            refresh()
        }
    }

    private fun togglePin(m: ServerMessage) {
        lifecycleScope.launch {
            runCatching {
                com.pismo.messenger.data.SocialRepository.togglePin(
                    m.id, com.pismo.messenger.data.Scope.SERVER, Session.effectiveId
                )
            }
            refresh()
        }
    }

    private fun openAttachment(m: ServerMessage) {
        // Просмотр вложений серверных сообщений — упрощённый (текстовые каналы серверов
        // в этой версии рассчитаны в первую очередь на текст; полноценные медиа как в ЛС
        // можно добавить по образцу ChatActivity.openAttachment при необходимости).
        toast("Открытие вложений серверных сообщений скоро появится")
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
