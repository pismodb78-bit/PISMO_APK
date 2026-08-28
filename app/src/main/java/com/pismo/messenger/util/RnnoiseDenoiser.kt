package com.pismo.messenger.util

import io.livekit.android.audio.AudioProcessorInterface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Шумодав микрофона на базе RNNoise — Android-аналог десктопного тракта
 * (см. ANDROID_AUDIT.md, раздел 2 "Обработка звука"): десктоп прогоняет
 * микрофон через RNNoise (нейросеть) ПЕРЕД отправкой в LiveKit, WASM-версия
 * той же модели работает в вебе. РАНЬШЕ на Android микрофон шёл в LiveKit
 * ВООБЩЕ без какой-либо нейросетевой обработки — только то, что даёт
 * штатный WebRTC (простой спектральный NoiseSuppressor, сильно уступающий
 * RNNoise по качеству, особенно на постоянном фоновом шуме типа вентилятора
 * или улицы).
 *
 * Подключается через официальный расширяемый API LiveKit Android SDK —
 * `AudioProcessorInterface` (см. LiveKitOverrides.audioOptions.audioProcessorOptions
 * в CallActivity.setup()) — тот же интерфейс, которым сам LiveKit предлагает
 * подключать сторонние шумодавы (например, платный Krisp). RNNoise идёт
 * сюда как открытая (BSD) альтернатива с тем же алгоритмом, что и десктоп.
 *
 * Формат кадра, который реально приходит от WebRTC в processAudio(): 16-бит
 * PCM, interleaved по "полосам" (numBands) — buffer состоит из numBands
 * идущих подряд блоков по numFrames int16-сэмплов каждый. При 48кГц (это
 * ровно та частота, на которой LiveKit кодирует Opus) современный AEC3 в
 * WebRTC не требует разбиения на полосы, поэтому на практике здесь почти
 * всегда numBands=1, numFrames=480 (10мс @ 48000 Гц) — это СОВПАДАЕТ с тем,
 * что описано в справочнике для десктопа ("кадр 480 сэмплов (10 мс) @ 48к
 * моно"). Если условия вдруг другие (другая частота/размер кадра) —
 * обрабатывать не пытаемся и пропускаем кадр как есть (bypass), чтобы не
 * уронить звонок вместо того, чтобы просто не почистить конкретный кадр.
 */
class RnnoiseDenoiser : AudioProcessorInterface {

    private var handle: Long = 0L
    private var enabled = true
    // Переиспользуемый float-буфер под один кадр — NDK-обёртка ожидает РОВНО
    // nativeFrameSize() float'ов за раз; аллокация на каждый вызов (100 раз в
    // секунду на весь звонок) создавала бы заметное давление на GC.
    private var frameBuf: FloatArray = FloatArray(0)

    companion object {
        init {
            // Библиотека собирается из app/src/main/cpp/CMakeLists.txt —
            // см. также app/build.gradle.kts (externalNativeBuild).
            System.loadLibrary("pismo_rnnoise")
        }
    }

    override fun getName(): String = "PISMO-RNNoise"

    override fun isEnabled(): Boolean = enabled

    fun setEnabled(value: Boolean) {
        enabled = value
    }

    override fun initializeAudioProcessing(sampleRateHz: Int, numChannels: Int) {
        release()
        handle = nativeCreate()
        val fs = nativeFrameSize()
        frameBuf = FloatArray(fs)
        // Мы ОСОЗНАННО не проверяем sampleRateHz==48000 здесь и не бросаем
        // исключение — LiveKit сам вызовет resetAudioProcessing(), если
        // частота изменится на лету (например, устройство переключилось на
        // Bluetooth-гарнитуру с другой частотой дискретизации); реальная
        // защита от несовпадения размера кадра — в processAudio() ниже.
    }

    override fun resetAudioProcessing(newRate: Int) {
        // Модель RNNoise самодостаточна и не хранит внутри частоту дискретизации
        // как параметр — достаточно просто продолжать со старым handle;
        // world-facing frame size (480 сэмплов) не меняется от newRate.
    }

    override fun processAudio(numBands: Int, numFrames: Int, buffer: ByteBuffer) {
        val h = handle
        if (h == 0L || !enabled) return
        val fs = frameBuf.size
        if (fs == 0 || numFrames != fs) {
            // Кадр неожиданного размера (не 10мс@48кГц) — не рискуем разъехаться
            // по индексам в нативном буфере, оставляем звук как есть для этого
            // конкретного кадра. Такое может произойти, например, в первые
            // миллисекунды до того, как WebRTC согласует финальный формат.
            return
        }
        buffer.order(ByteOrder.nativeOrder())
        val shortView = buffer.asShortBuffer()

        // buffer устроен как numBands последовательных блоков по numFrames
        // int16-сэмплов — RNNoise применяем к КАЖДОЙ полосе отдельно (когда
        // numBands==1, что в 48кГц-режиме почти всегда так, это просто один
        // проход по всему кадру).
        for (band in 0 until numBands) {
            val offset = band * numFrames
            // RNNoise ожидает float в диапазоне PCM16 ("как short, но float"),
            // НЕ нормализованный [-1..1] — так исторически устроен сам алгоритм
            // (см. комментарий в rnnoise_jni.c).
            for (i in 0 until numFrames) {
                frameBuf[i] = shortView.get(offset + i).toFloat()
            }
            nativeProcessFrame(h, frameBuf)
            for (i in 0 until numFrames) {
                val v = frameBuf[i].toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                shortView.put(offset + i, v.toShort())
            }
        }
    }

    /** Освобождает нативный DenoiseState. Вызывать при завершении звонка
     *  (CallActivity.onDestroy) — иначе на каждый повторный звонок будет
     *  утекать нативная память (небольшая, но звонков за день может быть много). */
    fun release() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeProcessFrame(handle: Long, buffer: FloatArray): Float
    private external fun nativeFrameSize(): Int
}
