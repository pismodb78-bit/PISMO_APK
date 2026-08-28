package com.pismo.messenger.util

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/**
 * Кодек "видео-кружочка" — БИТ-В-БИТ совместим с десктоп-клиентом
 * (PISMO_MESSENDGER/PISMO/VideoCircleCodec.cs). Обычный MP4 здесь не подходит:
 * десктоп ожидает именно этот самодельный контейнер (JPEG-кадры + WAV-звук),
 * поэтому "видео-кружки" с телефона не открывались на ПК, пока запись шла
 * через CameraX MediaRecorder в MP4.
 *
 * Формат (little-endian, как .NET BinaryWriter/BinaryReader):
 *   8 байт  — magic "PSMOVID1" (ASCII)
 *   4 байта — Int32 длина блока аудио (WAV) в байтах
 *   4 байта — Int32 количество кадров
 *   4 байта — Int32 FPS (кадров в секунду)
 *   ...     — блок аудио (WAV, может быть нулевой длины)
 *   для каждого кадра:
 *     4 байта — Int32 длина JPEG
 *     ...     — JPEG-данные
 */
object PsmoVideoCodec {
    private val MAGIC = "PSMOVID1".toByteArray(Charsets.US_ASCII)

    data class DecodedVideo(
        val frames: List<Bitmap>,
        val audioWav: ByteArray,
        val fps: Int
    )

    /** Упаковывает JPEG-кадры (уже закодированные, quality~70) и WAV-аудио в один блоб. */
    fun encode(jpegFrames: List<ByteArray>, audioWav: ByteArray?, fps: Int): ByteArray {
        val audio = audioWav ?: ByteArray(0)
        val out = ByteArrayOutputStream()
        out.write(MAGIC)
        writeIntLE(out, audio.size)
        writeIntLE(out, jpegFrames.size)
        writeIntLE(out, fps)
        out.write(audio)
        for (jpeg in jpegFrames) {
            writeIntLE(out, jpeg.size)
            out.write(jpeg)
        }
        return out.toByteArray()
    }

    /** Распаковывает блоб в кадры (Bitmap) + WAV-аудио + fps. */
    fun decode(data: ByteArray): DecodedVideo {
        var pos = 0
        fun readIntLE(): Int {
            val v = (data[pos].toInt() and 0xff) or
                    ((data[pos + 1].toInt() and 0xff) shl 8) or
                    ((data[pos + 2].toInt() and 0xff) shl 16) or
                    ((data[pos + 3].toInt() and 0xff) shl 24)
            pos += 4
            return v
        }

        val magic = data.copyOfRange(0, 8)
        pos = 8
        if (!magic.contentEquals(MAGIC)) throw IllegalArgumentException("Неизвестный формат видео-кружочка.")

        val audioLen = readIntLE()
        val frameCount = readIntLE()
        val fps = readIntLE()

        val audioWav = if (audioLen > 0) data.copyOfRange(pos, pos + audioLen) else ByteArray(0)
        pos += audioLen

        val frames = ArrayList<Bitmap>(frameCount)
        repeat(frameCount) {
            val len = readIntLE()
            val jpeg = data.copyOfRange(pos, pos + len)
            pos += len
            val bmp = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            if (bmp != null) frames.add(bmp)
        }

        return DecodedVideo(frames, audioWav, if (fps > 0) fps else 10)
    }

    /** true если байты начинаются с magic "PSMOVID1" — быстрая проверка формата без полного decode. */
    fun isPsmoVideo(data: ByteArray): Boolean {
        if (data.size < 8) return false
        for (i in MAGIC.indices) if (data[i] != MAGIC[i]) return false
        return true
    }

    data class Thumbnail(val firstFrame: Bitmap?, val frameCount: Int, val fps: Int) {
        val durationSeconds: Int get() = if (fps > 0) frameCount / fps else 0
    }

    /**
     * Быстрое превью для списка сообщений: читает заголовок и декодирует ТОЛЬКО
     * первый JPEG-кадр (не все кадры кружка), чтобы не тратить время/память на
     * каждую отрисовку пузыря в RecyclerView. Полный decode() вызывается только
     * при реальном воспроизведении (по тапу).
     */
    fun peekThumbnail(data: ByteArray): Thumbnail {
        var pos = 0
        fun readIntLE(): Int {
            val v = (data[pos].toInt() and 0xff) or
                    ((data[pos + 1].toInt() and 0xff) shl 8) or
                    ((data[pos + 2].toInt() and 0xff) shl 16) or
                    ((data[pos + 3].toInt() and 0xff) shl 24)
            pos += 4
            return v
        }
        if (!isPsmoVideo(data)) return Thumbnail(null, 0, 10)
        pos = 8
        val audioLen = readIntLE()
        val frameCount = readIntLE()
        val fps = readIntLE()
        pos += audioLen
        var firstFrame: Bitmap? = null
        if (frameCount > 0 && pos + 4 <= data.size) {
            val len = readIntLE()
            if (len > 0 && pos + len <= data.size) {
                firstFrame = android.graphics.BitmapFactory.decodeByteArray(data, pos, len)
            }
        }
        return Thumbnail(firstFrame, frameCount, if (fps > 0) fps else 10)
    }

    private fun writeIntLE(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xff)
        out.write((v shr 8) and 0xff)
        out.write((v shr 16) and 0xff)
        out.write((v shr 24) and 0xff)
    }
}

