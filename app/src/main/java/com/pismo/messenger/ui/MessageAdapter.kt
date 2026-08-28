package com.pismo.messenger.ui

import android.graphics.Outline
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.pismo.messenger.R
import com.pismo.messenger.data.AttachKind
import com.pismo.messenger.data.Message
import com.pismo.messenger.databinding.ItemMessageBinding

class MessageAdapter(
    private val myId: Int,
    private val showSenderNames: Boolean,
    private val onAction: (Message, View) -> Unit,
    private val onAttachmentClick: (Message) -> Unit,
    private val onLongPressAttachment: (Message) -> Unit,
    private val loadImageInto: (Message, ImageView) -> Unit,
    /** Тап по своей уже стоящей реакции или по "+" в панели быстрых реакций —
     *  ПЕРЕНЕСЕНО из testapk (ReactionsRepository.toggle). Раньше реакций
     *  не было вовсе, хотя таблица message_reactions уже используется на
     *  сервере другими клиентами. */
    private val onToggleReaction: (Message, String) -> Unit = { _, _ -> },
    /** Загружает круглый плеер: превью (первый кадр) в ivCircle, длительность в tvDuration.
     *  Отдельная функция — decode() всех кадров вызывается только при реальном
     *  воспроизведении (клик), а не на каждую отрисовку строки списка. */
    private val loadCircleThumbnail: (Message, ImageView, android.widget.TextView) -> Unit,
    /** Клик по кружочку: play/pause. Реализация (какой именно кружок сейчас играет,
     *  MediaPlayer для звука, цикл кадров) остаётся в ChatActivity, у которой уже есть
     *  lifecycleScope и общий контроль над воспроизведением аудио сообщений. */
    private val onCircleToggle: (Message, ImageView, android.widget.TextView) -> Unit,
    /** Клик по голосовому: play/pause — так же остаётся в ChatActivity (общий
     *  MediaPlayer, чтобы одновременно играло только одно голосовое). */
    private val onVoiceToggle: (Message) -> Unit
) : RecyclerView.Adapter<MessageAdapter.VH>() {

    private val items = ArrayList<Message>()

    /** id сообщения с кружком, который сейчас проигрывается (или -1) — чтобы
     *  периодический refresh() (поллинг) не сбрасывал иконку ▶/⏸ на середине
     *  воспроизведения через notifyDataSetChanged(). */
    var playingCircleId: Int = -1

    /** id голосового сообщения, которое сейчас проигрывается (или -1) — та же
     *  идея, что и playingCircleId, но для обычных голосовых (AttachKind.AUDIO).
     *  РАНЬШЕ кнопки play/pause у голосовых не было вовсе, поэтому не было и
     *  этого состояния — пользователь прямо просил видеть, играет ли сейчас
     *  голосовое ("▶/⏸"). */
    var playingAudioId: Int = -1

    /** Текущая позиция воспроизведения (в секундах) для playingAudioId.
     *  РАНЬШЕ рядом с голосовым всегда была ПОЛНАЯ длительность записи и она
     *  никогда не менялась во время игры — пользователь пожаловался "нужно
     *  сделать таймер, а не статичный (0:04), чтоб было понятно что и куда"
     *  (то есть видно, сколько уже проиграно). ChatActivity дёргает
     *  updateVoicePosition() каждые ~400мс, пока голосовое играет; когда оно
     *  не играет — снова показывается просто полная длительность записи. */
    private var playingAudioPositionSec: Int = 0

    /** Дёргается из ChatActivity периодическим тикером, пока голосовое
     *  проигрывается — обновляет ТОЛЬКО строку с этим сообщением
     *  (notifyItemChanged), а не весь список, чтобы не моргали остальные
     *  пузыри чата на каждый тик таймера. */
    fun updateVoicePosition(messageId: Int, positionSec: Int) {
        if (playingAudioId != messageId) return
        playingAudioPositionSec = positionSec
        val idx = items.indexOfFirst { it.id == messageId }
        if (idx >= 0) notifyItemChanged(idx)
    }

    fun submit(list: List<Message>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun isEmpty() = items.isEmpty()

    inner class VH(val b: ItemMessageBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        // Видео-кружок должен выглядеть КАК КРУЖОК (без плеера-рамки), а не
        // квадратным превью с иконкой паузы поверх — раньше ivCircle не
        // обрезался в овал вовсе, из-за чего сообщение выглядело как обычный
        // квадратный видео-плеер, а не круглое видео-сообщение (как в
        // десктопном VideoCirclePlayer). clipToOutline применяем один раз
        // при создании ViewHolder — форма контейнера не меняется между
        // перепривязками одного и того же вью.
        b.circleContainer.clipToOutline = true
        b.circleContainer.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) = outline.setOval(0, 0, v.width, v.height)
        }
        // Запоминаем точку касания на пузыре — чтобы компактное всплывающее
        // меню (см. util/ContextMenu.kt) появлялось РОВНО там, где палец
        // держал long-press, как курсор мыши в Windows, а не по центру экрана.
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

        // закреп — ПЕРЕНЕСЕНО из testapk, см. Message.isPinned/SocialRepository.
        b.tvPinBadge.visibility = if (m.isPinned) View.VISIBLE else View.GONE

        // реакции-эмодзи — ПЕРЕНЕСЕНО из testapk (ReactionsRepository).
        // Тап по уже стоящему чипу — тумблер (снять свою реакцию либо
        // добавить эту же, если её ещё нет). Чипы перестраиваются каждый
        // раз занова (их обычно 1-5 штук на сообщение, RecyclerView и так
        // перепривязывает вью целиком при поллинге — дороже не станет).
        if (m.reactions.isNotEmpty()) {
            b.reactionsGroup.visibility = View.VISIBLE
            b.reactionsGroup.removeAllViews()
            val ctx = b.reactionsGroup.context
            for (r in m.reactions) {
                val chip = Chip(ctx).apply {
                    text = if (r.count > 1) "${r.emoji} ${r.count}" else r.emoji
                    textSize = 13f
                    chipMinHeight = ctx.resources.displayMetrics.density * 26f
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

        // вложения
        b.ivImage.visibility = View.GONE
        b.tvAttach.visibility = View.GONE
        b.circleContainer.visibility = View.GONE
        b.voiceRow.visibility = View.GONE
        b.ivImage.setImageDrawable(null)
        if (!m.isDeleted) when (m.attach) {
            AttachKind.IMAGE -> {
                b.ivImage.visibility = View.VISIBLE
                loadImageInto(m, b.ivImage)
                b.ivImage.setOnClickListener { onAttachmentClick(m) }
                // Долгое нажатие — меню "Скачать" (и другие действия с вложением),
                // отдельно от обычного long-press по всему пузырю (тот открывает
                // "Ответить/Копировать/Удалить" и т.п., это разные меню).
                b.ivImage.setOnLongClickListener { onLongPressAttachment(m); true }
            }
            AttachKind.AUDIO -> {
                // РАНЬШЕ голосовое было просто текстовым чипом "֍ Голосовое 3
                // сек ▶" без прогресса/понятной кнопки — теперь отдельный
                // виджет с круглой тёмной кнопкой ▶/⏸ и подписью вида
                // "Голосовое сообщение (0:07)", как прямо просил пользователь.
                b.voiceRow.visibility = View.VISIBLE
                val totalSec = if (m.audioDurationSec >= 0) m.audioDurationSec else 0
                // Пока ИМЕННО это голосовое играет — показываем "прошло/всего"
                // (живой таймер), иначе — просто полную длительность записи,
                // как и раньше. См. updateVoicePosition() выше.
                val isPlayingThis = playingAudioId == m.id
                val shownSec = if (isPlayingThis) playingAudioPositionSec.coerceIn(0, totalSec) else totalSec
                b.tvVoiceLabel.text = "Голосовое сообщение (${shownSec / 60}:${"%02d".format(shownSec % 60)}" +
                    (if (isPlayingThis) " / ${totalSec / 60}:${"%02d".format(totalSec % 60)}" else "") + ")"
                b.btnVoicePlay.text = if (isPlayingThis) "⏸" else "▶"
                val toggle = { onVoiceToggle(m) }
                b.btnVoicePlay.setOnClickListener { toggle() }
                b.voiceRow.setOnClickListener { toggle() }
                b.voiceRow.setOnLongClickListener { onLongPressAttachment(m); true }
            }
            AttachKind.VIDEO ->
                // Раньше кружок отличался от обычного видео по fileName
                // ("circle..."), но десктоп никогда не пишет fileName для
                // video_data (см. Message.isCircle) — из-за этого ВСЕ
                // видео-сообщения с телефона показывались как "🎬 Видео" и
                // не открывались. Теперь используется m.isCircle — дёшево
                // вычисленный на сервере (SQL) признак по магическим байтам
                // PSMOVID1, а не по имени файла.
                if (m.isCircle) {
                    // Видео-кружок отображается и проигрывается ПРЯМО в пузыре
                    // (как в десктоп-клиенте: VideoCirclePlayer), а не в отдельном
                    // диалоговом окне — так удобнее пролистывать историю чата.
                    b.circleContainer.visibility = View.VISIBLE
                    // РАНЬШЕ значок play/pause был виден ВСЕГДА поверх кружка,
                    // включая момент реального воспроизведения — пользователь
                    // жаловался "показывает значок паузы на весь кружок и не
                    // видно что в середине за ним". Настоящий видео-кружок (как
                    // в Telegram/десктопе) должен выглядеть КАК КРУЖОК: значок
                    // виден только пока видео НЕ играет (приглашение нажать),
                    // а во время воспроизведения полностью скрыт — видно само видео.
                    val isPlaying = playingCircleId == m.id
                    b.tvCirclePlay.visibility = if (isPlaying) View.GONE else View.VISIBLE
                    b.tvCirclePlay.text = "▶"
                    loadCircleThumbnail(m, b.ivCircle, b.tvCircleDuration)
                    val toggle = { onCircleToggle(m, b.ivCircle, b.tvCirclePlay) }
                    b.circleContainer.setOnClickListener { toggle() }
                    b.circleContainer.setOnLongClickListener { onLongPressAttachment(m); true }
                } else {
                    showAttachChip(b, "🎬 Видео ▶", m)
                }
            AttachKind.FILE -> {
                // Обычные видео-файлы теперь тоже идут как AttachKind.FILE
                // (file_data, как на десктопе) — показываем узнаваемую иконку
                // 🎬 вместо общего 📎, чтобы было понятно, что это видео и
                // клик откроет встроенный плеер (см. ChatActivity.openAttachment).
                val ext = m.fileName?.substringAfterLast('.', "")?.lowercase() ?: ""
                val isVideo = ext in setOf("mp4", "webm", "m4v", "ogv", "mov", "mkv", "avi", "3gp")
                val icon = if (isVideo) "🎬" else "📎"
                showAttachChip(b, "$icon ${m.fileName ?: "Файл"}", m)
            }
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
        b.tvAttach.setOnLongClickListener { onLongPressAttachment(m); true }
    }

    private fun formatTime(raw: String): String =
        if (raw.length >= 16) raw.substring(11, 16) else raw
}
