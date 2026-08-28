package com.pismo.messenger.util

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * Запись голосовых сообщений в формате WAV (PCM 16-бит, 16kHz, моно) —
 * ДОЛЖЕН совпадать с десктоп-клиентом (MainForm.cs: `new WaveFormat(16000, 1)`
 * + NAudio WaveFileWriter), иначе голосовые, записанные на телефоне, не
 * воспроизводятся на ПК (там читают WAV-заголовок через WaveFileReader) —
 * именно это происходило, пока запись шла через MediaRecorder в AAC/M4A.
 */
class MediaRec {
    companion object {
        private const val SAMPLE_RATE = 16000
        private const val CHANNELS = 1
        private const val BITS_PER_SAMPLE = 16
    }

    private var recordThread: Thread? = null
    @Volatile private var recording = false
    private var audioRecord: AudioRecord? = null

    var outputFile: File? = null
        private set
    var startMs: Long = 0L
        private set

    /** Запускает запись в файл voice_<timestamp>.wav внутри dir. */
    fun start(dir: File): Boolean {
        return try {
            dir.mkdirs()
            val f = File(dir, "voice_${System.currentTimeMillis()}.wav")
            val minBufSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufSize <= 0) return false

            @Suppress("MissingPermission")
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufSize * 2
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return false
            }

            audioRecord = rec
            outputFile = f
            recording = true
            startMs = System.currentTimeMillis()

            rec.startRecording()
            recordThread = Thread {
                val pcm = ByteArrayOutputStream()
                val buf = ByteArray(minBufSize)
                while (recording) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) pcm.write(buf, 0, n)
                }
                writeWavFile(f, pcm.toByteArray())
            }.apply { start() }
            true
        } catch (e: Exception) {
            stop(); false
        }
    }

    /** @return длительность в секундах, или -1 при ошибке. */
    fun stop(): Int {
        val dur = if (startMs > 0) ((System.currentTimeMillis() - startMs) / 1000).toInt() else -1
        recording = false
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        // Ждём, пока поток дозапишет WAV-заголовок и данные на диск.
        try { recordThread?.join(2000) } catch (_: Exception) {}
        recordThread = null
        startMs = 0
        return dur
    }

    fun cancel() {
        stop()
        outputFile?.delete()
        outputFile = null
    }

    /** Пишет стандартный WAV (RIFF/PCM) заголовок + PCM-данные — совместим с NAudio WaveFileReader. */
    private fun writeWavFile(file: File, pcmData: ByteArray) {
        try {
            RandomAccessFile(file, "rw").use { raf ->
                val byteRate = SAMPLE_RATE * CHANNELS * BITS_PER_SAMPLE / 8
                val blockAlign = CHANNELS * BITS_PER_SAMPLE / 8
                val dataLen = pcmData.size
                val totalDataLen = dataLen + 36

                raf.setLength(0)
                // RIFF header
                raf.writeBytes("RIFF")
                raf.write(intToLE(totalDataLen))
                raf.writeBytes("WAVE")
                // fmt chunk
                raf.writeBytes("fmt ")
                raf.write(intToLE(16)) // chunk size
                raf.write(shortToLE(1)) // PCM format
                raf.write(shortToLE(CHANNELS))
                raf.write(intToLE(SAMPLE_RATE))
                raf.write(intToLE(byteRate))
                raf.write(shortToLE(blockAlign))
                raf.write(shortToLE(BITS_PER_SAMPLE))
                // data chunk
                raf.writeBytes("data")
                raf.write(intToLE(dataLen))
                raf.write(pcmData)
            }
        } catch (_: Exception) { /* запись не удалась — файл останется недописанным/пустым */ }
    }

    private fun intToLE(v: Int): ByteArray = byteArrayOf(
        (v and 0xff).toByte(), ((v shr 8) and 0xff).toByte(),
        ((v shr 16) and 0xff).toByte(), ((v shr 24) and 0xff).toByte()
    )

    private fun shortToLE(v: Int): ByteArray = byteArrayOf(
        (v and 0xff).toByte(), ((v shr 8) and 0xff).toByte()
    )
}
