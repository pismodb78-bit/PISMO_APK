package com.pismo.messenger.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.databinding.ActivityCircleRecordBinding
import com.pismo.messenger.util.PsmoVideoCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

/**
 * Запись короткого «видео-кружочка» фронтальной камерой — в формате
 * PSMOVID1 (JPEG-кадры + WAV-звук), БИТ-В-БИТ совместимом с десктоп-клиентом
 * (см. PsmoVideoCodec.kt / PISMO_MESSENDGER/PISMO/VideoCircleCodec.cs).
 * Обычный MP4 (как раньше через CameraX VideoCapture) десктоп не понимает.
 */
class CircleRecordActivity : AppCompatActivity() {

    companion object {
        const val RESULT_PATH = "path"
        const val RESULT_SECONDS = "seconds"
        private const val MAX_SECONDS = 15
        private const val FPS = 8 // как на десктопе (VideoCircleRecordForm.Fps)
        private const val SQUARE_SIZE = 320
        private const val SAMPLE_RATE = 16000
    }

    private lateinit var b: ActivityCircleRecordBinding
    private var startMs = 0L
    private var outFile: File? = null
    private var timerJob: kotlinx.coroutines.Job? = null
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    @Volatile private var recording = false
    @Volatile private var lastFrameAtMs = 0L
    private val frames = java.util.Collections.synchronizedList(ArrayList<ByteArray>())

