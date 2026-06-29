package com.pismo.messenger.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.call.WebRtcClient
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityCallBinding
import com.pismo.messenger.util.Avatars
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack

class CallActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_PEER_ID = "peer_id"
        const val EXTRA_PEER_NAME = "peer_name"
        const val EXTRA_VIDEO = "video"
        const val EXTRA_OUTGOING = "outgoing"
    }

    private lateinit var b: ActivityCallBinding

    private var sessionId = -1
    private var peerId = 0
    private var peerName = ""
    private var withVideo = false
    private var outgoing = true

    private val myId get() = Session.effectiveId
    private lateinit var eglBase: EglBase
    private var client: WebRtcClient? = null
    private var signalingJob: Job? = null

    private var remoteReady = false
    private var answeredApplied = false
    private var lastIceId = 0
    private var micOn = true
    private var videoOn = true
    private var ended = false
    private var activeStartMs = 0L

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) setup()
        else { toast("Нет доступа к микрофону/камере"); finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityCallBinding.inflate(layoutInflater)
        setContentView(b.root)

        sessionId = intent.getIntExtra(EXTRA_SESSION_ID, -1)
        peerId = intent.getIntExtra(EXTRA_PEER_ID, 0)
        peerName = intent.getStringExtra(EXTRA_PEER_NAME) ?: "Собеседник"
        withVideo = intent.getBooleanExtra(EXTRA_VIDEO, false)
        outgoing = intent.getBooleanExtra(EXTRA_OUTGOING, true)

        b.tvName.text = peerName
        Avatars.apply(b.tvAvatar, peerName, peerId)

        b.btnHangup.setOnClickListener { hangup() }
        b.btnReject.setOnClickListener { reject() }
        b.btnAccept.setOnClickListener { accept() }
        b.btnMute.setOnClickListener { toggleMic() }
        b.btnToggleVideo.setOnClickListener { toggleVideo() }
        b.btnSwitchCam.setOnClickListener { client?.switchCamera() }

        requestPermissions()
    }

    private fun requestPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (withVideo) perms.add(Manifest.permission.CAMERA)
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) setup() else permLauncher.launch(missing.toTypedArray())
    }

    private fun setup() {
        eglBase = EglBase.create()
        b.remoteView.init(eglBase.eglBaseContext, null)
        b.localView.init(eglBase.eglBaseContext, null)
        b.localView.setMirror(true)
        b.localView.setZOrderMediaOverlay(true)
        if (withVideo) b.localView.visibility = View.VISIBLE

        client = WebRtcClient(
            context = applicationContext,
            eglBase = eglBase,
            onLocalIce = { cand ->
                if (sessionId > 0) lifecycleScope.launch {
                    runCatching { Repository.addIce(sessionId, myId, WebRtcClient.encodeIce(cand)) }
                }
            },
            onRemoteVideo = { track: VideoTrack ->
                runOnUiThread {
                    b.remoteView.visibility = View.VISIBLE
                    track.addSink(b.remoteView)
                }
            },
            onConnected = {
                runOnUiThread { b.tvStatus.text = "На связи" }
                if (activeStartMs == 0L) activeStartMs = System.currentTimeMillis()
            }
        )
        client?.startLocalMedia(withVideo, if (withVideo) b.localView else null)

        if (outgoing) startOutgoing() else showIncoming()
    }

    // ── исходящий ───────────────────────────────────────────────
    private fun startOutgoing() {
        b.activeControls.visibility = View.VISIBLE
        b.tvStatus.text = "Вызов…"
        lifecycleScope.launch {
            try {
                sessionId = Repository.startCall(myId, peerId, -1, withVideo)
                if (sessionId <= 0) { endCall("Не удалось начать звонок"); return@launch }
                client?.createOffer { sdp ->
                    lifecycleScope.launch {
                        runCatching { Repository.setSdp(sessionId, true, sdp.description) }
                    }
                }
                startSignaling(caller = true)
            } catch (e: Exception) {
                endCall("Ошибка: ${e.message}")
            }
        }
    }

    // ── входящий ────────────────────────────────────────────────
    private fun showIncoming() {
        b.incomingControls.visibility = View.VISIBLE
        b.tvStatus.text = "Входящий звонок"
    }

    private fun accept() {
        b.incomingControls.visibility = View.GONE
        b.activeControls.visibility = View.VISIBLE
        b.tvStatus.text = "Соединение…"
        lifecycleScope.launch {
            try {
                Repository.setCallStatus(sessionId, "active")
                val offer = Repository.getSdp(sessionId, true)
                if (offer.isNullOrBlank()) { endCall("Нет данных звонка"); return@launch }
                client?.setRemoteDescription(SessionDescription.Type.OFFER, offer)
                remoteReady = true
                client?.createAnswer { sdp ->
                    lifecycleScope.launch {
                        runCatching { Repository.setSdp(sessionId, false, sdp.description) }
                    }
                }
                startSignaling(caller = false)
            } catch (e: Exception) {
                endCall("Ошибка: ${e.message}")
            }
        }
    }

    private fun reject() {
        lifecycleScope.launch {
            runCatching { Repository.setCallStatus(sessionId, "rejected") }
            runCatching { Repository.sendDirect(myId, peerId, "Пропущенный/Отменённый звонок", encrypt = false) }
            endCall("Звонок отклонён")
        }
    }

    /** Записывает в чат сообщение о завершении звонка (как в десктопе). */
    private suspend fun logCallEnded() {
        if (peerId <= 0) return
        val text = if (activeStartMs > 0L) {
            val sec = ((System.currentTimeMillis() - activeStartMs) / 1000).toInt()
            "Звонок завершён (${sec / 60}м ${sec % 60}с)"
        } else "Пропущенный/Отменённый звонок"
        runCatching { Repository.sendDirect(myId, peerId, text, encrypt = false) }
    }

    // ── общий сигнальный цикл ───────────────────────────────────
    private fun startSignaling(caller: Boolean) {
        signalingJob?.cancel()
        signalingJob = lifecycleScope.launch {
            while (isActive && !ended) {
                val status = Repository.callStatus(sessionId)
                if (status == "rejected" || status == "ended") {
                    endCall(if (status == "rejected") "Звонок отклонён" else "Звонок завершён")
                    break
                }

                // звонящий: получаем answer
                if (caller && !answeredApplied) {
                    val answer = Repository.getSdp(sessionId, false)
                    if (!answer.isNullOrBlank()) {
                        client?.setRemoteDescription(SessionDescription.Type.ANSWER, answer)
                        remoteReady = true
                        answeredApplied = true
                        b.tvStatus.text = "Соединение…"
                    }
                }

                // применяем ICE собеседника (после установки remote description)
                if (remoteReady) {
                    val ice = Repository.getIce(sessionId, myId, lastIceId)
                    for ((id, cand) in ice) {
                        WebRtcClient.decodeIce(cand)?.let { client?.addRemoteIce(it) }
                        lastIceId = id
                    }
                }
                delay(1000)
            }
        }
    }

    // ── управление ──────────────────────────────────────────────
    private fun toggleMic() {
        micOn = !micOn
        client?.setMicEnabled(micOn)
        b.btnMute.alpha = if (micOn) 1f else 0.4f
    }

    private fun toggleVideo() {
        videoOn = !videoOn
        client?.setVideoEnabled(videoOn)
        b.btnToggleVideo.alpha = if (videoOn) 1f else 0.4f
    }

    private fun hangup() {
        lifecycleScope.launch {
            runCatching { Repository.setCallStatus(sessionId, "ended") }
            logCallEnded()
            endCall("Звонок завершён")
        }
    }

    private fun endCall(message: String) {
        if (ended) return
        ended = true
        toast(message)
        cleanup()
        finish()
    }

    private fun cleanup() {
        signalingJob?.cancel()
        try { client?.dispose() } catch (_: Exception) {}
        try { b.remoteView.release() } catch (_: Exception) {}
        try { b.localView.release() } catch (_: Exception) {}
        try { if (::eglBase.isInitialized) eglBase.release() } catch (_: Exception) {}
    }

    override fun onDestroy() {
        if (!ended) {
            // помечаем сессию завершённой при закрытии экрана
            val sid = sessionId
            if (sid > 0) Thread {
                runCatching {
                    com.pismo.messenger.data.Db.open().use { c ->
                        c.prepareStatement("UPDATE call_sessions SET status='ended', ended_at=NOW() WHERE id=? AND status<>'ended'")
                            .use { st -> st.setInt(1, sid); st.executeUpdate() }
                    }
                }
            }.start()
            cleanup()
        }
        super.onDestroy()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
