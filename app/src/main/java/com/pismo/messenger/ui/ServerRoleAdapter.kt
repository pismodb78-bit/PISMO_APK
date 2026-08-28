package com.pismo.messenger.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.data.ServerRoleInfo
import com.pismo.messenger.databinding.ItemServerRoleBinding

/**
 * Список ролей сервера — ПЕРЕНЕСЕНО из testapk. Тап по роли открывает
 * редактирование (название/цвет/права), см. ServerRolesActivity.
 */
class ServerRoleAdapter(
    private val onClick: (ServerRoleInfo) -> Unit
) : RecyclerView.Adapter<ServerRoleAdapter.VH>() {

    private val items = ArrayList<ServerRoleInfo>()

    fun submit(list: List<ServerRoleInfo>) {
        items.clear(); items.addAll(list); notifyDataSetChanged()
    }

    fun isEmpty() = items.isEmpty()

    inner class VH(val b: ItemServerRoleBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemServerRoleBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val r = items[position]
        val b = holder.b
        b.tvRoleName.text = r.name
        val dot = b.roleColorDot.background?.mutate()
        if (dot is GradientDrawable) {
            dot.setColor(runCatching { Color.parseColor(r.colorHex) }.getOrDefault(Color.GRAY))
        }
        val perms = buildList {
            if (r.canManage) add("управление")
            if (r.canChannels) add("каналы")
            if (r.canBan) add("бан")
            if (r.canKick) add("кик")
            if (r.canMute) add("мьют")
        }
        b.tvRolePerms.text = if (perms.isEmpty()) "нет прав" else perms.joinToString(", ")
        b.root.setOnClickListener { onClick(r) }
    }
}
