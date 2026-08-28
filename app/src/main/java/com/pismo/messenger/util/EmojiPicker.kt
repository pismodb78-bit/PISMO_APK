package com.pismo.messenger.util

import android.app.Activity
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.pismo.messenger.R

/**
 * Общий диалог выбора эмодзи — ПЕРЕИСПОЛЬЗУЕТСЯ и для реакции на сообщение
 * (ChatActivity/ServerChannelActivity), и для иконки сервера (MainActivity).
 *
 * ВТОРАЯ ВЕРСИЯ этого файла. ПЕРВАЯ версия использовала официальный виджет
 * Google androidx.emoji2.emojipicker.EmojiPickerView — теоретически он
 * должен показывать те же эмодзи, что есть на телефоне, но на практике сам
 * список эмодзи и растровый шрифт для них он ДОКАЧИВАЕТ через Google Play
 * Services при первом обращении. На реальном устройстве пользователя эта
 * докачка не сработала — пользователь сообщил "про эмодзи они не
 * загружаются" (пустая сетка).
 *
 * Теперь — свой список реальных Unicode-эмодзи (несколько сотен штук по
 * категориям, как в обычной эмодзи-клавиатуре), нарисованных ОБЫЧНЫМ
 * TextView. Рендерит их системный шрифт САМОГО ТЕЛЕФОНА — та же технология,
 * что уже используется для любого текста с эмодзи в приложении (сообщения,
 * реакции других людей и т.п.), поэтому докачивать нечего и всё работает
 * офлайн, ровно то, что просил пользователь: "эмодзи должны быть телфона".
 * Текстового поля поиска/ввода НЕТ — выбор только тапом по эмодзи в сетке.
 */
object EmojiPickerDialog {

    /** Категории — как в системной эмодзи-клавиатуре. Списки не претендуют
     *  на полноту Unicode (это заняло бы тысячи строк), но покрывают самые
     *  ходовые эмодзи каждой категории с запасом. */
    private val categories: List<Pair<String, List<String>>> = listOf(
        "🙂" to listOf(
            "😀","😃","😄","😁","😆","😅","🤣","😂","🙂","🙃","😉","😊","😇","🥰","😍","🤩",
            "😘","😗","😚","😙","😋","😛","😜","🤪","😝","🤑","🤗","🤭","🤫","🤔","🤐","🤨",
            "😐","😑","😶","😏","😒","🙄","😬","🤥","😌","😔","😪","🤤","😴","😷","🤒","🤕",
            "🤢","🤮","🤧","🥵","🥶","🥴","😵","🤯","🤠","🥳","😎","🤓","🧐","😕","😟","🙁",
            "☹️","😮","😯","😲","😳","🥺","😦","😧","😨","😰","😥","😢","😭","😱","😖","😣",
            "😞","😓","😩","😫","🥱","😤","😡","😠","🤬","😈","👿","💀","☠️","💩","🤡","👹"
        ),
        "👍" to listOf(
            "👋","🤚","🖐️","✋","🖖","👌","🤌","🤏","✌️","🤞","🤟","🤘","🤙","👈","👉","👆",
            "🖕","👇","☝️","👍","👎","✊","👊","🤛","🤜","👏","🙌","👐","🤲","🤝","🙏","💪",
            "🦾","🦿","🦵","🦶","👂","🦻","👃","🧠","🫀","🫁","👀","👁️","👅","👄","💋","🩸"
        ),
        "🐶" to listOf(
            "🐶","🐱","🐭","🐹","🐰","🦊","🐻","🐼","🐨","🐯","🦁","🐮","🐷","🐸","🐵","🙈",
            "🙉","🙊","🐔","🐧","🐦","🐤","🦆","🦅","🦉","🦇","🐺","🐗","🐴","🦄","🐝","🐛",
            "🦋","🐌","🐞","🐜","🦗","🕷️","🦂","🐢","🐍","🦎","🦖","🦕","🐙","🦑","🦐","🦀",
            "🐡","🐠","🐟","🐬","🐳","🐋","🦈","🐊","🐅","🐆","🦓","🦍","🦧","🐘","🦛","🦏"
        ),
        "🍎" to listOf(
            "🍏","🍎","🍐","🍊","🍋","🍌","🍉","🍇","🍓","🫐","🍈","🍒","🍑","🥭","🍍","🥥",
            "🥝","🍅","🍆","🥑","🥦","🥬","🥒","🌶️","🫑","🌽","🥕","🧄","🧅","🥔","🍠","🥐",
            "🥯","🍞","🥖","🥨","🧀","🥚","🍳","🧈","🥞","🧇","🥓","🥩","🍗","🍖","🌭","🍔",
            "🍟","🍕","🫓","🥪","🥙","🧆","🌮","🌯","🥗","🥘","🫕","🥫","🍝","🍜","🍲","🍛"
        ),
        "⚽" to listOf(
            "⚽","🏀","🏈","⚾","🥎","🎾","🏐","🏉","🎱","🏓","🏸","🥅","🏒","🏑","🥍","🏏",
            "🥊","🥋","🎽","⛸️","🥌","🎿","🛷","🏂","🏋️","🤼","🤸","⛹️","🤺","🤾","🏌️","🏇",
            "🧘","🏄","🏊","🤽","🚣","🧗","🚴","🚵","🎯","🎮","🎲","🧩","🎳","🎮","🕹️","🎰"
        ),
        "🚗" to listOf(
            "🚗","🚕","🚙","🚌","🚎","🏎️","🚓","🚑","🚒","🚐","🛻","🚚","🚛","🚜","🛵","🏍️",
            "🚲","🛴","🚨","🚔","🚍","🚘","🚖","🚡","🚠","🚟","🚃","🚋","🚞","🚝","🚄","🚅",
            "🚈","🚂","🚆","🚇","🚊","🚉","✈️","🛫","🛬","🛩️","💺","🚀","🛸","🚁","⛵","🚤",
            "🛥️","🛳️","⛴️","🚢","⚓","🚧","⛽","🚦","🚥","🗺️","🗿","🎡","🎢","🎠","⛲","⛱️"
        ),
        "❤️" to listOf(
            "❤️","🧡","💛","💚","💙","💜","🖤","🤍","🤎","💔","❣️","💕","💞","💓","💗","💖",
            "💘","💝","💟","☮️","✝️","☪️","🕉️","☸️","✡️","🔯","🕎","☯️","☦️","🛐","⭐","🌟",
            "✨","⚡","🔥","💥","☄️","🌈","☀️","🌤️","⛅","🌦️","🌧️","⛈️","🌩️","🌨️","❄️","☃️"
        )
    )

