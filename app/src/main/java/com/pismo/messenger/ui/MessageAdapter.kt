package com.pismo.messenger.ui

import android.graphics.BitmapFactory
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.R
import com.pismo.messenger.data.Message
import com.pismo.messenger.databinding.ItemMessageBinding

class MessageAdapter(
    private val myId: Int,
    private val showSenderNames: Boolean
) : RecyclerView.Adapter<MessageAdapter.VH>() {

    private val items = ArrayList<Message>()

    fun submit(list: List<Message>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun isEmpty() = items.isEmpty()

    inner class VH(val b: ItemMessageBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemMessageBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(b)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val m = items[position]
        val b = holder.b
        val mine = m.isMine(myId)

        // выравнивание пузыря (root — вертикальный LinearLayout)
        (b.root as LinearLayout).gravity = if (mine) Gravity.END else Gravity.START
        b.bubble.setBackgroundResource(
            if (mine) R.drawable.bubble_mine else R.drawable.bubble_other
        )

        // имя отправителя (только в группах и только для чужих)
        if (showSenderNames && !mine && m.senderName.isNotBlank()) {
            b.tvSender.text = m.senderName
            b.tvSender.visibility = View.VISIBLE
        } else {
            b.tvSender.visibility = View.GONE
        }

        // текст
        if (m.text.isNotBlank()) {
            b.tvText.text = m.text
            b.tvText.visibility = View.VISIBLE
        } else {
            b.tvText.visibility = View.GONE
        }

        // картинка
        if (m.hasImage && m.imageData != null) {
            val bmp = runCatching {
                BitmapFactory.decodeByteArray(m.imageData, 0, m.imageData.size)
            }.getOrNull()
            if (bmp != null) {
                b.ivImage.setImageBitmap(bmp)
                b.ivImage.visibility = View.VISIBLE
            } else {
                b.ivImage.visibility = View.GONE
            }
        } else {
            b.ivImage.setImageDrawable(null)
            b.ivImage.visibility = View.GONE
        }

        b.tvTime.text = formatTime(m.createdAt)
    }

    private fun formatTime(raw: String): String {
        // raw: "yyyy-MM-dd HH:mm" → "HH:mm"
        return if (raw.length >= 16) raw.substring(11, 16) else raw
    }
}
