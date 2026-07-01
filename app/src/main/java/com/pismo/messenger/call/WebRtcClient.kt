package com.pismo.messenger.call

import android.content.Context
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

/**
 * Обёртка над WebRTC PeerConnection. Совместима с ПК-клиентом: сигнализация
 * идёт через колонки call_sessions.caller_sdp / callee_sdp, а ICE-кандидаты
 * вкладываются прямо в SDP (non-trickle — ждём завершения сбора ICE).
 */
class WebRtcClient(
    private val context: Context,
    private val eglBase: EglBase,
    private val onRemoteVideo: (VideoTrack) -> Unit,
    private val onConnected: () -> Unit
) {
    // Ждём завершения сбора ICE, затем отдаём полный SDP (non-trickle) —
    // так же, как это делает ПК-клиент.
    private var sdpReady: ((String) -> Unit)? = null
    private val factory: PeerConnectionFactory
    private var pc: PeerConnection? = null

    private var audioTrack: AudioTrack? = null
    private var videoTrack: VideoTrack? = null
    private var videoCapturer: VideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var surfaceHelper: SurfaceTextureHelper? = null

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context)
                .createInitializationOptions()
        )
        val encoder = DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
        val decoder = DefaultVideoDecoderFactory(eglBase.eglBaseContext)
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoder)
            .setVideoDecoderFactory(decoder)
            .createPeerConnectionFactory()
        createPeerConnection()
    }

    private fun createPeerConnection() {
        val iceServers = listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()
        )
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        pc = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(c: IceCandidate) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
                if (state == PeerConnection.IceConnectionState.CONNECTED ||
                    state == PeerConnection.IceConnectionState.COMPLETED
                ) onConnected()
            }
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out org.webrtc.MediaStream>) {
                (receiver.track() as? VideoTrack)?.let { onRemoteVideo(it) }
            }
            override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
            override fun onIceConnectionReceivingChange(p0: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) emitLocalSdp()
            }
            override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
            override fun onAddStream(p0: org.webrtc.MediaStream?) {}
            override fun onRemoveStream(p0: org.webrtc.MediaStream?) {}
            override fun onDataChannel(p0: org.webrtc.DataChannel?) {}
            override fun onRenegotiationNeeded() {}
        })
    }

    /** Создаёт локальные треки (микрофон, при необходимости камеру). */
    fun startLocalMedia(withVideo: Boolean, localRenderer: SurfaceViewRenderer?) {
        val audioSource = factory.createAudioSource(MediaConstraints())
        audioTrack = factory.createAudioTrack("audio0", audioSource).also { it.setEnabled(true) }
        pc?.addTrack(audioTrack, listOf("stream0"))

        if (withVideo) {
            val capturer = createCameraCapturer() ?: return
            videoCapturer = capturer
            surfaceHelper = SurfaceTextureHelper.create("CaptureThread", eglBase.eglBaseContext)
            videoSource = factory.createVideoSource(capturer.isScreencast)
            capturer.initialize(surfaceHelper, context, videoSource!!.capturerObserver)
            capturer.startCapture(1280, 720, 30)
            videoTrack = factory.createVideoTrack("video0", videoSource).also { it.setEnabled(true) }
            localRenderer?.let { videoTrack?.addSink(it) }
            pc?.addTrack(videoTrack, listOf("stream0"))
        }
    }

    private fun createCameraCapturer(): VideoCapturer? {
        val enumerator = Camera2Enumerator(context)
        // сначала фронтальная
        enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) }?.let {
            return enumerator.createCapturer(it, null)
        }
        return enumerator.deviceNames.firstOrNull()?.let { enumerator.createCapturer(it, null) }
    }

    /**
     * Создаёт offer, устанавливает local description и отдаёт ПОЛНЫЙ SDP
     * (с уже собранными ICE-кандидатами) через onFullSdp — так же, как ПК.
     */
    fun createOffer(onFullSdp: (String) -> Unit) {
        sdpReady = onFullSdp
        pc?.createOffer(setLocalObserver(), mediaConstraints())
        armGatheringTimeout()
    }

    fun createAnswer(onFullSdp: (String) -> Unit) {
        sdpReady = onFullSdp
        pc?.createAnswer(setLocalObserver(), mediaConstraints())
        armGatheringTimeout()
    }

    /** Вызывается когда сбор ICE завершён — отдаём финальный SDP один раз. */
    private fun emitLocalSdp() {
        val cb = sdpReady ?: return
        val sdp = pc?.localDescription?.description ?: return
        sdpReady = null
        cb(sdp)
    }

    /** Фолбэк: если gathering «завис», отдаём то, что успели собрать (через 5с). */
    private fun armGatheringTimeout() {
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            emitLocalSdp()
        }, 5000)
    }

    fun setRemoteDescription(type: SessionDescription.Type, sdp: String) {
        pc?.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onSetSuccess() {}
            override fun onCreateFailure(p0: String?) {}
            override fun onSetFailure(p0: String?) {}
        }, SessionDescription(type, sdp))
    }

    fun setMicEnabled(enabled: Boolean) {
        audioTrack?.setEnabled(enabled)
    }

    fun setVideoEnabled(enabled: Boolean) {
        videoTrack?.setEnabled(enabled)
    }

    fun switchCamera() {
        (videoCapturer as? CameraVideoCapturer)?.switchCamera(null)
    }

    fun dispose() {
        try { videoCapturer?.stopCapture() } catch (_: Exception) {}
        videoCapturer?.dispose()
        videoSource?.dispose()
        surfaceHelper?.dispose()
        pc?.close()
        pc?.dispose()
        factory.dispose()
    }

    // ── helpers ─────────────────────────────────────────────────
    private fun mediaConstraints() = MediaConstraints().apply {
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
    }

    /** Устанавливает local description; финальный SDP отдаётся по завершению ICE. */
    private fun setLocalObserver() = object : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {
            pc?.setLocalDescription(object : SdpObserver {
                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onSetSuccess() {}
                override fun onCreateFailure(p0: String?) {}
                override fun onSetFailure(p0: String?) {}
            }, desc)
        }
        override fun onSetSuccess() {}
        override fun onCreateFailure(p0: String?) {}
        override fun onSetFailure(p0: String?) {}
    }
}
