package com.pismo.messenger.ui

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.pismo.messenger.R
import com.pismo.messenger.data.AttachKind
import com.pismo.messenger.data.ServerMessage
import com.pismo.messenger.databinding.ItemMessageBinding

/** Список сообщений текстового канала сервера — переиспользует разметку item_message. */
class ServerMessageAdapter(
    private val myId: Int,
    private val onAction: (ServerMessage, View) -> Unit,
    private val onAttachmentClick: (ServerMessage) -> Unit,
    /** Реакции — ПЕРЕНЕСЕНО из testapk, см. MessageAdapter.onToggleReaction. */
    private val onToggleReaction: (ServerMessage, String) -> Unit = { _, _ -> }
) : RecyclerView.Adapter<ServerMessageAdapter.VH>() {

    private val items = ArrayList<ServerMessage>()

    fun submit(list: List<ServerMessage>) {
        items.clear(); items.addAll(list); notifyDataSetChanged()
    }

    fun isEmpty() = items.isEmpty()

    inner class VH(val b: ItemMessageBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        // См. MessageAdapter.onCreateViewHolder — та же логика для
        // компактного всплывающего Windows-style меню (util/ContextMenu.kt).
        com.pismo.messenger.util.ContextMenu.attachTouchTracking(b.bubble)
        return VH(b)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val m = items[position]
        val b = holder.b
        val mine = m.isMine(myId)

        (b.root as LinearLayout).gravity = if (mine) Gravity.END else Gravity.START
        b.bubble.setBackgroundResource(if (mine) R.drawable.bubble_mine else R.drawable.bubble_other)

        if (m.replyToId > 0 && (m.replyPreview != null || m.replySender != null)) {
            b.replyQuote.visibility = View.VISIBLE
            b.tvReplySender.text = m.replySender ?: ""
            b.tvReplyText.text = (m.replyPreview ?: "").ifBlank { "вложение" }
        } else {
            b.replyQuote.visibility = View.GONE
        }

        // В серверных каналах всегда показываем отправителя (как в Discord — общий канал).
        b.tvSender.visibility = if (!mine && m.senderName.isNotBlank()) View.VISIBLE else View.GONE
        b.tvSender.text = m.senderName

        // закреп / реакции — ПЕРЕНЕСЕНО из testapk (см. MessageAdapter — та же логика).
        b.tvPinBadge.visibility = if (m.isPinned) View.VISIBLE else View.GONE
        if (m.reactions.isNotEmpty()) {
            b.reactionsGroup.visibility = View.VISIBLE
            b.reactionsGroup.removeAllViews()
            val ctx = b.reactionsGroup.context
            for (r in m.reactions) {
                val chip = Chip(ctx).apply {
                    text = if (r.count > 1) "${r.emoji} ${r.count}" else r.emoji
                    textSize = 13f
                    isCheckable = false
                    chipBackgroundColor = android.content.res.ColorStateList.valueOf(
                        if (r.mine) ctx.getColor(R.color.blurple) else ctx.getColor(R.color.bg_input)
                    )
                    setTextColor(ctx.getColor(R.color.text_primary))
                    chipStrokeWidth = 0f
                    setOnClickListener { onToggleReaction(m, r.emoji) }
                }
                b.reactionsGroup.addView(chip)
            }
        } else {
            b.reactionsGroup.visibility = View.GONE
        }

        b.ivImage.visibility = View.GONE
        b.tvAttach.visibility = View.GONE
        b.ivImage.setImageDrawable(null)
        when (m.attach) {
            AttachKind.IMAGE -> {
                b.tvAttach.visibility = View.VISIBLE
                b.tvAttach.text = "🖼 Изображение ▶"
                b.tvAttach.setOnClickListener { onAttachmentClick(m) }
            }
            AttachKind.AUDIO -> { b.tvAttach.visibility = View.VISIBLE; b.tvAttach.text = "🎵 Голосовое ▶"; b.tvAttach.setOnClickListener { onAttachmentClick(m) } }
            AttachKind.VIDEO -> { b.tvAttach.visibility = View.VISIBLE; b.tvAttach.text = "🎬 Видео ▶"; b.tvAttach.setOnClickListener { onAttachmentClick(m) } }
            AttachKind.FILE -> { b.tvAttach.visibility = View.VISIBLE; b.tvAttach.text = "📎 ${m.fileName ?: "Файл"}"; b.tvAttach.setOnClickListener { onAttachmentClick(m) } }
            AttachKind.NONE -> {}
        }

        if (m.text.isNotBlank()) {
            b.tvText.text = m.text
            b.tvText.visibility = View.VISIBLE
        } else {
            b.tvText.visibility = View.GONE
        }

        b.tvEdited.visibility = View.GONE
        b.tvTime.text = formatTime(m.createdAt)

        b.bubble.setOnLongClickListener { onAction(m, it); true }
    }

    private fun formatTime(raw: String): String =
        if (raw.length >= 16) raw.substring(11, 16) else raw
}
