package com.pismo.messenger.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.data.Server
import com.pismo.messenger.databinding.ItemServerIconBinding
import com.pismo.messenger.util.Avatars

/**
 * Вертикальная колонка иконок серверов в левой постоянной панели —
 * РЕДИЗАЙН (раньше это была горизонтальная полоса вверху экрана, см.
 * подробный комментарий в activity_main.xml). Пользователь: "у нас есть
 * сервера и лс сверху кружочки их нужно переместить на левую сторону
 * чтобы экран не менялся и можно переключать с сервера на лс".
 */
class ServerRailAdapter(
    private val onClick: (Server) -> Unit
) : RecyclerView.Adapter<ServerRailAdapter.VH>() {

    private val items = ArrayList<Server>()
    /** id сервера, который сейчас открыт справа — для индикатора "выбран"
     *  (белая полоска слева от иконки, как у вкладки ЛС). -1 = ЛС открыты. */
    private var selectedServerId = -1

    fun submit(list: List<Server>) {
        items.clear(); items.addAll(list); notifyDataSetChanged()
    }

    /** Вызывается при переключении между ЛС/сервером — перекрашивает
     *  индикатор БЕЗ полной перезагрузки списка из сети. */
    fun setSelected(serverId: Int) {
        selectedServerId = serverId
        notifyDataSetChanged()
    }

    inner class VH(val b: ItemServerIconBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemServerIconBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val s = items[position]
        // Эмодзи-иконка вместо инициалов, если задана при создании сервера
        // (см. MainActivity.createServerDialog) — НОВОЕ, не было ни на ПК,
        // ни в testapk, добавлено по прямой просьбе пользователя.
        holder.b.tvServerIcon.text = s.emoji.ifEmpty { serverInitials(s.name) }
        val bg = holder.b.tvServerIcon.background?.mutate()
        if (bg is android.graphics.drawable.GradientDrawable) {
            bg.setColor(Avatars.colorFor(s.id + 5000))
        }
        holder.b.serverSelectedIndicator.visibility =
            if (s.id == selectedServerId) View.VISIBLE else View.INVISIBLE
        holder.b.root.setOnClickListener { onClick(s) }
    }

    private fun serverInitials(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "?"
        val parts = trimmed.split(' ', '-', '_').filter { it.isNotBlank() }
        return if (parts.size >= 2) "${parts[0][0]}${parts[1][0]}".uppercase()
        else trimmed.take(2).uppercase()
    }
}

