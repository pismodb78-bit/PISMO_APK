package com.pismo.messenger.util

import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.widget.TextView

/** Цвета аватаров в Discord-стиле. */
object Avatars {
    private val palette = intArrayOf(
        0xFF5865F2.toInt(), 0xFF43B581.toInt(), 0xFFFAA61A.toInt(),
        0xFFF04747.toInt(), 0xFF9B59B6.toInt(), 0xFF3498DB.toInt(),
        0xFF1ABC9C.toInt(), 0xFFE91E63.toInt()
    )

    fun colorFor(seed: Int): Int = palette[Math.floorMod(seed, palette.size)]

    fun letterFor(name: String): String =
        name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    /** Применяет букву и цвет к TextView-аватарке. */
    fun apply(view: TextView, name: String, seed: Int) {
        view.text = letterFor(name)
        val bg = view.background?.mutate()
        if (bg is GradientDrawable) {
            bg.setColor(colorFor(seed))
        } else {
            bg?.setColorFilter(colorFor(seed), PorterDuff.Mode.SRC_IN)
        }
    }
}
