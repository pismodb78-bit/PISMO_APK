package com.pismo.messenger.util

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/**
 * Простой pinch-to-zoom (масштабирование двумя пальцами) для ЛЮБОГО View —
 * пользователь прямо попросил "увеличить и уменьшить фотки на предосмотре а
 * так же и видео. Двумя пальцами жест". РАНЬШЕ полноэкранный просмотр фото
 * был статичным ImageView без какого-либо масштабирования; видео тоже
 * открывалось без zoom вовсе.
 *
 * Реализация — через scaleX/scaleY самого View (не матрицу Bitmap), поэтому
 * одинаково работает и для ImageView (фото), и для PlayerView (видео):
 * достаточно один раз вызвать PinchZoom.attach(view) на контейнере,
 * который нужно масштабировать. Ограничено диапазоном [1x, 4x], чтобы
 * нельзя было случайно "потерять" картинку за пределами экрана.
 */
object PinchZoom {
    private const val MIN_SCALE = 1f
    private const val MAX_SCALE = 4f

    @SuppressLint("ClickableViewAccessibility")
    fun attach(view: View) {
        val detector = ScaleGestureDetector(view.context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val newScale = (view.scaleX * detector.scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
                view.scaleX = newScale
                view.scaleY = newScale
                return true
            }
        })
        view.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            // Перехватываем жест ТОЛЬКО когда на экране два и более пальца
            // (реальный pinch) — одиночные тапы/свайпы пропускаем дальше
            // (return false), иначе сломались бы встроенные controls
            // видео-плеера (пауза по тапу, перетаскивание прогресс-бара).
            event.pointerCount >= 2
        }
    }
}
