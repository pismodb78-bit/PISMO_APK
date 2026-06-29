package com.pismo.messenger.util

import android.media.MediaRecorder
import java.io.File

/** Простая обёртка над MediaRecorder для записи голосовых (AAC/m4a). */
class MediaRec {
    private var recorder: MediaRecorder? = null
    var outputFile: File? = null
        private set
    var startMs: Long = 0L
        private set

    fun start(dir: File): Boolean {
        return try {
            dir.mkdirs()
            val f = File(dir, "voice_${System.currentTimeMillis()}.m4a")
            @Suppress("DEPRECATION")
            val r = MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(64000)
            r.setAudioSamplingRate(44100)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
            recorder = r
            outputFile = f
            startMs = System.currentTimeMillis()
            true
        } catch (e: Exception) {
            stop(); false
        }
    }

    /** @return длительность в секундах, или -1 при ошибке. */
    fun stop(): Int {
        val dur = if (startMs > 0) ((System.currentTimeMillis() - startMs) / 1000).toInt() else -1
        try { recorder?.stop() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        startMs = 0
        return dur
    }

    fun cancel() {
        stop()
        outputFile?.delete()
        outputFile = null
    }
}
