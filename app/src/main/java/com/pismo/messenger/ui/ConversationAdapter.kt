package com.pismo.messenger.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.data.Conversation
import com.pismo.messenger.databinding.ItemConversationBinding
import com.pismo.messenger.util.Avatars

class ConversationAdapter(
    private val onClick: (Conversation) -> Unit,
    private val onLongClick: (Conversation) -> Unit = {}
) : RecyclerView.Adapter<ConversationAdapter.VH>() {

    private val items = ArrayList<Conversation>()

    fun submit(list: List<Conversation>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    inner class VH(val b: ItemConversationBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemConversationBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(b)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        val b = holder.b
        b.tvName.text = if (c.isGroup) "👥 ${c.title}" else c.title
        b.tvLast.text = when {
            c.lastMessage.isNotBlank() -> c.lastMessage
            c.isGroup -> "${c.memberCount} участников"
            else -> ""
        }
        Avatars.apply(b.tvAvatar, c.title, if (c.isGroup) c.id + 1000 else c.id)

        if (c.unread > 0) {
            b.tvBadge.text = c.unread.toString()
            b.tvBadge.visibility = android.view.View.VISIBLE
        } else {
            b.tvBadge.visibility = android.view.View.GONE
        }

        b.root.setOnClickListener { onClick(c) }
        b.root.setOnLongClickListener { onLongClick(c); true }
    }
}
