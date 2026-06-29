package com.pismo.messenger.ui

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.R
import com.pismo.messenger.data.AttachKind
import com.pismo.messenger.data.Message
import com.pismo.messenger.databinding.ItemMessageBinding

class MessageAdapter(
    private val myId: Int,
    private val showSenderNames: Boolean,
    private val onAction: (Message, View) -> Unit,
    private val onAttachmentClick: (Message) -> Unit,
    private val loadImageInto: (Message, ImageView) -> Unit
) : RecyclerView.Adapter<MessageAdapter.VH>() {

    private val items = ArrayList<Message>()

    fun submit(list: List<Message>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun isEmpty() = items.isEmpty()

    inner class VH(val b: ItemMessageBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val m = items[position]
        val b = holder.b
        val mine = m.isMine(myId)

        (b.root as LinearLayout).gravity = if (mine) Gravity.END else Gravity.START
        b.bubble.setBackgroundResource(if (mine) R.drawable.bubble_mine else R.drawable.bubble_other)

        // цитата ответа
        if (m.replyToId > 0 && (m.replyPreview != null || m.replySender != null)) {
            b.replyQuote.visibility = View.VISIBLE
            b.tvReplySender.text = m.replySender ?: ""
            b.tvReplyText.text = (m.replyPreview ?: "").ifBlank { "вложение" }
        } else {
            b.replyQuote.visibility = View.GONE
        }

        // имя отправителя (в группах, для чужих)
        if (showSenderNames && !mine && m.senderName.isNotBlank()) {
            b.tvSender.text = m.senderName
            b.tvSender.visibility = View.VISIBLE
        } else {
            b.tvSender.visibility = View.GONE
        }

        // вложения
        b.ivImage.visibility = View.GONE
        b.tvAttach.visibility = View.GONE
        b.ivImage.setImageDrawable(null)
        if (!m.isDeleted) when (m.attach) {
            AttachKind.IMAGE -> {
                b.ivImage.visibility = View.VISIBLE
                loadImageInto(m, b.ivImage)
                b.ivImage.setOnClickListener { onAttachmentClick(m) }
            }
            AttachKind.AUDIO -> showAttachChip(b, "🎵 Голосовое ${voiceSeconds(m.fileName)} ▶", m)
            AttachKind.VIDEO ->
                if (isCircle(m.fileName)) showAttachChip(b, "⭕ Видео-кружок ▶", m)
                else showAttachChip(b, "🎬 Видео ▶", m)
            AttachKind.FILE -> showAttachChip(b, "📎 ${m.fileName ?: "Файл"}", m)
            AttachKind.NONE -> {}
        }

        // текст
        if (m.text.isNotBlank()) {
            b.tvText.text = m.text
            b.tvText.visibility = View.VISIBLE
            b.tvText.alpha = if (m.isDeleted) 0.6f else 1f
        } else {
            b.tvText.visibility = View.GONE
        }

        b.tvEdited.visibility = if (m.isEdited && !m.isDeleted) View.VISIBLE else View.GONE
        // Галочки статуса (только для личных чатов и своих сообщений):
        // ✓ — отправлено, ✓✓ — прочитано.
        val check = if (mine && !showSenderNames) if (m.isRead) "  ✓✓" else "  ✓" else ""
        b.tvTime.text = formatTime(m.createdAt) + check

        // long-press → действия (для не удалённых)
        b.bubble.setOnLongClickListener {
            if (!m.isDeleted) onAction(m, it)
            true
        }
    }

    private fun showAttachChip(b: ItemMessageBinding, label: String, m: Message) {
        b.tvAttach.visibility = View.VISIBLE
        b.tvAttach.text = label
        b.tvAttach.setOnClickListener { onAttachmentClick(m) }
    }

    private fun formatTime(raw: String): String =
        if (raw.length >= 16) raw.substring(11, 16) else raw

    private fun isCircle(fileName: String?): Boolean =
        fileName?.startsWith("circle") == true

    /** "voice_12.m4a" → "12 сек". */
    private fun voiceSeconds(fileName: String?): String {
        val sec = fileName?.substringAfter("voice_", "")?.substringBefore(".")?.toIntOrNull()
        return if (sec != null) "$sec сек" else "сообщение"
    }
}