    // Аудио — тот же WAV-путь, что и в MediaRec (16kHz mono PCM16), пишем параллельно с кадрами.
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
    private val pcmBuffer = ByteArrayOutputStream()

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants -> if (grants.values.all { it }) startCamera() else finishCancel() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityCircleRecordBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.preview.clipToOutline = true
        b.preview.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setOval(0, 0, v.width, v.height)
        }
        b.btnRecord.setOnClickListener { toggle() }

        val needed = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (needed.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED })
            startCamera()
        else permLauncher.launch(needed)
    }

    private var imageAnalysis: ImageAnalysis? = null

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(b.preview.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExecutor) { proxy -> onFrame(proxy) }
            imageAnalysis = analysis
            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis
                )
            } catch (e: Exception) {
                toast("Камера недоступна: ${e.message}"); finishCancel()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Захватывает кадр в JPEG с нужным FPS (throttling) и приводит к квадрату (как на десктопе). */
    private fun onFrame(proxy: ImageProxy) {
        try {
            if (!recording) return
            val now = System.currentTimeMillis()
            val minIntervalMs = 1000L / FPS
            if (now - lastFrameAtMs < minIntervalMs) return
            lastFrameAtMs = now

            val bitmap = imageProxyToBitmap(proxy) ?: return
            val square = cropToSquareAndRotate(bitmap, proxy.imageInfo.rotationDegrees)
            val jpeg = ByteArrayOutputStream().use { out ->
                square.compress(Bitmap.CompressFormat.JPEG, 70, out)
                out.toByteArray()
            }
            frames.add(jpeg)
        } catch (_: Exception) {
            // пропускаем битый кадр, запись продолжается
        } finally {
            proxy.close()
        }
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
        val planes = image.planes
        if (planes.isEmpty()) return null
        // YUV_420_888 -> NV21 -> JPEG -> Bitmap (простой путь без доп. библиотек).
        val yBuffer = planes[0].buffer
        val uBuffer = planes[1].buffer
        val vBuffer = planes[2].buffer
        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()
        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuffer.get(nv21, 0, ySize)
        vBuffer.get(nv21, ySize, vSize)
        uBuffer.get(nv21, ySize + vSize, uSize)
        val yuvImage = YuvImage(nv21, android.graphics.ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), 90, out)
        val bytes = out.toByteArray()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun cropToSquareAndRotate(src: Bitmap, rotationDegrees: Int): Bitmap {
        val rotated = if (rotationDegrees != 0) {
            val m = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        } else src

        // Фронталка обычно зеркалит превью — отражаем, чтобы совпадало с тем, что видит пользователь.
        val mirrorM = Matrix().apply { postScale(-1f, 1f, rotated.width / 2f, rotated.height / 2f) }
        val mirrored = Bitmap.createBitmap(rotated, 0, 0, rotated.width, rotated.height, mirrorM, true)

        val side = minOf(mirrored.width, mirrored.height)
        val x = (mirrored.width - side) / 2
        val y = (mirrored.height - side) / 2
        val cropped = Bitmap.createBitmap(mirrored, x, y, side, side)
        return Bitmap.createScaledBitmap(cropped, SQUARE_SIZE, SQUARE_SIZE, true)
    }

    private fun toggle() {
        if (recording) stopRecording() else startRecording()
    }

    private fun startRecording() {
        frames.clear()
        pcmBuffer.reset()
        recording = true
        startMs = System.currentTimeMillis()
        lastFrameAtMs = 0L
        b.btnRecord.text = "■"
        startAudioCapture()
        startTimer()
    }

    private fun startAudioCapture() {
        try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) return
            @Suppress("MissingPermission")
            val rec = AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return }
            audioRecord = rec
            rec.startRecording()
            audioThread = Thread {
                val buf = ByteArray(minBuf)
                while (recording) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n > 0) synchronized(pcmBuffer) { pcmBuffer.write(buf, 0, n) }
                }
            }.apply { start() }
        } catch (_: Exception) { /* запись продолжится без звука */ }
    }

    private fun stopAudioCapture() {
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        try { audioThread?.join(1000) } catch (_: Exception) {}
        audioThread = null
    }

    private fun stopRecording() {
        timerJob?.cancel()
        recording = false
        stopAudioCapture()
        finalizeAndReturn()
    }

    private fun finalizeAndReturn() {
        val sec = ((System.currentTimeMillis() - startMs) / 1000).toInt().coerceAtLeast(1)
        lifecycleScope.launch {
            try {
                val framesCopy = synchronized(frames) { ArrayList(frames) }
                if (framesCopy.isEmpty()) { toast("Не удалось записать кадры"); finishCancel(); return@launch }
                val pcm = synchronized(pcmBuffer) { pcmBuffer.toByteArray() }
                val wav = withContext(Dispatchers.IO) { wrapPcmAsWav(pcm) }
                val encoded = withContext(Dispatchers.IO) {
                    PsmoVideoCodec.encode(framesCopy, wav, FPS)
                }
                val file = File(cacheDir, "circle_${System.currentTimeMillis()}.pvid")
                withContext(Dispatchers.IO) { file.writeBytes(encoded) }
                outFile = file
                setResult(RESULT_OK, Intent().apply {
                    putExtra(RESULT_PATH, file.absolutePath)
                    putExtra(RESULT_SECONDS, sec)
                })
                finish()
            } catch (e: Exception) {
                toast("Ошибка обработки видео: ${e.message}")
                finishCancel()
            }
        }
    }

    /** Оборачивает сырой PCM16 mono 16kHz в стандартный WAV — как WaveFileWriter на десктопе. */
    private fun wrapPcmAsWav(pcm: ByteArray): ByteArray {
        val byteRate = SAMPLE_RATE * 1 * 16 / 8
        val blockAlign = 1 * 16 / 8
        val dataLen = pcm.size
        val totalDataLen = dataLen + 36
        val out = ByteArrayOutputStream()
        fun writeIntLE(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff); out.write((v shr 16) and 0xff); out.write((v shr 24) and 0xff) }
        fun writeShortLE(v: Int) { out.write(v and 0xff); out.write((v shr 8) and 0xff) }
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeIntLE(totalDataLen)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeIntLE(16)
        writeShortLE(1)
        writeShortLE(1)
        writeIntLE(SAMPLE_RATE)
        writeIntLE(byteRate)
        writeShortLE(blockAlign)
        writeShortLE(16)
        out.write("data".toByteArray(Charsets.US_ASCII))
        writeIntLE(dataLen)
        out.write(pcm)
        return out.toByteArray()
    }

    private fun startTimer() {
        timerJob = lifecycleScope.launch {
            while (isActive && recording) {
                val sec = ((System.currentTimeMillis() - startMs) / 1000).toInt()
                b.tvTimer.text = "0:${"%02d".format(sec)}"
                if (sec >= MAX_SECONDS) { stopRecording(); break }
                delay(300)
            }
        }
    }

    private fun finishCancel() { setResult(RESULT_CANCELED); finish() }

    override fun onDestroy() {
        recording = false
        stopAudioCapture()
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
