package com.pismo.messenger.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.R
import com.pismo.messenger.data.Conversation
import com.pismo.messenger.databinding.ItemConversationBinding
import com.pismo.messenger.util.AvatarLoader

class ConversationAdapter(
    private val onClick: (Conversation) -> Unit,
    private val onLongClick: (Conversation, View) -> Unit = { _, _ -> }
) : RecyclerView.Adapter<ConversationAdapter.VH>() {

    private val items = ArrayList<Conversation>()
    /** uid -> статус присутствия (0 offline/1 idle/2 online), см. PresenceRepository.
     *  Обновляется отдельно от submit() лёгким notifyDataSetChanged(), т.к.
     *  опрашивается гораздо чаще, чем перезагружается список диалогов. */
    private var presence: Map<Int, Int> = emptyMap()

    fun submit(list: List<Conversation>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    /** Обновляет только цветные точки присутствия под личными чатами — как
     *  ChannelAdapter.updatePresence, дёшево и не трогает остальной список. */
    fun updatePresence(map: Map<Int, Int>) {
        presence = map
        notifyDataSetChanged()
    }

    /** id собеседников из личных чатов (без групп) — по ним опрашивается
     *  presence (у группы нет одного статуса, см. onBindViewHolder). */
    fun currentDirectIds(): List<Int> = items.filter { !it.isGroup }.map { it.id }

    inner class VH(val b: ItemConversationBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemConversationBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        // См. MessageAdapter.onCreateViewHolder — компактное Windows-style
        // всплывающее меню (util/ContextMenu.kt) появляется в точке long-press.
        com.pismo.messenger.util.ContextMenu.attachTouchTracking(b.root)
        return VH(b)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        val b = holder.b
        b.tvName.text = c.title
        b.tvLast.text = when {
            c.lastMessage.isNotBlank() -> c.lastMessage
            c.isGroup -> "${c.memberCount} участников"
            else -> ""
        }
        // Реальное фото аватарки — только для личных чатов (id там реально
        // указывает на users.id; у групп c.id — id группы, avatar_data для
        // групп не предусмотрен, оставляем букву).
        if (c.isGroup) {
            com.pismo.messenger.util.Avatars.apply(b.tvAvatar, c.title, c.id + 1000)
        } else {
            AvatarLoader.applyWithPhoto(b.tvAvatar, c.title, c.id)
        }

        // Присутствие — только для личных чатов (у группы нет одного статуса).
        if (!c.isGroup && presence.containsKey(c.id)) {
            b.presenceDot.visibility = View.VISIBLE
            b.presenceDot.setBackgroundResource(
                when (presence[c.id]) {
                    2 -> R.drawable.presence_online
                    1 -> R.drawable.presence_idle
                    else -> R.drawable.presence_offline
                }
            )
        } else {
            b.presenceDot.visibility = View.GONE
        }

        if (c.unread > 0) {
            b.tvBadge.text = c.unread.toString()
            b.tvBadge.visibility = android.view.View.VISIBLE
        } else {
            b.tvBadge.visibility = android.view.View.GONE
        }

        b.root.setOnClickListener { onClick(c) }
        b.root.setOnLongClickListener { onLongClick(c, it); true }
    }
}

