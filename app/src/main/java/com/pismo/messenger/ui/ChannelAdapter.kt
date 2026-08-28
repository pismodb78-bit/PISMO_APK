package com.pismo.messenger.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.R
import com.pismo.messenger.data.ChannelType
import com.pismo.messenger.data.ServerChannel
import com.pismo.messenger.data.ServerChannelBadge
import com.pismo.messenger.data.VoicePresenceEntry
import com.pismo.messenger.databinding.ItemServerChannelBinding
import com.pismo.messenger.databinding.ItemVoiceMemberBinding

/**
 * Список каналов сервера: текстовые (клик → открыть чат) и голосовые
 * (клик "Войти" → звонок; ниже список "кто сейчас в эфире").
 *
 * onOpenVoiceChat — НОВОЕ: чат ПОД голосовым каналом (иконка "#" рядом с
 * "Войти"), как в Discord. Пользователь: "чатов которые находятся в
 * ГОЛОСОВЫХ каналах тоесть есть 3 чата" — раньше у голосового канала не
 * было вообще никакой текстовой переписки, войти в него можно было только
 * звонком.
 */
class ChannelAdapter(
    private val onOpenText: (ServerChannel) -> Unit,
    private val onJoinVoice: (ServerChannel) -> Unit,
    private val onOpenVoiceChat: (ServerChannel) -> Unit,
    private val onLongClick: (ServerChannel, View) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.VH>() {

    private val items = ArrayList<ServerChannel>()
    private var presence: Map<Int, List<VoicePresenceEntry>> = emptyMap()
    /** Бейджи упоминаний по channel_id — ПЕРЕНЕСЕНО из testapk, см.
     *  ServerRepository.badges(). Раньше цифра упоминаний "не работала
     *  никогда" — считалась LIKE-поиском по зашифрованному тексту. */
    private var badges: Map<Int, ServerChannelBadge> = emptyMap()

    fun submit(list: List<ServerChannel>) {
        items.clear(); items.addAll(list); notifyDataSetChanged()
    }

    /** Обновляет только "в эфире" списки, не трогая остальную разметку (дёшево, как в десктопе). */
    fun updatePresence(map: Map<Int, List<VoicePresenceEntry>>) {
        presence = map
        notifyDataSetChanged()
    }

    fun updateBadges(map: Map<Int, ServerChannelBadge>) {
        badges = map
        notifyDataSetChanged()
    }

    inner class VH(val b: ItemServerChannelBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemServerChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        com.pismo.messenger.util.ContextMenu.attachTouchTracking(b.rowChannel)
        return VH(b)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val ch = items[position]
        val b = holder.b
        val isVoice = ch.type == ChannelType.VOICE
        b.tvChannelIcon.visibility = if (isVoice) View.GONE else View.VISIBLE
        b.ivVoiceChannelIcon.visibility = if (isVoice) View.VISIBLE else View.GONE
        b.tvChannelName.text = ch.name
        b.btnJoinVoice.visibility = if (isVoice) View.VISIBLE else View.GONE
        b.btnVoiceChat.visibility = if (isVoice) View.VISIBLE else View.GONE
        b.btnVoiceChat.setOnClickListener { onOpenVoiceChat(ch) }

        // Бейдж упоминаний — только для текстовых каналов, не считая
        // приглушённые (muted_notifs=1, как на десктопе — заглушенный канал
        // не должен привлекать внимание красной цифрой).
        val badge = if (!isVoice) badges[ch.id] else null
        if (badge != null && badge.mentions > 0 && !badge.muted) {
            b.tvMentionBadge.visibility = View.VISIBLE
            b.tvMentionBadge.text = if (badge.mentions > 99) "99+" else badge.mentions.toString()
        } else {
            b.tvMentionBadge.visibility = View.GONE
        }

        b.rowChannel.setOnClickListener { if (isVoice) onJoinVoice(ch) else onOpenText(ch) }
        b.rowChannel.setOnLongClickListener { onLongClick(ch, it); true }
        b.btnJoinVoice.setOnClickListener { onJoinVoice(ch) }

        b.voiceMembers.removeAllViews()
        val list = if (isVoice) presence[ch.id].orEmpty() else emptyList()
        if (list.isEmpty()) {
            b.voiceMembers.visibility = View.GONE
        } else {
            b.voiceMembers.visibility = View.VISIBLE
            val inflater = LayoutInflater.from(b.root.context)
            for (m in list) {
                val vb = ItemVoiceMemberBinding.inflate(inflater, b.voiceMembers, false)
                vb.tvVoiceName.text = m.displayName
                vb.tvVoiceIcon.setImageResource(if (m.streaming) R.drawable.ic_camera else R.drawable.ic_volume)
                b.voiceMembers.addView(vb.root)
            }
        }
    }
}
