package com.pismo.messenger.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Outline
import android.os.Bundle
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.databinding.ActivityCircleRecordBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Запись короткого «видео-кружочка» фронтальной камерой (CameraX).
 * Возвращает путь к mp4 и длительность в секундах.
 */
class CircleRecordActivity : AppCompatActivity() {

    companion object {
        const val RESULT_PATH = "path"
        const val RESULT_SECONDS = "seconds"
        private const val MAX_SECONDS = 15
    }

    private lateinit var b: ActivityCircleRecordBinding
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var startMs = 0L
    private var outFile: File? = null
    private var timerJob: kotlinx.coroutines.Job? = null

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

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(b.preview.surfaceProvider)
            }
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HD))
                .build()
            videoCapture = VideoCapture.withOutput(recorder)
            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, videoCapture
                )
            } catch (e: Exception) {
                toast("Камера недоступна: ${e.message}"); finishCancel()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggle() {
        if (recording != null) stopRecording() else startRecording()
    }

    private fun startRecording() {
        val vc = videoCapture ?: return
        val file = File(cacheDir, "circle_${System.currentTimeMillis()}.mp4")
        outFile = file
        val options = FileOutputOptions.Builder(file).build()
        val pending = vc.output.prepareRecording(this, options)
        val withAudio =
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
            ) pending.withAudioEnabled() else pending
        recording = withAudio.start(ContextCompat.getMainExecutor(this)) { event ->
            if (event is VideoRecordEvent.Finalize) onFinalized(event)
        }
        startMs = System.currentTimeMillis()
        b.btnRecord.text = "■"
        startTimer()
    }

    private fun stopRecording() {
        timerJob?.cancel()
        recording?.stop()
        recording = null
    }

    private fun onFinalized(event: VideoRecordEvent.Finalize) {
        val sec = ((System.currentTimeMillis() - startMs) / 1000).toInt().coerceAtLeast(1)
        if (event.hasError() || outFile == null) { finishCancel(); return }
        setResult(RESULT_OK, Intent().apply {
            putExtra(RESULT_PATH, outFile!!.absolutePath)
            putExtra(RESULT_SECONDS, sec)
        })
        finish()
    }

    private fun startTimer() {
        timerJob = lifecycleScope.launch {
            while (isActive && recording != null) {
                val sec = ((System.currentTimeMillis() - startMs) / 1000).toInt()
                b.tvTimer.text = "0:${"%02d".format(sec)}"
                if (sec >= MAX_SECONDS) { stopRecording(); break }
                delay(300)
            }
        }
    }

    private fun finishCancel() { setResult(RESULT_CANCELED); finish() }

    override fun onDestroy() {
        recording?.stop()
        super.onDestroy()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
