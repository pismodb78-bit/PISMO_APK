package com.pismo.messenger.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.data.ServerMember
import com.pismo.messenger.databinding.ItemSelectUserBinding
import com.pismo.messenger.util.AvatarLoader

class ServerMemberAdapter(
    private val ownerId: Int,
    private val onLongClick: (ServerMember, View) -> Unit
) : RecyclerView.Adapter<ServerMemberAdapter.VH>() {

    private val items = ArrayList<ServerMember>()

    fun submit(list: List<ServerMember>) {
        items.clear(); items.addAll(list); notifyDataSetChanged()
    }

    inner class VH(val b: ItemSelectUserBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemSelectUserBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        com.pismo.messenger.util.ContextMenu.attachTouchTracking(b.root)
        return VH(b)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val m = items[position]
        val b = holder.b
        b.chk.visibility = View.GONE
        val owner = m.userId == ownerId
        b.tvName.text = if (owner) "${m.displayName} · владелец" else m.displayName
        AvatarLoader.applyWithPhoto(b.tvAvatar, m.displayName, m.userId)
        b.root.setOnLongClickListener { onLongClick(m, it); true }
    }
}