    fun show(activity: Activity, onPicked: (String) -> Unit) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_emoji_picker, null, false)
        val tabsRow = view.findViewById<android.widget.LinearLayout>(R.id.emojiCategoryTabs)
        val grid = view.findViewById<RecyclerView>(R.id.emojiGrid)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Выберите эмодзи")
            .setView(view)
            .setNegativeButton("Отмена", null)
            .create()

        val gridAdapter = EmojiGridAdapter { emoji ->
            onPicked(emoji)
            dialog.dismiss()
        }
        grid.layoutManager = GridLayoutManager(activity, 8)
        grid.adapter = gridAdapter

        fun selectCategory(index: Int) {
            gridAdapter.submit(categories[index].second)
            for (i in 0 until tabsRow.childCount) {
                tabsRow.getChildAt(i).isSelected = (i == index)
                tabsRow.getChildAt(i).setBackgroundResource(
                    if (i == index) R.drawable.btn_blurple else R.drawable.context_menu_item_bg
                )
            }
        }

        categories.forEachIndexed { index, (icon, _) ->
            val tab = LayoutInflater.from(activity).inflate(R.layout.item_emoji_category_tab, tabsRow, false)
            tab.findViewById<android.widget.TextView>(R.id.tvCategoryEmoji).text = icon
            tab.setOnClickListener { selectCategory(index) }
            tabsRow.addView(tab)
        }
        selectCategory(0)

        dialog.show()
    }

    /** Сетка эмодзи одной категории — простой RecyclerView.Adapter. */
    private class EmojiGridAdapter(
        private val onClick: (String) -> Unit
    ) : RecyclerView.Adapter<EmojiGridAdapter.VH>() {

        private val items = ArrayList<String>()

        fun submit(list: List<String>) {
            items.clear(); items.addAll(list); notifyDataSetChanged()
        }

        class VH(val tv: android.widget.TextView) : RecyclerView.ViewHolder(tv)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_emoji_grid, parent, false) as android.widget.TextView
            return VH(view)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val emoji = items[position]
            holder.tv.text = emoji
            holder.tv.setOnClickListener { onClick(emoji) }
        }
    }
}
