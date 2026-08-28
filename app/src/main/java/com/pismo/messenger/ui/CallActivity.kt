package com.pismo.messenger.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.R
import com.pismo.messenger.call.CallForegroundService
import com.pismo.messenger.call.LiveKitSettings
import com.pismo.messenger.data.Prefs
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.ServerRepository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityCallBinding
import com.pismo.messenger.databinding.ItemCallTileBinding
import com.pismo.messenger.util.Avatars
import com.pismo.messenger.util.RnnoiseDenoiser
import io.livekit.android.LiveKit
import io.livekit.android.RoomOptions
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.participant.AudioTrackPublishDefaults
import io.livekit.android.room.participant.LocalParticipant
import io.livekit.android.room.participant.Participant
import io.livekit.android.room.track.LocalScreencastVideoTrack
import io.livekit.android.room.track.LocalVideoTrack
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.VideoTrack
import io.livekit.android.room.track.screencapture.ScreenCaptureParams
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import livekit.org.webrtc.RendererCommon

/**
 * Экран звонка — использует LiveKit SFU, ТОТ ЖЕ сервер, что и десктоп-клиент
 * (PISMO_MESSENDGER/PISMO/CallForm.cs + WebRtcTransport.cs). Комната =
 * call_<sessionId> для звонка 1-к-1/группового или vch_<channelId> для
 * голосового канала сервера — сервер сам берёт на себя сигналинг/ICE/TURN.
 *
 * ══════════════════════════════════════════════════════════════════════
 *  UI — ЕДИНАЯ Discord-style СЕТКА ПЛИТОК (3-я итерация, по фидбеку
 *  пользователя после 2-х предыдущих версий).
 * ══════════════════════════════════════════════════════════════════════
 * Проблемы, найденные пользователем во 2-й версии, и их решения:
 *
 *  1) "Демонстрация экрана транслируется горизонтально, а я получаю
 *      горизонтальное видео, но в интерфейсе вертикально (обрезает)" —
 *     раньше плитка демонстрации экрана занимала половину строки (как
 *     обычная плитка камеры, квадратный слот), и широкое 16:9-видео туда
 *     вписывалось с обрезкой по бокам/сверху. Теперь для плитки
 *     демонстрации экрана строится ОТДЕЛЬНЫЙ широкий ряд НА ВСЮ ШИРИНУ
 *     экрана (см. refreshGrid — screen-плитки не смешиваются с cam-плитками
 *     в одном ряду), плюс явный SCALE_ASPECT_FIT.
 *
 *  2) "Когда я включаю демку и выхожу на рабочий стол — меня не слышно" —
 *     Android 10+ на своём уровне ОС отбирает доступ к микрофону у процесса,
 *     ушедшего в фон, если это не покрыто foreground-сервисом с типом
 *     "microphone". LiveKit поднимает foreground-сервис только с типом
 *     "mediaProjection" (для захвата экрана) — микрофон он не защищает.
 *     Добавлен свой CallForegroundService (тип microphone|camera),
 *     запускается на весь звонок.
 *
 *  3) "Плитки не кликабельны — я должен нажать и она откроется на полный
 *      экран" — теперь клик по плитке открывает fullscreenContainer с тем же
 *      видеотреком (addRenderer можно вызывать на несколько View
 *      одновременно, поэтому маленькая плитка продолжает показывать то же
 *      видео).
 *
 *  4) "Кнопки внизу уходят за экран, плитки за ними, не видно кто где
 *      сидит" — кнопки раньше лежали ПОВЕРХ сетки (layout_gravity=bottom в
 *      FrameLayout). Теперь activity_call.xml — кнопки в обычном потоке
 *      LinearLayout ПОСЛЕ сетки (без оверлея), сетка сама ужимается, отдавая
 *      снизу ровно нужное место; сами кнопки уменьшены и сближены.
 */
class CallActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SESSION_ID = "session_id"
        const val EXTRA_PEER_ID = "peer_id"
        const val EXTRA_PEER_NAME = "peer_name"
        const val EXTRA_VIDEO = "video"
        const val EXTRA_OUTGOING = "outgoing"
        /** Если задано (>0) — это голосовой канал сервера, комната = vch_<id>, без call_sessions. */
        const val EXTRA_VOICE_CHANNEL_ID = "voice_channel_id"
    }

    private lateinit var b: ActivityCallBinding

    private var sessionId = -1
    private var peerId = 0
    private var peerName = ""
    private var withVideo = false
    private var outgoing = true
    private var voiceChannelId = -1

    private val myId get() = Session.effectiveId
    private lateinit var room: Room
    private var statusPollJob: Job? = null
    private var gridRefreshJob: Job? = null

    private var micOn = true
    // Звонок теперь всегда стартует без камеры (см. ChatActivity.startCall) —
    // видео включается уже во время разговора кнопкой 📹 (toggleVideo).
    private var videoOn = false

    // Поле оставлено для совместимости с onDestroy()/release() — RNNoise
    // временно ОТКЛЮЧЕН из активного пути звонка (см. createRoomWithAudioTuning()
    // — подробный комментарий про краш WebRTC на реальном устройстве). Сейчас
    // это поле всегда null, никогда не заполняется — release() на null
    // безопасен (просто ничего не делает).
    private var rnnoise: RnnoiseDenoiser? = null
    private var ended = false
    private var activeStartMs = 0L
    private var localVideoTrack: LocalVideoTrack? = null

    // ── демонстрация экрана ────────────────────────────────────────
    private var screenShareOn = false
    private var localScreenTrack: LocalScreencastVideoTrack? = null

    private val isChannel get() = voiceChannelId > 0

    // ── сетка плиток ────────────────────────────────────────────────
    /** Ключ плитки: "<sid>:cam" для камеры/аватара или "<sid>:screen" для
     *  демонстрации экрана — один участник может иметь ОБЕ одновременно. */
    private val tiles = LinkedHashMap<String, ItemCallTileBinding>()
    /** Какой именно VideoTrack сейчас отрендерен в плитке — чтобы не
     *  переподключать один и тот же рендерер повторно и корректно отвязать
     *  его при исчезновении трека. */
    private val tileAttachedTrack = HashMap<String, VideoTrack?>()
    private var speakingSids: Set<String> = emptySet()

    // ── полноэкранный просмотр одной плитки по клику ────────────────
    private var fullscreenKey: String? = null
    private var fullscreenTrack: VideoTrack? = null

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) setup()
        else { toast("Нет доступа к микрофону/камере"); finish() }
    }

    /** Отдельный лаунчер для запроса CAMERA, когда пользователь включает
     *  видео ПРЯМО ВО ВРЕМЯ голосового звонка (см. toggleVideo) — раньше
     *  разрешение камеры вообще не запрашивалось в этом сценарии (только
     *  если звонок изначально видео), из-за чего setCameraEnabled(true)
     *  тихо проваливался без разрешения. */
    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) enableVideoNow() else {
            videoOn = false
            b.btnToggleVideo.alpha = 0.4f
            toast("Нет доступа к камере")
        }
    }

    /** Системный диалог "разрешить показ экрана" — должен быть зарегистрирован
     *  ДО onCreate (см. документацию LiveKit: registerForActivityResult нельзя
     *  вызывать после STARTED). Результат передаётся в setScreenShareEnabled
     *  как ScreenCaptureParams — сам LiveKit поднимает foreground-сервис с
     *  типом mediaProjection (обязателен на Android 10+, см. AndroidManifest). */
    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            toast("Демонстрация экрана отменена")
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            try {
                room.localParticipant.setScreenShareEnabled(true, ScreenCaptureParams(result.data!!))
                val track = room.localParticipant.getTrackPublication(Track.Source.SCREEN_SHARE)
                    ?.track as? LocalScreencastVideoTrack
                localScreenTrack = track
                screenShareOn = track != null
                runOnUiThread {
                    b.btnScreenShare.alpha = if (screenShareOn) 1f else 0.4f
                    refreshGrid()
                }
            } catch (e: Exception) {
                toast("Не удалось начать демонстрацию экрана: ${e.message}")
            }
        }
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
        voiceChannelId = intent.getIntExtra(EXTRA_VOICE_CHANNEL_ID, -1)
        // Если звонок изначально с видео (например, входящий звонок от
        // собеседника, который уже включил камеру) — состояние кнопки должно
        // сразу соответствовать реальности.
        videoOn = withVideo

        b.btnHangup.setOnClickListener { hangup() }
        b.btnReject.setOnClickListener { reject() }
        b.btnAccept.setOnClickListener { accept() }
        b.btnMute.setOnClickListener { toggleMic() }
        b.btnToggleVideo.setOnClickListener { toggleVideo() }
        // Изначально камера выключена (звонок стартует голосом) — кнопка
        // сразу показывает притушенное состояние, а не "как будто уже включено".
        b.btnToggleVideo.alpha = if (videoOn) 1f else 0.4f
        b.btnSwitchCam.setOnClickListener { switchCamera() }
        b.btnScreenShare.setOnClickListener { toggleScreenShare() }
        b.btnScreenShare.alpha = 0.4f
        b.btnCallSettings.setOnClickListener { showCallSettingsDialog() }
        b.btnCloseFullscreen.setOnClickListener { closeFullscreen() }
        b.fullscreenContainer.setOnClickListener { closeFullscreen() }

        // Защита от бага "захожу в звонок, появляется интерфейс и тут же
        // выходит, а на ПК появляется новый пользователь 0" — раньше Session
        // была только в памяти процесса и обнулялась, если Android выгружал
        // приложение из памяти в фоне; звонок тогда всё равно пытался
        // начаться с myId=0 (см. Prefs.restoreSession() — теперь это
        // основное исправление, а проверка здесь — подстраховка на случай,
        // если Session ОКАЖЕТСЯ пустой по любой другой причине). Без этой
        // проверки LiveKit получал бы identity="0" и создавал бы "лишнего"
        // участника в комнате звонка на стороне десктопа.
        if (myId <= 0) {
            toast("Сессия истекла — войдите заново")
            startActivity(Intent(this, LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            })
            finish()
            return
        }

        requestPermissions()
    }

    private fun requestPermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (withVideo) perms.add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) setup() else permLauncher.launch(missing.toTypedArray())
    }

    /**
     * Создаёт LiveKit Room с настройками аудио, приближенными к десктопному
     * тракту (см. ANDROID_AUDIT.md, раздел 1 "Кодеки"):
     *  dtx=true, red=true, audioBitrate=128000 — те же параметры Opus, что
     *  в справочнике десктопа ("MaxBitrate=128000, DTX=true, RED=true").
     *
     * ⚠️ ВАЖНО — ИСТОРИЯ БАГА С RNNOISE (не повторять без реального
     * тестирования на слабых устройствах!): здесь РАНЬШЕ была попытка
     * подключить нейросетевой шумодав RNNoise как LiveKit
     * `capturePostProcessor` (см. util/RnnoiseDenoiser.kt — класс всё ещё в
     * репозитории, просто не используется) — по аналогии с десктопом, где
     * такой же алгоритм чистит микрофон перед отправкой. На реальном
     * телефоне (Redmi, кодовое имя "topaz" — бюджетный чип) это привело к
     * ГАРАНТИРОВАННОМУ краху всего процесса приложения через 5–360 секунд
     * после начала ЛЮБОГО звонка: пользователь прислал полный crash-лог
     * (tombstone), где видно:
     *   signal 6 (SIGABRT) ... tid ... (AudioRecordJava), процесс com.pismo.messenger
     *   #01–#10 ... liblkjingle_peerconnection_so.so (сам WebRTC)
     *   #17 ... WebRtcAudioRecord.nativeDataIsRecorded — точка, где WebRTC
     *           дёргает внешний capturePostProcessor на каждом кадре звука.
     * Ключевой момент: во ВСЁМ стеке вызовов от abort() до этой точки нет ни
     * одного кадра из нашей библиотеки libpismo_rnnoise.so — падает сам
     * внутренний аудио-конвейер WebRTC, а не код шумодава. Решение: НИКАКОЙ
     * внешний AudioProcessorInterface сюда больше не подключается — только
     * ШТАТНЫЕ параметры WebRTC/LiveKit (LocalAudioTrackOptions), которые не
     * трогают внутренний тайминг захвата звука и поэтому безопасны на любом
     * устройстве.
     *
     * Шумодав + порог голоса (по прямой просьбе пользователя "нужна и шумка,
     * и порог, а так же это всё настраивать"):
     *  1. "Шумка" (подавление ФОНОВОГО шума) — noiseSuppression=true в
     *     LocalAudioTrackOptions это ШТАТНЫЙ WebRTC NoiseSuppressor
     *     (спектральное вычитание шума, тот же алгоритм, что использует
     *     Zoom/Meet/Teams на Android) — включается/выключается через
     *     Prefs.callNoiseSuppression (см. showCallSettingsDialog). РАНЬШЕ
     *     пользователь жаловался "шумка не приглушает, а просто ограничивает
     *     порог звука" — это значит, что раньше в приложении вообще не было
     *     ФОНОВОГО шумоподавления, а был только voice gate (см. ниже),
     *     который просто резал тихий звук целиком, а не "чистил" шум под
     *     голосом. Теперь это ДВЕ РАЗНЫЕ, независимо включаемые вещи.
     *  2. Порог голоса (voice gate) — ОТДЕЛЬНАЯ функция от шумодава: полностью
     *     мьютит микрофон, пока реальная громкость голоса НИЖЕ настраиваемого
     *     порога в дБFS (см. startVoiceGateLoop) — не встроенная возможность
     *     WebRTC, реализована вручную поверх LocalParticipant.audioLevel
     *     (безопасно — просто ЧТЕНИЕ уровня, не подмена аудио-пайплайна).
     */
    private lateinit var audioHandler: io.livekit.android.audio.AudioSwitchHandler

    private fun createRoomWithAudioTuning(): Room {
        val noiseSuppression = Prefs.callNoiseSuppression(this)
        audioHandler = io.livekit.android.audio.AudioSwitchHandler(applicationContext)
        val room = LiveKit.create(
            appContext = applicationContext,
            options = RoomOptions(
                audioTrackCaptureDefaults = io.livekit.android.room.track.LocalAudioTrackOptions(
                    noiseSuppression = noiseSuppression,
                    echoCancellation = true,
                    autoGainControl = noiseSuppression,
                    highPassFilter = noiseSuppression
                ),
                audioTrackPublishDefaults = AudioTrackPublishDefaults(
                    audioBitrate = 128_000,
                    dtx = true,
                    red = true
                )
            ),
            overrides = io.livekit.android.LiveKitOverrides(
                audioOptions = io.livekit.android.AudioOptions(audioHandler = audioHandler)
            )
        )
        return room
    }

    private fun setup() {
        room = createRoomWithAudioTuning()
        startCallForegroundService()

        lifecycleScope.launch {
            room.events.collect { event -> onRoomEvent(event) }
        }

        if (isChannel) {
            // Голосовой канал сервера — постоянная комната (все участники слышат
            // и видят друг друга через LiveKit SFU, как на десктопе), без
            // ringing/accept экрана. Presence (voice_presence) — только для
            // отображения "кто в эфире" в списке каналов на экране сервера.
            b.activeControls.visibility = View.VISIBLE
            b.tvStatus.text = "#$peerName — подключение…"
            lifecycleScope.launch { connectAndPublish(LiveKitSettings.roomForVoiceChannel(voiceChannelId)) }
            startVoicePresenceHeartbeat()
        } else if (outgoing) {
            startOutgoing()
        } else {
            showIncoming()
        }
        startGridRefreshLoop()
    }

    /** См. класс CallForegroundService — держит микрофон/камеру доступными,
     *  пока приложение свёрнуто (например, во время демонстрации экрана
     *  пользователь ушёл на рабочий стол). Останавливается в cleanup(). */
    private fun startCallForegroundService() {
        runCatching {
            val i = Intent(this, CallForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        }
    }

    private fun stopCallForegroundService() {
        runCatching { stopService(Intent(this, CallForegroundService::class.java)) }
    }

    // ── исходящий ───────────────────────────────────────────────
    private fun startOutgoing() {
        b.activeControls.visibility = View.VISIBLE
        b.tvStatus.text = "Вызов $peerName…"
        lifecycleScope.launch {
            try {
                sessionId = Repository.startCall(myId, peerId, -1, withVideo)
                if (sessionId <= 0) { endCall("Не удалось начать звонок"); return@launch }
                connectAndPublish(LiveKitSettings.roomForSession(sessionId))
                startStatusPolling()
            } catch (e: Exception) {
                endCall("Ошибка: ${e.message}")
            }
        }
    }

    // ── входящий ────────────────────────────────────────────────
    private fun showIncoming() {
        b.incomingControls.visibility = View.VISIBLE
        b.tvStatus.text = "Входящий звонок: $peerName"
    }

    private fun accept() {
        b.incomingControls.visibility = View.GONE
        b.activeControls.visibility = View.VISIBLE
        b.tvStatus.text = "Соединение…"
        lifecycleScope.launch {
            try {
                Repository.setCallStatus(sessionId, "active")
                connectAndPublish(LiveKitSettings.roomForSession(sessionId))
                startStatusPolling()
            } catch (e: Exception) {
                endCall("Ошибка: ${e.message}")
            }
        }
    }

    private fun reject() {
        lifecycleScope.launch {
            runCatching { Repository.setCallStatus(sessionId, "rejected") }
            endCall("Звонок отклонён")
        }
    }

    // ── LiveKit подключение ─────────────────────────────────────
    private suspend fun connectAndPublish(roomName: String) {
        try {
            val identity = myId.toString()
            val displayName = Session.effectiveName.ifBlank { identity }
            val token = LiveKitSettings.createToken(roomName, identity, displayName)

            room.connect(LiveKitSettings.URL, token)

            room.localParticipant.setMicrophoneEnabled(true)
            if (withVideo) {
                room.localParticipant.setCameraEnabled(true)
                val track = room.localParticipant.getTrackPublication(Track.Source.CAMERA)
                    ?.track as? LocalVideoTrack
                if (track != null) localVideoTrack = track
            }

            runOnUiThread { b.tvStatus.text = if (isChannel) "#$peerName" else "На связи: $peerName" }
            if (activeStartMs == 0L) activeStartMs = System.currentTimeMillis()
            runOnUiThread { refreshGrid() }
            applyPreferredAudioDevice()
            startVoiceGateLoop()
        } catch (e: Exception) {
            runOnUiThread { endCall("Ошибка подключения: ${e.message}") }
        }
    }

    // ── voice gate (порог голоса) ──────────────────────────────────
    // РАНЬШЕ такой настройки не было вовсе — либо микрофон полностью
    // открыт, либо (по жалобе "шумка не приглушает, а просто ограничивает
    // порог звука") видимо, где-то раньше проверялся порог без реального
    // шумоподавления под ним. Это ОТДЕЛЬНАЯ функция от NoiseSuppression
    // (см. createRoomWithAudioTuning): та "чистит" шум ПОД голосом, эта —
    // просто не пускает совсем тихий фон (шелест, гул) в эфир вообще,
    // мьютя микрофон, пока голос ниже настроенного порога. Обе можно
    // включать/выключать независимо друг от друга (см. showCallSettingsDialog).
    private var voiceGateJob: Job? = null
    private var voiceGateMutedByGate = false

    private fun startVoiceGateLoop() {
        voiceGateJob?.cancel()
        voiceGateJob = lifecycleScope.launch {
            while (isActive && !ended) {
                delay(150) // тот же порядок величины, что и hangover на десктопе (~150мс)
                if (!Prefs.callVoiceGateEnabled(this@CallActivity) || !micOn) {
                    if (voiceGateMutedByGate) {
                        runCatching { room.localParticipant.setMicrophoneEnabled(true) }
                        voiceGateMutedByGate = false
                    }
                    continue
                }
                val thresholdDb = Prefs.callVoiceGateDb(this@CallActivity)
                // LocalParticipant.audioLevel — линейный уровень [0..1] (не дБ).
                // Переводим порог из дБFS в тот же линейный масштаб, чтобы
                // сравнивать одинаковые единицы: level = 10^(db/20).
                val thresholdLevel = Math.pow(10.0, thresholdDb / 20.0).toFloat()
                val level = runCatching { room.localParticipant.audioLevel }.getOrDefault(0f)
                val shouldBeMuted = level < thresholdLevel
                if (shouldBeMuted != voiceGateMutedByGate) {
                    // ВАЖНО: используем ОТДЕЛЬНЫЙ флаг voiceGateMutedByGate, а
                    // НЕ трогаем micOn/toggleMic() — иначе кнопка "🎤" на экране
                    // мигала бы включено/выключено сама по себе, что выглядело
                    // бы как баг, а не как работа порога "за кадром".
                    runCatching { room.localParticipant.setMicrophoneEnabled(!shouldBeMuted) }
                    voiceGateMutedByGate = shouldBeMuted
                }
            }
        }
    }

    private fun stopVoiceGateLoop() {
        voiceGateJob?.cancel(); voiceGateJob = null
        if (voiceGateMutedByGate) {
            // setMicrophoneEnabled — suspend-функция LiveKit SDK 2.18.2 (проверено
            // через javap: возвращает kotlin.coroutines.Continuation-параметр), поэтому
            // её нельзя дёрнуть прямо из обычного private fun — нужен coroutine-контекст,
            // как и в остальных местах файла (toggleMic, startVoiceGateLoop).
            lifecycleScope.launch { runCatching { room.localParticipant.setMicrophoneEnabled(micOn) } }
            voiceGateMutedByGate = false
        }
    }

    /**
     * Экран настроек звонка — раньше не существовал вовсе: пользователь
     * прямо просил "нету ни кнопки выбора как я хочу слушать собеседника и
     * с какого микро мне говорить с подключенного или встроенного". Три
     * независимые настройки:
     *  1. Устройство звука (динамик/наушник/Bluetooth/проводная гарнитура) —
     *     через io.livekit.android.audio.AudioSwitchHandler, тот же
     *     механизм, которым сам LiveKit по умолчанию рулит автоматически;
     *     здесь пользователь может явно ЗАФИКСИРОВАТЬ выбор.
     *  2. Шумоподавление (штатный WebRTC NoiseSuppressor) — требует
     *     переподключения к комнате, т.к. LocalAudioTrackOptions
     *     применяются только при создании трека.
     *  3. Порог голоса (voice gate) — вкл/выкл + ползунок порога в дБFS,
     *     применяется на лету, без переподключения (см. startVoiceGateLoop).
     */
    private fun showCallSettingsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
        }

        // ── устройство звука ──
        val devices = runCatching { audioHandler.availableAudioDevices }.getOrDefault(emptyList())
        val deviceNames = devices.map { deviceLabel(it) }
        val currentDevice = runCatching { audioHandler.selectedAudioDevice }.getOrNull()
        val currentIndex = devices.indexOfFirst { it === currentDevice }.coerceAtLeast(0)

        container.addView(android.widget.TextView(this).apply {
            text = "Устройство звука (динамик/микрофон)"
            setTextColor(resources.getColor(R.color.text_primary, theme))
            textSize = 14f
        })
        val deviceSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@CallActivity, android.R.layout.simple_spinner_dropdown_item, deviceNames
            )
            if (devices.isNotEmpty()) setSelection(currentIndex)
        }
        container.addView(deviceSpinner)

        // ── шумоподавление ──
        val cbNoise = android.widget.CheckBox(this).apply {
            text = "Шумоподавление (чистит фоновый шум под голосом)"
            setTextColor(resources.getColor(R.color.text_primary, theme))
            isChecked = Prefs.callNoiseSuppression(this@CallActivity)
        }
        container.addView(cbNoise)

        // ── порог голоса ──
        val cbGate = android.widget.CheckBox(this).apply {
            text = "Порог голоса (не пускать тихий фон в эфир)"
            setTextColor(resources.getColor(R.color.text_primary, theme))
            isChecked = Prefs.callVoiceGateEnabled(this@CallActivity)
        }
        container.addView(cbGate)

        val gateDb = Prefs.callVoiceGateDb(this)
        val tvGateValue = android.widget.TextView(this).apply {
            text = "Порог: $gateDb дБ"
            setTextColor(resources.getColor(R.color.text_secondary, theme))
            textSize = 12f
        }
        container.addView(tvGateValue)
        // SeekBar 0..60 отображает диапазон -60..0 дБ (0 = порог выключен
        // практически полностью, 60 = -0 дБ, микрофон почти всегда мьютится).
        val gateSeek = android.widget.SeekBar(this).apply {
            max = 60
            progress = (gateDb + 60).coerceIn(0, 60)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                    tvGateValue.text = "Порог: ${progress - 60} дБ"
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
            })
        }
        container.addView(gateSeek)

        val scroll = android.widget.ScrollView(this).apply { addView(container) }

        AlertDialog.Builder(this)
            .setTitle("Настройки звонка")
            .setView(scroll)
            .setPositiveButton("Применить") { _, _ ->
                // Устройство звука — применяется сразу, без переподключения.
                if (devices.isNotEmpty()) {
                    val selected = devices[deviceSpinner.selectedItemPosition]
                    runCatching { audioHandler.selectDevice(selected) }
                }

                // Порог голоса — тоже применяется сразу (startVoiceGateLoop
                // читает Prefs на каждой итерации).
                Prefs.setCallVoiceGateEnabled(this, cbGate.isChecked)
                Prefs.setCallVoiceGateDb(this, gateSeek.progress - 60)

                // Шумоподавление требует переподключения к комнате — сохраняем
                // и предупреждаем, вместо того чтобы тихо ничего не поменять.
                val noiseChanged = cbNoise.isChecked != Prefs.callNoiseSuppression(this)
                Prefs.setCallNoiseSuppression(this, cbNoise.isChecked)
                if (noiseChanged) {
                    toast("Шумоподавление применится при следующем звонке")
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun deviceLabel(device: com.twilio.audioswitch.AudioDevice): String = when (device) {
        is com.twilio.audioswitch.AudioDevice.BluetoothHeadset -> "Bluetooth: ${device.name}"
        is com.twilio.audioswitch.AudioDevice.WiredHeadset -> "Проводная гарнитура"
        is com.twilio.audioswitch.AudioDevice.Earpiece -> "Встроенный (у уха)"
        is com.twilio.audioswitch.AudioDevice.Speakerphone -> "Громкая связь"
        else -> device.name
    }

    /**
     * Применяет предпочтение устройства звука из общих настроек приложения
     * (Prefs.preferredAudioDevice, см. SettingsActivity) СРАЗУ при
     * подключении к звонку — раньше это можно было выбрать ТОЛЬКО во время
     * самого звонка (кнопка ⚙ на экране звонка), заранее подготовиться было
     * нельзя. "Авто" (значение по умолчанию) ничего не делает — LiveKit сам
     * выбирает разумное устройство, как и раньше.
     */
    private fun applyPreferredAudioDevice() {
        val pref = Prefs.preferredAudioDevice(this)
        if (pref == "Авто") return
        runCatching {
            val devices = audioHandler.availableAudioDevices
            val match = devices.firstOrNull { d ->
                when (pref) {
                    "Динамик" -> d is com.twilio.audioswitch.AudioDevice.Speakerphone
                    "Наушник" -> d is com.twilio.audioswitch.AudioDevice.Earpiece
                    "Bluetooth" -> d is com.twilio.audioswitch.AudioDevice.BluetoothHeadset
                    "Проводная гарнитура" -> d is com.twilio.audioswitch.AudioDevice.WiredHeadset
                    else -> false
                }
            }
            if (match != null) audioHandler.selectDevice(match)
        }
    }

    private fun onRoomEvent(event: RoomEvent) {
        when (event) {
            is RoomEvent.ParticipantDisconnected -> {
                // Личный звонок: единственный собеседник ушёл — звонок окончен.
                // Голосовой канал/групповой: остальные продолжают, не завершаем.
                if (!isChannel && sessionId > 0) {
                    runOnUiThread { endCall("Собеседник вышел") }
                } else {
                    refreshGrid()
                }
            }
            is RoomEvent.Disconnected -> {
                if (!ended) runOnUiThread { endCall("Соединение потеряно") }
            }
            is RoomEvent.ParticipantConnected,
            is RoomEvent.TrackSubscribed,
            is RoomEvent.TrackUnsubscribed,
            is RoomEvent.TrackPublished,
            is RoomEvent.TrackUnpublished,
            is RoomEvent.TrackMuted,
            is RoomEvent.TrackUnmuted -> {
                refreshGrid()
            }
            is RoomEvent.ActiveSpeakersChanged -> {
                speakingSids = event.speakers.map { it.sid.value }.toSet()
                refreshGrid()
            }
            else -> {}
        }
    }

    /** Записывает в чат сообщение о завершении звонка (как в десктопе). */
    private suspend fun logCallEnded() {
        if (peerId <= 0 || isChannel) return
        val text = if (activeStartMs > 0L) {
            val sec = ((System.currentTimeMillis() - activeStartMs) / 1000).toInt()
            "Звонок завершён (${sec / 60}м ${sec % 60}с)"
        } else "Пропущенный/Отменённый звонок"
        runCatching { Repository.sendDirect(myId, peerId, text, encrypt = false) }
    }

    /** Heartbeat в voice_presence (раз в 10 сек, TTL 20 сек — как в десктопе),
     *  чтобы список каналов на экране сервера показывал "кто сейчас в эфире". */
    private fun startVoicePresenceHeartbeat() {
        lifecycleScope.launch {
            while (isActive && !ended) {
                runCatching { ServerRepository.voiceHeartbeat(voiceChannelId, myId, streaming = videoOn || screenShareOn) }
                delay(10_000)
            }
        }
    }

    /** Опрос статуса call-сессии — нужен только для корректного закрытия
     *  экрана, если собеседник отклонил/завершил звонок; медиа держит LiveKit. */
    private fun startStatusPolling() {
        if (isChannel) return
        statusPollJob?.cancel()
        statusPollJob = lifecycleScope.launch {
            while (isActive && !ended) {
                val status = Repository.callStatus(sessionId)
                if (status == "rejected" || status == "ended") {
                    endCall(if (status == "rejected") "Звонок отклонён" else "Звонок завершён")
                    break
                }
                delay(1000)
            }
        }
    }

    /** Периодический пересбор сетки — подстраховка на случай, если какое-то
     *  из событий Room не дошло/не поймалось (например гонка между подпиской
     *  и отрисовкой). Работает только с уже загруженным в память состоянием
     *  комнаты LiveKit, сетевых запросов не делает. */
    private fun startGridRefreshLoop() {
        gridRefreshJob?.cancel()
        gridRefreshJob = lifecycleScope.launch {
            while (isActive && !ended) {
                refreshGrid()
                delay(2000)
            }
        }
    }

    // ── управление ──────────────────────────────────────────────
    private fun toggleMic() {
        micOn = !micOn
        lifecycleScope.launch {
            runCatching { room.localParticipant.setMicrophoneEnabled(micOn) }
            runOnUiThread { refreshGrid() }
        }
        b.btnMute.alpha = if (micOn) 1f else 0.4f
    }

    /**
     * Включает/выключает камеру ПРЯМО во время разговора. Раньше видео можно
     * было получить только начав звонок отдельной кнопкой "видеозвонок"
     * (withVideo=true с самого начала) — обычный голосовой звонок никогда не
     * публиковал трек камеры, поэтому localVideoTrack оставался null и
     * "Повернуть камеру" не работало. Теперь звонок всегда стартует голосом,
     * а этот метод сам публикует камеру (setCameraEnabled) в момент первого
     * включения.
     */
    private fun toggleVideo() {
        val turningOn = !videoOn
        if (turningOn && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            // Разрешение CAMERA раньше запрашивалось ТОЛЬКО если звонок
            // изначально видео — обычный голосовой звонок его никогда не
            // просил. Теперь запрашиваем прямо здесь, при первом включении
            // камеры в разговоре; enableVideoNow() продолжит после granted.
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        videoOn = turningOn
        b.btnToggleVideo.alpha = if (videoOn) 1f else 0.4f
        if (videoOn) enableVideoNow() else disableVideoNow()
    }

    private fun enableVideoNow() {
        videoOn = true
        b.btnToggleVideo.alpha = 1f
        lifecycleScope.launch {
            val ok = runCatching { room.localParticipant.setCameraEnabled(true) }.getOrDefault(false)
            if (!ok) {
                videoOn = false
                runOnUiThread { b.btnToggleVideo.alpha = 0.4f; toast("Не удалось включить камеру") }
                return@launch
            }
            localVideoTrack = room.localParticipant.getTrackPublication(Track.Source.CAMERA)
                ?.track as? LocalVideoTrack
            // Разрешение CAMERA теперь есть — перезапускаем foreground-сервис,
            // чтобы он объявил себя с типом camera (иначе система может
            // остановить видеозахват, когда приложение свёрнуто).
            startCallForegroundService()
            runOnUiThread { refreshGrid() }
        }
    }

    private fun disableVideoNow() {
        lifecycleScope.launch {
            runCatching { room.localParticipant.setCameraEnabled(false) }
            runOnUiThread { refreshGrid() }
        }
    }

    private fun switchCamera() {
        val track = localVideoTrack ?: run { toast("Камера не активна"); return }
        lifecycleScope.launch {
            runCatching { track.switchCamera() }
                .onFailure { toast("Не удалось переключить камеру: ${it.message}") }
        }
    }

    /**
     * Демонстрация экрана — публикует ещё один видеотрек Track.Source.
     * SCREEN_SHARE через MediaProjection (см. screenCaptureLauncher).
     * Показывается ОТДЕЛЬНОЙ широкой плиткой (см. refreshGrid) рядом с
     * плиткой камеры/аватара того же участника — видно одновременно и лицо
     * человека, и то, что он показывает.
     */
    private fun toggleScreenShare() {
        if (screenShareOn) {
            lifecycleScope.launch {
                runCatching { room.localParticipant.setScreenShareEnabled(false) }
                localScreenTrack = null
                screenShareOn = false
                runOnUiThread {
                    b.btnScreenShare.alpha = 0.4f
                    refreshGrid()
                }
            }
            return
        }
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun hangup() {
        lifecycleScope.launch {
            if (!isChannel) runCatching { Repository.setCallStatus(sessionId, "ended") }
            endCall("Звонок завершён")
        }
    }

    /**
     * Единая точка завершения звонка — вызывается и когда трубку кладу я
     * (hangup), и когда звонок отклонён (reject), и когда статус "ended"/
     * "rejected" пришёл ОТ СОБЕСЕДНИКА через опрос call_sessions
     * (startStatusPolling). Лог в чат идёт всегда, один раз, отсюда.
     */
    private fun endCall(message: String) {
        if (ended) return
        ended = true
        toast(message)
        if (!isChannel) lifecycleScope.launch { logCallEnded() }
        cleanup()
        finish()
    }

    private fun cleanup() {
        statusPollJob?.cancel()
        gridRefreshJob?.cancel()
        voiceGateJob?.cancel()
        if (isChannel) {
            val cid = voiceChannelId
            val uid = myId
            lifecycleScope.launch { runCatching { ServerRepository.voiceLeave(cid, uid) } }
        }
        closeFullscreen()
        for ((key, vb) in tiles) {
            tileAttachedTrack[key]?.let { t -> runCatching { t.removeRenderer(vb.tileVideo) } }
        }
        tiles.clear(); tileAttachedTrack.clear()
        lastGridKeys = emptyList()
        try { room.disconnect() } catch (_: Exception) {}
        try { room.release() } catch (_: Exception) {}
        stopCallForegroundService()
    }

    override fun onDestroy() {
        if (!ended) {
            if (!isChannel) {
                val sid = sessionId
                if (sid > 0) Thread {
                    runCatching {
                        com.pismo.messenger.data.Db.open().use { c ->
                            c.prepareStatement("UPDATE call_sessions SET status='ended', ended_at=NOW() WHERE id=? AND status<>'ended'")
                                .use { st -> st.setInt(1, sid); st.executeUpdate() }
                        }
                    }
                }.start()
            }
            cleanup()
        }
        // Освобождаем нативный DenoiseState RNNoise — иначе на каждый
        // повторный звонок утекала бы небольшая нативная память (звонков за
        // день/сессию может быть много, а это НЕ управляется сборщиком мусора JVM).
        rnnoise?.release()
        rnnoise = null
        super.onDestroy()
    }

    // ══════════════════════════════════════════════════════════════
    //  Discord-style сетка плиток (общая для 1-к-1, группового звонка
    //  и голосового канала сервера)
    // ══════════════════════════════════════════════════════════════

    private fun allParticipants(): List<Participant> {
        if (!::room.isInitialized) return emptyList()
        return listOf(room.localParticipant as Participant) + room.remoteParticipants.values
    }

    private fun displayNameFor(p: Participant): String {
        if (p is LocalParticipant) return "Вы"
        // Для звонка 1-к-1 у нас уже есть человеческое имя собеседника из
        // Intent (peerName) — идентификатор LiveKit (числовой id) не так
        // информативен, особенно пока сервер ещё не прислал name.
        if (!isChannel) return peerName
        return p.name?.ifBlank { null } ?: p.identity?.value ?: "?"
    }

    /**
     * Пересобирает сетку плиток. Каждый участник — одна плитка "камера/
     * аватар" (обычные плитки идут по 2 в ряд, Discord-style). ЕСЛИ у
     * участника ОДНОВРЕМЕННО активна демонстрация экрана — для неё строится
     * ОТДЕЛЬНЫЙ широкий ряд НА ВСЮ ШИРИНУ экрана (а не половина ряда, как
     * обычная плитка) — иначе широкое 16:9-видео обрезалось в квадратном
     * слоте (жалоба "получаю горизонтальное видео, но в интерфейсе
     * вертикально, обрезает").
     */
    /** Запомненный порядок ключей плиток от ПРЕДЫДУЩЕГО вызова refreshGrid —
     *  см. подробное объяснение бага "плитки не показывают видео" в
     *  item_call_tile.xml. Раньше refreshGrid() делал b.callGrid.
     *  removeAllViews() и заново addView() ВСЕХ плиток КАЖДЫЙ раз, включая
     *  периодический тик раз в 2 сек (startGridRefreshLoop) — даже если
     *  состав участников/демонстраций не поменялся ни на йоту. Постоянное
     *  выдёргивание видео-рендерера из одного родителя и вставка в другой
     *  (пусть и с теми же параметрами) — лишняя, ничем не оправданная
     *  нагрузка на GPU-поверхность рендерера. Теперь дерево View
     *  пересобирается ТОЛЬКО когда реально изменился набор/порядок плиток
     *  (кто-то зашёл/вышел, включил/выключил демонстрацию экрана) — во всех
     *  остальных случаях (просто "мигает" мьют/спикер-рамка) обновляются
     *  ТОЛЬКО данные внутри уже существующих плиток через configureTile(),
     *  без единого removeView/addView. */
    private var lastGridKeys: List<String> = emptyList()

    private fun refreshGrid() {
        if (!::room.isInitialized || ended) return
        runOnUiThread {
            val participants = allParticipants()

            data class Slot(val key: String, val participant: Participant, val isScreen: Boolean)
            val camSlots = ArrayList<Slot>()
            val screenSlots = ArrayList<Slot>()
            for (p in participants) {
                val sid = p.sid.value
                camSlots += Slot("$sid:cam", p, false)
                val hasScreen = p.getTrackPublication(Track.Source.SCREEN_SHARE)?.track != null
                if (hasScreen) screenSlots += Slot("$sid:screen", p, true)
            }
            // Экранные ряды — ПЕРВЫМИ (самое важное сверху, как спотлайт),
            // затем обычные плитки камер/аватаров.
            val wanted = screenSlots + camSlots
            val wantedKeys = wanted.map { it.key }

            val structureChanged = wantedKeys != lastGridKeys
            if (!structureChanged) {
                // Состав/порядок плиток не изменился — просто обновляем
                // содержимое (имя/мьют/спикер-рамку/трек) БЕЗ переприкрепления
                // рендереров к другим родителям.
                for (slot in wanted) {
                    val vb = tiles[slot.key] ?: continue
                    configureTile(slot.key, vb, slot.participant, isScreenTile = slot.isScreen)
                }
                return@runOnUiThread
            }
            lastGridKeys = wantedKeys

            // Убираем плитки, которые больше не нужны (участник вышел или
            // прекратил демонстрацию экрана). Если удаляемая плитка сейчас
            // открыта в полноэкранном режиме — закрываем его.
            val wantedKeySet = wantedKeys.toSet()
            val toRemove = tiles.keys.filter { it !in wantedKeySet }
            for (key in toRemove) {
                if (key == fullscreenKey) closeFullscreen()
                tiles.remove(key)?.let { vb ->
                    tileAttachedTrack.remove(key)?.let { t -> runCatching { t.removeRenderer(vb.tileVideo) } }
                    (vb.root.parent as? ViewGroup)?.removeView(vb.root)
                }
            }

            b.callGrid.removeAllViews()

            // 1) Ряды демонстрации экрана — КАЖДЫЙ НА ВСЮ ШИРИНУ,
            //    достаточно высокие, чтобы вписать 16:9 без сильной обрезки.
            for (slot in screenSlots) {
                val vb = getOrCreateTile(slot.key)
                configureTile(slot.key, vb, slot.participant, isScreenTile = true)
                addTileToGrid(vb, rowWeight = 1.3f)
            }

            // 2) Обычные плитки камер/аватаров — по 2 в ряд, Discord-style.
            val cols = if (camSlots.size <= 1) 1 else 2
            var i = 0
            while (i < camSlots.size) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0
                    ).apply { weight = 1f }
                }
                var added = 0
                while (added < cols && i < camSlots.size) {
                    val slot = camSlots[i]
                    val vb = getOrCreateTile(slot.key)
                    configureTile(slot.key, vb, slot.participant, isScreenTile = false)
                    (vb.root.parent as? ViewGroup)?.removeView(vb.root)
                    vb.root.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                    row.addView(vb.root)
                    added++; i++
                }
                b.callGrid.addView(row)
            }
        }
    }

    private fun getOrCreateTile(key: String): ItemCallTileBinding = tiles.getOrPut(key) {
        val tb = ItemCallTileBinding.inflate(layoutInflater)
        room.initVideoRenderer(tb.tileVideo)
        tb.tileVideo.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        // Раньше плитки не реагировали на клик вовсе — теперь клик по любой
        // плитке (и камере, и демонстрации экрана) открывает её на весь
        // экран (см. openFullscreen). Один и тот же трек можно рендерить
        // сразу в неск��льких SurfaceViewRenderer, поэтому маленькая плитка
        // в сетке продолжает показывать видео, пока открыт полный экран.
        tb.root.setOnClickListener { openFullscreen(key) }
        tb
    }

    /** Добавляет широкую (на всю ширину) плитку демонстрации экрана отдельным
     *  рядом в сетку — см. refreshGrid комментарий про обрезку 16:9-видео. */
    private fun addTileToGrid(vb: ItemCallTileBinding, rowWeight: Float) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0
            ).apply { weight = rowWeight }
        }
        (vb.root.parent as? ViewGroup)?.removeView(vb.root)
        vb.root.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        row.addView(vb.root)
        b.callGrid.addView(row)
    }

    private fun configureTile(key: String, vb: ItemCallTileBinding, p: Participant, isScreenTile: Boolean) {
        val sid = p.sid.value
        val name = displayNameFor(p)

        if (isScreenTile) {
            // Плитка демонстрации экрана — всегда видео (раз мы её создали,
            // значит трек уже есть), без аватара/микрофона/значков — только
            // подпись "кто показывает".
            vb.tileName.text = "Экран: $name"
            vb.tileMicIcon.visibility = View.GONE
            vb.tileScreenIcon.visibility = View.GONE
            vb.tileSpeakingBorder.visibility = View.INVISIBLE
            val screenTrack = p.getTrackPublication(Track.Source.SCREEN_SHARE)?.track as? VideoTrack
            attachTrack(key, vb, screenTrack)
            if (key == fullscreenKey) syncFullscreenTrack(screenTrack, "Экран: $name")
            return
        }

        vb.tileName.text = name
        val micPub = p.getTrackPublication(Track.Source.MICROPHONE)
        val micMuted = micPub == null || micPub.muted
        vb.tileMicIcon.visibility = if (micMuted) View.VISIBLE else View.GONE

        val hasScreen = p.getTrackPublication(Track.Source.SCREEN_SHARE)?.track != null
        vb.tileScreenIcon.visibility = if (hasScreen) View.VISIBLE else View.GONE

        vb.tileSpeakingBorder.visibility = if (sid in speakingSids && !micMuted) View.VISIBLE else View.INVISIBLE

        val camTrack = p.getTrackPublication(Track.Source.CAMERA)?.track as? VideoTrack
        attachTrack(key, vb, camTrack)
        if (camTrack == null) Avatars.apply(vb.tileAvatar, name, sid.hashCode())
        if (key == fullscreenKey) syncFullscreenTrack(camTrack, name)
    }

    /** Подключает/отключает видеотрек к плитке, избегая лишних переподключений
     *  одного и того же трека (LiveKit не любит повторный addRenderer). */
    private fun attachTrack(key: String, vb: ItemCallTileBinding, track: VideoTrack?) {
        val prev = tileAttachedTrack[key]
        if (track != null) {
            if (prev !== track) {
                prev?.let { runCatching { it.removeRenderer(vb.tileVideo) } }
                track.addRenderer(vb.tileVideo)
                tileAttachedTrack[key] = track
            }
            vb.tileVideo.visibility = View.VISIBLE
            vb.tileAvatar.visibility = View.GONE
        } else {
            prev?.let { runCatching { it.removeRenderer(vb.tileVideo) } }
            tileAttachedTrack[key] = null
            vb.tileVideo.visibility = View.GONE
            vb.tileAvatar.visibility = View.VISIBLE
        }
    }

    // ══════════════════════════════════════════════════════════════
    //  Полноэкранный просмотр одной плитки по клику
    // ══════════════════════════════════════════════════════════════

    private fun openFullscreen(key: String) {
        val track = tileAttachedTrack[key] ?: run {
            // Плитка без видео (просто аватар) — открывать нечего.
            return
        }
        fullscreenKey = key
        b.fullscreenVideo.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        room.initVideoRenderer(b.fullscreenVideo)
        syncFullscreenTrack(track, tiles[key]?.tileName?.text?.toString() ?: "")
        b.fullscreenContainer.visibility = View.VISIBLE
    }

    /** Если полноэкранный трек сменился (например, участник переключил
     *  камеру) — переподключаем рендерер на актуальный трек. */
    private fun syncFullscreenTrack(track: VideoTrack?, name: String) {
        if (fullscreenKey == null) return
        if (track !== fullscreenTrack) {
            fullscreenTrack?.let { runCatching { it.removeRenderer(b.fullscreenVideo) } }
            track?.addRenderer(b.fullscreenVideo)
            fullscreenTrack = track
        }
        b.tvFullscreenName.text = name
    }

    private fun closeFullscreen() {
        fullscreenTrack?.let { runCatching { it.removeRenderer(b.fullscreenVideo) } }
        fullscreenTrack = null
        fullscreenKey = null
        b.fullscreenContainer.visibility = View.GONE
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
