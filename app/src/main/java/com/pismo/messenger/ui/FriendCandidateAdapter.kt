package com.pismo.messenger.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.data.FriendCandidate
import com.pismo.messenger.data.FriendStatus
import com.pismo.messenger.databinding.ItemFriendCandidateBinding
import com.pismo.messenger.util.AvatarLoader

/**
 * Список кандидатов в друзья (вкладка "Поиск") ИЛИ входящих заявок (вкладка
 * "Заявки") — см. PeopleSearchActivity. Кнопка меняется в зависимости от
 * FriendStatus: NONE→"Добавить", OUTGOING→"Заявка отправлена" (неактивна),
 * INCOMING→"Принять"+"✕ Отклонить", FRIENDS→"Друзья" (неактивна).
 */
class FriendCandidateAdapter(
    private val onAdd: (FriendCandidate) -> Unit,
    private val onAccept: (FriendCandidate) -> Unit,
    private val onReject: (FriendCandidate) -> Unit
) : RecyclerView.Adapter<FriendCandidateAdapter.VH>() {

    private val items = ArrayList<FriendCandidate>()

    fun submit(list: List<FriendCandidate>) {
        items.clear(); items.addAll(list); notifyDataSetChanged()
    }

    inner class VH(val b: ItemFriendCandidateBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(ItemFriendCandidateBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        val b = holder.b
        b.tvName.text = c.user.displayName
        AvatarLoader.applyWithPhoto(b.tvAvatar, c.user.displayName, c.user.id)

        b.btnReject.visibility = if (c.status == FriendStatus.INCOMING) View.VISIBLE else View.GONE
        b.btnReject.setOnClickListener { onReject(c) }

        when (c.status) {
            FriendStatus.NONE -> {
                b.btnAction.text = "Добавить"
                b.btnAction.isEnabled = true
                b.btnAction.alpha = 1f
                b.btnAction.setOnClickListener { onAdd(c) }
            }
            FriendStatus.OUTGOING -> {
                b.btnAction.text = "Заявка отправлена"
                b.btnAction.isEnabled = false
                b.btnAction.alpha = 0.6f
                b.btnAction.setOnClickListener(null)
            }
            FriendStatus.INCOMING -> {
                b.btnAction.text = "Принять"
                b.btnAction.isEnabled = true
                b.btnAction.alpha = 1f
                b.btnAction.setOnClickListener { onAccept(c) }
            }
            FriendStatus.FRIENDS -> {
                b.btnAction.text = "✓ Друзья"
                b.btnAction.isEnabled = false
                b.btnAction.alpha = 0.6f
                b.btnAction.setOnClickListener(null)
            }
        }
    }
}
