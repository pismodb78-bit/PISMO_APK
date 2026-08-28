package com.pismo.messenger.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.data.User
import com.pismo.messenger.databinding.ItemSelectUserBinding
import com.pismo.messenger.util.AvatarLoader

/** Список пользователей с галочками (создание группы / добавление участников). */
class SelectUserAdapter(
    private val users: List<User>
) : RecyclerView.Adapter<SelectUserAdapter.VH>() {

    private val selected = LinkedHashSet<Int>()

    fun selectedIds(): List<Int> = selected.toList()

    inner class VH(val b: ItemSelectUserBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemSelectUserBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = users.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val u = users[position]
        val b = holder.b
        b.tvName.text = u.displayName
        AvatarLoader.applyWithPhoto(b.tvAvatar, u.displayName, u.id)
        b.chk.isChecked = selected.contains(u.id)
        b.root.setOnClickListener {
            if (selected.contains(u.id)) selected.remove(u.id) else selected.add(u.id)
            b.chk.isChecked = selected.contains(u.id)
        }
    }
}
