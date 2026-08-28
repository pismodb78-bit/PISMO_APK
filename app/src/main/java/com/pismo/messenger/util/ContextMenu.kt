package com.pismo.messenger.util

import android.content.Context
import android.graphics.Point
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import com.pismo.messenger.R

/**
 * Компактное всплывающее меню в стиле Windows (правая кнопка мыши на
 * рабочем столе, см. присланный пользователем скриншот) — маленькая
 * тёмная скруглённая панель, которая появляется РЯДОМ С МЕСТОМ НАЖАТИЯ, а
 * не диалоговое окно на весь экран по центру.
 *
 * РАНЬШЕ абсолютно ВСЕ контекстные действия в приложении (long-press на
 * сообщении, "⋮" в шапке чата/сервера, меню диалога, любой список выбора
 * действия) открывались через AlertDialog.Builder(...).setItems(...) —
 * системный компонент Android, который рисует полноэкранное затемнение и
 * центрированную карточку. Пользователь прямо указал: "выбор ЛЮБОГО окна
 * не открывает ещё одно окно с выбором на весь экран просто когда ты что
 * то хочешь сделать оно показывает окно как к примеру windows на рабочем
 * столе ПКМ-ом с красивым дизайном" + "задний фон такой же как и у нас в
 * дизайне" — то есть маленькое меню у точки нажатия, в палитре
 * приложения (bg_dark/bg_input, см. context_menu_bg.xml), без полноэкранного
 * затемнения.
 *
 * ContextMenu.show(...) — универсальная замена AlertDialog.Builder(...)
 * .setItems(...) по всему проекту: тот же список строк + колбэк по индексу,
 * но рисуется как PopupWindow у места нажатия/якорной View.
 */
object ContextMenu {

    /**
     * Показывает меню возле точки последнего касания на [anchor] (если она
     * была запомнена через [rememberTouch], например при long-press), иначе
     * возле самой [anchor] (для обычного клика по кнопке "⋮").
     *
     * @param title необязательный заголовок сверху (например, имя пользователя
     *              в контекстном меню диалога) — рисуется как обычный пункт,
     *              но приглушённым цветом и без возможности нажатия.
     */
    fun show(
        anchor: View,
        items: List<String>,
        title: String? = null,
        onSelect: (Int) -> Unit
    ) {
        val context = anchor.context
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.context_menu_bg)
            elevation = 12f
        }
        val inflater = LayoutInflater.from(context)

        if (!title.isNullOrBlank()) {
            val titleView = TextView(context).apply {
                text = title
                setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_muted))
                textSize = 12f
                setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 4))
            }
            container.addView(titleView)
        }

        val popup = PopupWindow(context).apply {
            isFocusable = true
            isOutsideTouchable = true
            elevation = 12f
        }

        items.forEachIndexed { index, label ->
            val row = inflater.inflate(R.layout.item_context_menu, container, false)
            row.findViewById<TextView>(R.id.tvMenuItemText).text = label
            row.setOnClickListener {
                popup.dismiss()
                onSelect(index)
            }
            container.addView(row)
        }

        container.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        popup.contentView = container
        popup.width = ViewGroup.LayoutParams.WRAP_CONTENT
        popup.height = ViewGroup.LayoutParams.WRAP_CONTENT

        val touch = lastTouch(anchor)
        val screen = screenSize(context)
        val menuW = container.measuredWidth
        val menuH = container.measuredHeight

        if (touch != null) {
            // Точка последнего касания в координатах ЭКРАНА (не самой View) —
            // как курсор мыши в Windows, меню появляется ИМЕННО там, где
            // пользователь нажал, а не привязано к геометрии всей строки.
            var x = touch.x
            var y = touch.y
            if (x + menuW > screen.x) x = (screen.x - menuW).coerceAtLeast(0)
            if (y + menuH > screen.y) y = (y - menuH).coerceAtLeast(0)
            popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        } else {
            // Нет запомненной точки касания (обычный клик по кнопке "⋮" и
            // т.п.) — показываем сразу под/над этой кнопкой, прижав к
            // правому краю экрана, как выпадающее меню в Windows под курсором.
            popup.showAsDropDown(anchor, 0, 0, Gravity.END)
        }
    }

    /** Запоминает координаты касания экрана на этой View — вызывать из
     *  setOnTouchListener перед setOnLongClickListener, чтобы ContextMenu.show
     *  знал, где именно пользователь нажал (см. attachTouchTracking). */
    private fun rememberTouch(view: View, event: MotionEvent) {
        view.setTag(R.id.tag_touch_x, event.rawX.toInt())
        view.setTag(R.id.tag_touch_y, event.rawY.toInt())
    }

    private fun lastTouch(view: View): Point? {
        val x = view.getTag(R.id.tag_touch_x) as? Int ?: return null
        val y = view.getTag(R.id.tag_touch_y) as? Int ?: return null
        return Point(x, y)
    }

    /**
     * Подключает отслеживание точки касания к [view] — вызывать один раз при
     * создании ViewHolder/View, ПЕРЕД тем как на неё же вешать
     * setOnLongClickListener. Не потребляет событие (return false), поэтому
     * не мешает обычному клику/long-press самой View.
     */
    fun attachTouchTracking(view: View) {
        view.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_DOWN) rememberTouch(v, event)
            false
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun screenSize(context: Context): Point {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        val point = Point()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getSize(point)
        return point
    }
}
