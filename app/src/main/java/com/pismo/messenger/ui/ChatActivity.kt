package com.pismo.messenger.ui

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.R
import com.pismo.messenger.util.MediaRec
import androidx.recyclerview.widget.LinearLayoutManager
import com.pismo.messenger.data.AttachKind
import com.pismo.messenger.data.Conversation
import com.pismo.messenger.data.MediaDiskCache
import com.pismo.messenger.data.Message
import com.pismo.messenger.data.MessageCache
import com.pismo.messenger.data.PresenceRepository
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Scope
import com.pismo.messenger.data.Session
import com.pismo.messenger.data.SocialRepository
import com.pismo.messenger.databinding.ActivityChatBinding
import com.pismo.messenger.net.RealtimeClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

class ChatActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_IS_GROUP = "is_group"
    }

    private lateinit var b: ActivityChatBinding
    private lateinit var adapter: MessageAdapter

    private var peerId = 0
    private var isGroup = false
    private var title = ""
    private var pollingJob: Job? = null
    private var presenceJob: Job? = null

    private var pendingImage: ByteArray? = null
    private var pendingFile: ByteArray? = null
    private var pendingFileName: String? = null
    private var pendingKind: AttachKind = AttachKind.NONE

    private var replyToId: Int = -1
    private var editingId: Int = -1
    /** Текст сообщения ДО правки — снимок для истории правок (message_edits),
     *  см. startEdit()/onSend(). Сохраняется отдельно от editingId, потому
     *  что к моменту отправки поле ввода уже содержит НОВЫЙ текст. */
    private var editingOldText: String = ""

    private val imageCache = LruCache<Int, Bitmap>(40)

    private val recorder = MediaRec()
    private var isRecording = false
    private var recordTimerJob: Job? = null
    private var player: MediaPlayer? = null

    // Мгновенное обновление по WS-релею (тот же сервер, что и десктоп) —
    // раньше единственным источником обновлений был поллинг раз в 2 сек
    // внутри этого экрана, а сообщение с ПК появлялось только со следующим
    // тиком; событие от сервера подстёгивает обновление сразу же.
    private val realtimeListener = RealtimeClient.Listener { type, senderId, _, _ ->
        when (type) {
            "new_message" -> lifecycleScope.launch { refresh() }
            "read" -> if (senderId == peerId) lifecycleScope.launch { refresh() }
        }
    }

    private val micPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) startRecording() else toast("Нет доступа к микрофону") }

    private val pickImage = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) attachImage(uri) }

    private val pickFile = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> if (uri != null) attachFile(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityChatBinding.inflate(layoutInflater)
        setContentView(b.root)

        peerId = intent.getIntExtra(EXTRA_ID, 0)
        isGroup = intent.getBooleanExtra(EXTRA_IS_GROUP, false)
        title = intent.getStringExtra(EXTRA_TITLE) ?: "Чат"
        b.tvTitle.text = title

        adapter = MessageAdapter(
            myId = Session.effectiveId,
            showSenderNames = isGroup,
            onAction = ::showMessageActions,
            onAttachmentClick = ::openAttachment,
            onLongPressAttachment = { m -> showMessageActions(m, b.root) },
            loadImageInto = ::loadImageInto,
            loadCircleThumbnail = ::loadCircleThumbnail,
            onCircleToggle = ::toggleCirclePlayback,
            onVoiceToggle = ::toggleVoicePlayback,
            onToggleReaction = ::reactTo
        )
        b.rvMessages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        b.rvMessages.adapter = adapter

        b.tvBack.setOnClickListener { finish() }

        // Теперь видео-плеер полноэкранный (см. openVideoPlayerSheet) — если
        // пользователь нажмёт системную кнопку "Назад" пока плеер открыт,
        // ожидаемое поведение — закрыть ПЛЕЕР, а не весь экран чата целиком
        // (иначе легко случайно выйти из переписки одним нажатием).
        onBackPressedDispatcher.addCallback(this) {
            if (b.videoPlayerSheet.visibility == View.VISIBLE) closeVideoPlayerSheet()
            else { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
        }

        b.btnSend.setOnClickListener { onSend() }
        b.btnAttach.setOnClickListener { showAttachMenu() }
        b.btnCancelReply.setOnClickListener { clearReplyEdit() }
        b.btnCancelAttach.setOnClickListener {
            if (isRecording) cancelRecording() else clearAttachments()
        }
        b.btnMic.setOnClickListener { toggleRecording() }
        b.btnCircle.setOnClickListener { recordCircle() }

        // Звонки только для личных чатов. Раньше были отдельные кнопки
        // "аудио"/"видео" — видеозвонок сразу включал камеру, и повернуть
        // её (switchCamera) можно было ТОЛЬКО в этом режиме, потому что при
        // обычном (аудио) звонке камера не публиковалась вовсе и переключать
        // было нечего. Теперь кнопка одна: звонок всегда начинается голосом,
        // а камеру можно включить/выключить прямо во время разговора кнопкой
        // 📹 на экране звонка (CallActivity.toggleVideo) — там же появляется
        // переключение камеры, когда видео уже идёт.
        if (isGroup) {
            b.btnCall.visibility = View.GONE
            b.btnGroupInfo.setOnClickListener { openGroupInfo() }
        } else {
            b.btnGroupInfo.visibility = View.GONE
            b.btnCall.setOnClickListener { startCall() }
        }
        b.btnPins.setOnClickListener { showPinsList() }

        // Мгновенно показываем кешированную историю (без ожидания удалённой БД) —
        // раньше чат был пустым несколько секунд, пока не придёт первый ответ сети.
        val cacheKey = if (isGroup) MessageCache.groupKey(peerId) else MessageCache.directKey(Session.effectiveId, peerId)
        MessageCache.load(this, cacheKey)?.let { cached ->
            if (cached.isNotEmpty()) {
                adapter.submit(cached)
                b.rvMessages.scrollToPosition(cached.size - 1)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        RealtimeClient.addListener(realtimeListener)
        startPolling()
        if (!isGroup) startPresenceLoop()
    }

    override fun onPause() {
        super.onPause()
        RealtimeClient.removeListener(realtimeListener)
        pollingJob?.cancel()
        presenceJob?.cancel()
        if (isRecording) cancelRecording()
        stopVoiceTimer()
        player?.release(); player = null
        loadedVoiceId = -1
        stopCirclePlayback()
        closeVideoPlayerSheet()
    }

    /** Discord-style статус собеседника в заголовке чата ("в сети"/"отошёл,
     *  бездействует"/"не в сети") — см. PresenceRepository, та же пороговая
     *  логика, что и у десктопа (MainForm_Presence.cs). Заодно шлёт СВОЙ
     *  heartbeat, пока этот экран открыт — на Android нет системного аналога
     *  GetLastInputInfo, поэтому "активен" = "экран чата сейчас на переднем
     *  плане" (см. подробный комментарий в MainActivity.startPresenceLoop). */
    private fun startPresenceLoop() {
        presenceJob?.cancel()
        val myId = Session.effectiveId
        if (myId <= 0) return
        presenceJob = lifecycleScope.launch {
            while (isActive) {
                runCatching { PresenceRepository.heartbeat(myId, active = true) }
                val statuses = runCatching { PresenceRepository.readStatuses(listOf(peerId)) }.getOrDefault(emptyMap())
                val st = statuses[peerId]
                if (st != null) {
                    b.tvPresence.visibility = View.VISIBLE
                    b.tvPresence.text = when (st) {
                        2 -> "🟢 в сети"
                        1 -> "🟡 отошёл"
                        else -> "⚪ не в сети"
                    }
                }
                delay(15_000)
            }
        }
    }

    private fun startPolling() {
        pollingJob?.cancel()
        pollingJob = lifecycleScope.launch {
            while (isActive) {
                refresh()
                // WS обеспечивает мгновенную доставку; поллинг здесь — фолбэк
                // на случай обрыва соединения (как в десктопе, см. PollTick).
                delay(if (RealtimeClient.isConnected) 8000 else 2000)
            }
        }
    }

    private suspend fun refresh() {
        try {
            var msgs: List<Message> = if (isGroup)
                Repository.loadGroupMessages(peerId)
            else
                Repository.loadDirectMessages(Session.effectiveId, peerId)

            // Реакции + закреп — ПЕРЕНЕСЕНО из testapk (см. SocialRepository).
            // РАНЬШЕ этого не было вообще, хотя таблицы message_reactions/
            // pinned_messages уже используются другими клиентами на том же
            // сервере. Один доп. запрос на всю страницу (не на каждое
            // сообщение отдельно) — тот же приём, что и в testapk
            // ReactionsRepository.forMessages(), чтобы не разорять поллинг
            // раз в несколько секунд десятками мелких SELECT'ов.
            if (msgs.isNotEmpty()) {
                val scope = if (isGroup) Scope.GROUP else Scope.DM
                val ids = msgs.map { it.id }
                val reactMap = runCatching {
                    SocialRepository.reactionsForMessages(ids, scope, Session.effectiveId)
                }.getOrDefault(emptyMap())
                val pinned = runCatching { SocialRepository.pinnedIds(scope) }.getOrDefault(emptySet())
                if (reactMap.isNotEmpty() || pinned.isNotEmpty()) {
                    msgs = msgs.map { m ->
                        m.copy(
                            reactions = reactMap[m.id] ?: emptyList(),
                            isPinned = m.id in pinned
                        )
                    }
                }
            }

            val wasEmpty = adapter.isEmpty()
            val atBottom = !b.rvMessages.canScrollVertically(1)
            adapter.submit(msgs)
            if (msgs.isNotEmpty() && (wasEmpty || atBottom)) {
                b.rvMessages.scrollToPosition(msgs.size - 1)
            }
            if (!isGroup) {
                Repository.markRead(Session.effectiveId, peerId)
                // Сообщаем отправителю, что его сообщения прочитаны — чтобы у
                // него галочки стали "прочитано" сразу (как MarkAsRead на десктопе).
                RealtimeClient.send("read", 0, Session.effectiveId, "direct")
            }

            // Обновляем дисковый кеш, чтобы при следующем открытии чат
            // отрисовался мгновенно (см. onCreate).
            val cacheKey = if (isGroup) MessageCache.groupKey(peerId)
                else MessageCache.directKey(Session.effectiveId, peerId)
            MessageCache.save(this@ChatActivity, cacheKey, msgs)
        } catch (e: Exception) {
            // следующий тик попробует снова
        }
    }

    // ── отправка / редактирование ───────────────────────────────
    private fun onSend() {
        val text = b.etMessage.text.toString().trim()

        if (editingId > 0) {
            if (text.isBlank()) return
            val id = editingId
            val oldText = editingOldText
            clearReplyEdit()
            b.etMessage.setText("")
            lifecycleScope.launch {
                runCatching { Repository.editMessage(isGroup, id, text) }
                    .onSuccess {
                        // История правок — ПЕРЕНЕСЕНО из testapk. Снимок
                        // сохраняем ПОСЛЕ успешного апдейта текста (не до —
                        // если UPDATE не прошёл, снимок ничему не нужен), но
                        // используя oldText, захваченный ДО правки, а не то,
                        // что сейчас лежит в БД (там уже новый текст).
                        if (oldText.isNotBlank() && oldText != text) {
                            val scope = if (isGroup) Scope.GROUP else Scope.DM
                            runCatching { SocialRepository.recordEditSnapshot(id, scope, oldText) }
                        }
                    }
                    .onFailure { toast("Ошибка редактирования: ${it.message}") }
                refresh()
            }
            return
        }

        val img = pendingImage
        val file = pendingFile
        if (text.isBlank() && img == null && file == null) return

        val rid = replyToId
        val kind = pendingKind
        // На десктопе file_name заполняется ТОЛЬКО для настоящих файлов
        // (SendMessage(text, img) / SendMessage(text, img, audio) / SendMessage(text,
        // img, null, video) всегда передают fileName=null для голосовых/кружков —
        // см. MainForm.cs). Если сюда попадает voice_*.wav/circle_*.pvid, десктоп
        // рисует под голосовым/кружком лишнюю карточку "файл" — поэтому имя
        // передаём в БД только когда это реально FILE-вложение.
        val fname = if (kind == AttachKind.FILE) pendingFileName else null
        b.etMessage.setText("")
        clearAttachments()
        clearReplyEdit()

        lifecycleScope.launch {
            try {
                val audio = if (kind == AttachKind.AUDIO) file else null
                val video = if (kind == AttachKind.VIDEO) file else null
                val generic = if (kind == AttachKind.FILE) file else null
                if (isGroup) {
                    Repository.sendGroup(peerId, Session.effectiveId, text, img, audio, video, generic, fname, rid)
                    RealtimeClient.send("new_message", 0, peerId, "group")
                } else {
                    // Приватность ЛС — ПЕРЕНЕСЕНО из testapk (user_prefs.dm_privacy).
                    // Раньше эту настройку нельзя было даже поставить, а теперь,
                    // раз она есть, отправка ДОЛЖНА её реально соблюдать — иначе
                    // это была бы галочка без эффекта, что хуже, чем отсутствие
                    // настройки вовсе (создаёт ложное чувство приватности).
                    if (!Repository.canWriteTo(Session.effectiveId, peerId)) {
                        toast("Этот пользователь принимает сообщения только от друзей")
                        return@launch
                    }
                    Repository.sendDirect(Session.effectiveId, peerId, text, img, audio, video, generic, fname, rid)
                    RealtimeClient.send("new_message", 0, peerId, "direct")
                }
                refresh()
            } catch (e: Exception) {
                toast("Ошибка отправки: ${e.message}")
            }
        }
    }

    // ── контекстное меню сообщения ──────────────────────────────
    private fun showMessageActions(m: Message, anchor: View) {
        val mine = m.isMine(Session.effectiveId)
        // "Скачать" — пользователь прямо попросил "возможность скачивать
        // весь файловый материал в чате: фотки, видео, даже голосовые и
        // кружочки, просто зажать на сообщение и выбрать опцию скачать".
        // РАНЬШЕ такой функции не было вообще — вложение можно было только
        // открыть/воспроизвести. Пункт показывается для любого сообщения с
        // вложением (кроме удалённых — там блоб уже стёрт из БД).
        val hasDownloadable = !m.isDeleted && m.attach != AttachKind.NONE
        // "Реакция", "Закрепить/Открепить", "История правок" — ПЕРЕНЕСЕНО из
        // testapk (pismodb78-bit/testapk). Раньше в контекстном меню такого
        // не было вообще, хотя нужные таблицы (message_reactions,
        // pinned_messages, message_edits) уже используются на сервере.
        val actions = buildList {
            add("Ответить")
            add("Реакция")
            if (m.text.isNotBlank()) add("Копировать")
            if (hasDownloadable) add("Скачать")
            add("Переслать")
            add(if (m.isPinned) "Открепить" else "Закрепить")
            if (mine) { add("Редактировать"); add("Удалить") }
            if (m.isEdited && !m.isDeleted) add("История правок")
        }
        // РЕДИЗАЙН: компактное всплывающее меню у места long-press (Windows-
        // style, см. util/ContextMenu.kt) вместо AlertDialog на весь экран.
        com.pismo.messenger.util.ContextMenu.show(anchor, actions) { i ->
            when (actions[i]) {
                "Ответить" -> startReply(m)
                "Реакция" -> showReactionPicker(m)
                "Копировать" -> copyText(m.text)
                "Скачать" -> downloadAttachment(m)
                "Переслать" -> forwardMessage(m)
                "Закрепить", "Открепить" -> togglePin(m)
                "Редактировать" -> startEdit(m)
                "Удалить" -> confirmDelete(m)
                "История правок" -> showEditHistory(m)
            }
        }
    }

    /**
     * РЕДИЗАЙН по прямой жалобе пользователя: "зачем их делать в другом
     * окне если эмодзи по умолчанию есть в тф и их большое количество
     * выбора (удалить свойство ввести другой)". РАНЬШЕ был список
     * "быстрые 8 штук + пункт 'Ввести другой…'", который открывал ЕЩЁ ОДИН
     * диалог с полем ввода — два лишних тапа, чтобы добраться до обычной
     * системной эмодзи-клавиатуры. Теперь ОДИН диалог: сверху быстрые чипы
     * (тап — мгновенная реакция), снизу поле ввода с АВТОФОКУСОМ — клавиатура
     * (с эмодзи-табом, как в Telegram) открывается сразу при показе диалога,
     * без дополнительных нажатий.
     */
    private fun showReactionPicker(m: Message) {
        com.pismo.messenger.util.EmojiPickerDialog.show(this) { emoji -> reactTo(m, emoji) }
    }

    private fun reactTo(m: Message, emoji: String) {
        lifecycleScope.launch {
            val scope = if (isGroup) Scope.GROUP else Scope.DM
            runCatching { SocialRepository.toggleReaction(m.id, scope, Session.effectiveId, emoji) }
            refresh()
        }
    }

    private fun togglePin(m: Message) {
        lifecycleScope.launch {
            val scope = if (isGroup) Scope.GROUP else Scope.DM
            runCatching { SocialRepository.togglePin(m.id, scope, Session.effectiveId) }
            refresh()
        }
    }

    /** Список закреплённых сообщений чата — ПЕРЕНЕСЕНО из testapk
     *  (PinsRepository.listDirect/listGroup). Раньше закреп можно было
     *  только поставить/снять из контекстного меню, но посмотреть все
     *  закреплённые сразу было негде — кнопка 📌 в шапке чата. */
    private fun showPinsList() {
        lifecycleScope.launch {
            val pins = runCatching {
                if (isGroup) SocialRepository.pinnedGroup(peerId)
                else SocialRepository.pinnedDirect(Session.effectiveId, peerId)
            }.getOrDefault(emptyList())
            if (pins.isEmpty()) {
                toast("Нет закреплённых сообщений")
                return@launch
            }
            val labels = pins.map { "${it.sender}: ${it.text.take(60)}" }
            com.pismo.messenger.util.ContextMenu.show(b.btnPins, labels, title = "Закреплённые сообщения") {}
        }
    }

    /** Список "было → стало" — снимки из message_edits.old_text, от старого
     *  к новому, плюс текущий (актуальный) текст последней строкой. */
    private fun showEditHistory(m: Message) {
        lifecycleScope.launch {
            val scope = if (isGroup) Scope.GROUP else Scope.DM
            val history = runCatching { SocialRepository.editHistory(m.id, scope) }.getOrDefault(emptyList())
            val body = buildString {
                if (history.isEmpty()) {
                    append("Нет сохранённых версий текста.")
                } else {
                    history.forEachIndexed { idx, e ->
                        append("Версия ${idx + 1} (${e.editedAt}):\n${e.oldText}\n\n")
                    }
                    append("Текущая версия:\n${m.text}")
                }
            }
            AlertDialog.Builder(this@ChatActivity)
                .setTitle("История правок")
                .setMessage(body)
                .setPositiveButton("Закрыть", null)
                .show()
        }
    }

    /** Скачивает BLOB вложения (любого типа — фото/видео/голосовое/кружок/
     *  файл) в публичную папку "Загрузки" устройства. */
    private fun downloadAttachment(m: Message) {
        val (column, ext, mime) = when (m.attach) {
            AttachKind.IMAGE -> Triple("image_data", "jpg", "image/jpeg")
            AttachKind.AUDIO -> Triple("audio_data", "wav", "audio/wav")
            AttachKind.VIDEO -> Triple("video_data", if (m.isCircle) "pvid" else "mp4", "application/octet-stream")
            AttachKind.FILE -> Triple("file_data", m.fileName?.substringAfterLast('.', "bin") ?: "bin", "*/*")
            AttachKind.NONE -> return
        }
        lifecycleScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    Repository.getAttachment(isGroup, m.id, column)
                } ?: run { toast("Не удалось скачать: вложение пустое"); return@launch }

                val baseName = when (m.attach) {
                    AttachKind.FILE -> m.fileName ?: "file_${m.id}.$ext"
                    else -> "pismo_${m.attach.name.lowercase()}_${m.id}.$ext"
                }
                val ok = withContext(Dispatchers.IO) {
                    com.pismo.messenger.util.Downloader.saveToDownloads(this@ChatActivity, bytes, baseName, mime)
                }
                toast(if (ok) "Сохранено в Загрузки: $baseName" else "Не удалось сохранить файл")
            } catch (e: Exception) {
                toast("Ошибка скачивания: ${e.message}")
            }
        }
    }

    private fun startReply(m: Message) {
        replyToId = m.id
        editingId = -1
        b.replyBar.visibility = View.VISIBLE
        b.tvReplyTitle.text = "Ответ • ${m.senderName}"
        b.tvReplyBody.text = m.text.ifBlank { "вложение" }
    }

    private fun startEdit(m: Message) {
        editingId = m.id
        editingOldText = m.text
        replyToId = -1
        b.replyBar.visibility = View.VISIBLE
        b.tvReplyTitle.text = "Редактирование"
        b.tvReplyBody.text = m.text
        b.etMessage.setText(m.text)
        b.etMessage.setSelection(m.text.length)
    }

    private fun clearReplyEdit() {
        replyToId = -1
        editingId = -1
        b.replyBar.visibility = View.GONE
    }

    private fun confirmDelete(m: Message) {
        AlertDialog.Builder(this)
            .setMessage("Удалить сообщение? Это действие нельзя отменить.")
            .setPositiveButton("Удалить") { _, _ ->
                lifecycleScope.launch {
                    runCatching { Repository.deleteMessage(isGroup, m.id) }
                        .onFailure { toast("Ошибка удаления: ${it.message}") }
                    refresh()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /**
     * РЕДИЗАЙН по прямой жалобе пользователя: "не работает отправка с 1 чата
     * на другой сообщение нужно чтоб показывало от кого отправлено и
     * возможность дополнительно что то написать а не отправлять сразу".
     *
     * ДВЕ причины, почему "не работало":
     *  1. РАНЬШЕ пересылка отправляла сообщение в БД, но НЕ вызывала
     *     RealtimeClient.send("new_message", ...) — получатель не получал
     *     мгновенного push через WS-релей и видел пересланное сообщение
     *     только на следующем цикле фонового поллинга (несколько секунд
     *     задержки, а если чат получателя вообще не открыт — только when
     *     он в следующий раз откроет список диалогов). Это и создавало
     *     впечатление "не работает". Теперь после пересылки вызывается тот
     *     же RealtimeClient.send, что и при обычной отправке.
     *  2. Пересылка отправляла оригинальный текст СРАЗУ по выбору адресата,
     *     без указания отправителя и без возможности что-то дописать —
     *     теперь после выбора чата открывается второй диалог с превью
     *     "Пересылается от <имя>: <текст>" + полем для своего комментария,
     *     который добавляется ПЕРЕД пересланным текстом. Явная кнопка
     *     "Переслать" — отправка происходит только по нажатию, не раньше.
     */
    private fun forwardMessage(m: Message) {
        lifecycleScope.launch {
            val convs = runCatching {
                Repository.loadConversations(Session.effectiveId, Session.isAdmin)
            }.getOrDefault(emptyList())
            if (convs.isEmpty()) { toast("Некуда переслать"); return@launch }
            val titles = convs.map { it.title }
            com.pismo.messenger.util.ContextMenu.show(b.btnPins, titles, title = "Переслать кому") { i ->
                showForwardComposeDialog(m, convs[i])
            }
        }
    }

    /** Второй шаг пересылки — показывает от кого сообщение и даёт дописать
     *  свой комментарий перед реальной отправкой (см. forwardMessage). */
    private fun showForwardComposeDialog(m: Message, target: Conversation) {
        val fromName = m.senderName.ifBlank { "неизвестно" }
        val preview = android.widget.TextView(this).apply {
            text = "Пересылается от $fromName:\n${m.text.ifBlank { "(вложение)" }}"
            setTextColor(getColor(R.color.text_secondary))
            textSize = 13f
            setPadding(0, 0, 0, 16)
        }
        val commentInput = android.widget.EditText(this).apply {
            hint = "Добавить комментарий (необязательно)"
        }
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(preview)
            addView(commentInput)
        }
        AlertDialog.Builder(this)
            .setTitle("Переслать: ${target.title}")
            .setView(container)
            .setPositiveButton("Переслать") { _, _ ->
                val comment = commentInput.text.toString().trim()
                doForward(m, target, comment, fromName)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun doForward(m: Message, target: Conversation, comment: String, fromName: String) {
        lifecycleScope.launch {
            try {
                val img = if (m.attach == AttachKind.IMAGE)
                    Repository.getAttachment(isGroup, m.id, "image_data") else null
                // Формат "от кого" — тот же принцип, что в актуальной ПК-версии
                // (см. ForwardDialog в testapk: "↪ Переслано от X:\n<текст>").
                val forwardedBody = if (m.text.isNotBlank()) "↪ Переслано от $fromName:\n${m.text}"
                    else "↪ Переслано от $fromName (вложение)"
                val fwdText = if (comment.isNotBlank()) "$comment\n\n$forwardedBody" else forwardedBody
                if (target.isGroup) {
                    Repository.sendGroup(target.id, Session.effectiveId, fwdText, img)
                    // Без этого получатель узнавал о пересланном сообщении
                    // только на следующем фоновом поллинге — см. комментарий
                    // выше про причину "не работает отправка".
                    RealtimeClient.send("new_message", 0, target.id, "group")
                } else {
                    Repository.sendDirect(Session.effectiveId, target.id, fwdText, img)
                    RealtimeClient.send("new_message", 0, target.id, "direct")
                }
                toast("Переслано: ${target.title}")
            } catch (e: Exception) {
                toast("Ошибка пересылки: ${e.message}")
            }
        }
    }

    private fun copyText(text: String) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("message", text))
        toast("Скопировано")
    }

    // ── вложения ────────────────────────────────────────────────
    private fun showAttachMenu() {
        com.pismo.messenger.util.ContextMenu.show(b.btnAttach, listOf("Фото", "Файл")) { i ->
            if (i == 0) pickImage.launch("image/*") else pickFile.launch("*/*")
        }
    }

    private fun attachImage(uri: Uri) {
        lifecycleScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { compressImage(uri) }
                pendingImage = bytes
                pendingFile = null; pendingFileName = null; pendingKind = AttachKind.IMAGE
                showAttachPreview("Фото", bytes)
            } catch (e: Exception) {
                toast("Не удалось прикрепить фото: ${e.message}")
            }
        }
    }

    private fun attachFile(uri: Uri) {
        lifecycleScope.launch {
            try {
                val (bytes, name, mime) = withContext(Dispatchers.IO) { readFile(uri) }
                pendingImage = null
                pendingFile = bytes
                pendingFileName = name
                // ВАЖНО: обычный видео-файл, прикреплённый через "📎 Файл",
                // ДОЛЖЕН идти как AttachKind.FILE (колонка file_data) — точно
                // как на десктопе (AttachmentModels.cs: AttachKind там вообще
                // не содержит "видео", только File/Image/Gif; обычные видео
                // отправляются как File и открываются через InlineVideoPlayer
                // по расширению файла). РАНЬШЕ здесь стояло AttachKind.VIDEO
                // (колонка video_data) — но video_data на десктопе используется
                // ИСКЛЮЧИТЕЛЬНО для PSMOVID1 видео-кружков (VideoCirclePlayer),
                // и десктоп, получив туда обычный MP4, пытался распаковать
                // его как кружок и падал с "Не удалось загрузить видео-
                // кружочек" — именно эта ошибка и была найдена. AttachKind.
                // VIDEO теперь используется ТОЛЬКО для записи кружка (см.
                // recordCircle()/circleLauncher), никогда для файлов из пикера.
                pendingKind = when {
                    mime?.startsWith("audio") == true -> AttachKind.AUDIO
                    mime?.startsWith("image") == true -> AttachKind.IMAGE.also { pendingImage = bytes; pendingFile = null }
                    else -> AttachKind.FILE
                }
                val label = when {
                    pendingKind == AttachKind.AUDIO -> "֍ $name"
                    pendingKind == AttachKind.IMAGE -> "🖼 $name"
                    mime?.startsWith("video") == true -> "🎬 $name"
                    else -> "📎 $name"
                }
                showAttachPreview(label, if (pendingKind == AttachKind.IMAGE) bytes else null)
            } catch (e: Exception) {
                toast("Не удалось прикрепить файл: ${e.message}")
            }
        }
    }

    private fun showAttachPreview(label: String, imageBytes: ByteArray?) {
        b.attachBar.visibility = View.VISIBLE
        b.tvAttachName.text = label
        if (imageBytes != null) {
            val bmp = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
            b.ivAttachPreview.setImageBitmap(bmp)
            b.ivAttachPreview.visibility = View.VISIBLE
        } else {
            b.ivAttachPreview.visibility = View.GONE
        }
    }

    private fun clearAttachments() {
        pendingImage = null; pendingFile = null; pendingFileName = null
        pendingKind = AttachKind.NONE
        b.attachBar.visibility = View.GONE
        b.ivAttachPreview.setImageDrawable(null)
    }

    private val videoExtensions = setOf("mp4", "webm", "m4v", "ogv", "mov", "mkv", "avi", "3gp")

    private fun openAttachment(m: Message) {
        when (m.attach) {
            AttachKind.IMAGE -> showFullImage(m)
            AttachKind.AUDIO -> toggleVoicePlayback(m) // голосовые теперь через отдельный ▶/⏸-виджет, но клик по чипу (если он есть) тоже должен работать
            AttachKind.VIDEO -> playVideoInApp(m)
            AttachKind.FILE -> {
                // Обычный видео-файл (теперь идёт в file_data, см. attachFile)
                // открываем ВСТРОЕННЫМ плеером внизу экрана — как и кружок/
                // старое video_data-видео, а не системным приложением.
                val ext = m.fileName?.substringAfterLast('.', "")?.lowercase() ?: ""
                if (ext in videoExtensions) {
                    lifecycleScope.launch {
                        val bytes = withContext(Dispatchers.IO) {
                            Repository.getAttachment(isGroup, m.id, "file_data")
                        } ?: return@launch
                        openVideoPlayerSheet(bytes)
                    }
                } else {
                    openExternal(m, "file_data", m.fileName ?: "file_${m.id}")
                }
            }
            AttachKind.NONE -> {}
        }
    }

    // ── запись голоса ───────────────────────────────────────────
    private fun toggleRecording() {
        if (isRecording) stopRecordingAndAttach()
        else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            else startRecording()
        }
    }

    private fun startRecording() {
        clearAttachments()
        val dir = java.io.File(cacheDir, "voice")
        if (!recorder.start(dir)) { toast("Не удалось начать запись"); return }
        isRecording = true
        setMicRecordingUi(true)
        b.attachBar.visibility = View.VISIBLE
        b.ivAttachPreview.visibility = View.GONE
        recordTimerJob = lifecycleScope.launch {
            // Раньше здесь стояли цветные emoji-"стикеры" (🔴 в начале и ⏹ в
            // инструкции) — пользователь попросил заменить на простой спец-
            // символ без ярких иконок. ֍ — компактный, монохромный, хорошо
            // виден на тёмном фоне и не выглядит как стикер/эмодзи.
            while (isActive && isRecording) {
                val sec = ((System.currentTimeMillis() - recorder.startMs) / 1000).toInt()
                b.tvAttachName.text = "֍ Запись голосового ${sec / 60}:${"%02d".format(sec % 60)}"
                delay(500)
            }
        }
    }

    private fun stopRecordingAndAttach() {
        recordTimerJob?.cancel()
        isRecording = false
        setMicRecordingUi(false)
        val sec = recorder.stop()
        val file = recorder.outputFile
        if (file == null || sec < 0) { clearAttachments(); return }
        val bytes = runCatching { file.readBytes() }.getOrNull()
        if (bytes == null) { clearAttachments(); return }
        pendingImage = null
        pendingFile = bytes
        pendingKind = AttachKind.AUDIO
        pendingFileName = "voice_${sec}.wav"
        showAttachPreview("֍ Голосовое записано (${sec} сек) — нажмите ➤, чтобы отправить", null)
    }

    private fun cancelRecording() {
        recordTimerJob?.cancel()
        isRecording = false
        setMicRecordingUi(false)
        recorder.cancel()
        clearAttachments()
    }

    /** Явная (не только полупрозрачность) индикация записи: кнопка становится
     *  красной со значком "стоп" — раньше менялась только alpha, что было
     *  почти незаметно и не давало понять, идёт запись или нет. */
    private fun setMicRecordingUi(recording: Boolean) {
        if (recording) {
            b.btnMic.setImageResource(R.drawable.ic_stop)
            b.btnMic.setBackgroundResource(R.drawable.badge_bg)
            b.btnMic.alpha = 1f
        } else {
            b.btnMic.setImageResource(R.drawable.ic_mic)
            b.btnMic.background = null
            b.btnMic.alpha = 1f
        }
    }

    /** id голосового, которое сейчас загружено в player (может быть на паузе)
     *  — держим тут же, чтобы повторный клик мог ВОЗОБНОВИТЬ то же самое
     *  голосовое вместо перекачивания байт из БД заново. */
    private var loadedVoiceId: Int = -1

    /** Тикер, обновляющий "живой" таймер (сколько уже проиграно) на строке с
     *  голосовым, пока оно играет. РАНЬШЕ рядом с голосовым всегда стояла
     *  ОДНА статичная длительность ("Голосовое сообщение (0:04)"), которая
     *  никогда не менялась — пользователь прямо попросил "сделать таймер, а
     *  не статичный (0:04), чтоб было понятно что и куда [сколько уже
     *  прослушано]". MediaPlayer не даёт колбэк "тик воспроизведения" сам —
     *  опрашиваем currentPosition раз в 400мс, пока играет именно оно. */
    private var voiceTimerJob: Job? = null

    private fun startVoiceTimer(messageId: Int) {
        voiceTimerJob?.cancel()
        voiceTimerJob = lifecycleScope.launch {
            while (isActive) {
                val p = player
                if (p != null && loadedVoiceId == messageId) {
                    adapter.updateVoicePosition(messageId, p.currentPosition / 1000)
                }
                delay(400)
            }
        }
    }

    private fun stopVoiceTimer() {
        voiceTimerJob?.cancel(); voiceTimerJob = null
    }

    /**
     * Play/pause голосового сообщения. РАНЬШЕ клик просто запускал
     * MediaPlayer без какой-либо кнопки остановки или индикации — пользователь
     * жаловался "не понятно когда звучит оно и скок оно длится". Теперь
     * повторный клик по играющему голосовому СТАВИТ ЕГО НА ПАУЗУ (не сбрасывает
     * позицию), следующий клик — возобновляет с того же места; adapter.
     * playingAudioId синхронизирует иконку ▶/⏸ на самой кнопке, а
     * startVoiceTimer/stopVoiceTimer — "живой" счётчик прошедшего времени.
     */
    private fun toggleVoicePlayback(m: Message) {
        val current = player
        if (loadedVoiceId == m.id && current != null) {
            if (current.isPlaying) {
                current.pause()
                adapter.playingAudioId = -1
                stopVoiceTimer()
            } else {
                current.start()
                adapter.playingAudioId = m.id
                startVoiceTimer(m.id)
            }
            adapter.notifyDataSetChanged()
            return
        }
        // Другое голосовое (или ничего) было загружено — останавливаем его и
        // грузим новое с нуля. Одновременно должно звучать только одно.
        stopVoiceTimer()
        player?.release(); player = null
        loadedVoiceId = -1
        adapter.playingAudioId = -1

        lifecycleScope.launch {
            try {
                val scope = if (isGroup) "group" else "dm"
                val bytes = withContext(Dispatchers.IO) {
                    // Дисковый кеш голосовых — та же логика, что и для
                    // картинок/кружков (см. loadImageInto): при повторном
                    // прослушивании то же голосовое больше не качается из
                    // MySQL заново.
                    MediaDiskCache.get(this@ChatActivity, scope, m.id, "audio_data")
                        ?: Repository.getAttachment(isGroup, m.id, "audio_data")?.also {
                            MediaDiskCache.put(this@ChatActivity, scope, m.id, "audio_data", it)
                        }
                } ?: return@launch
                val tmp = java.io.File(cacheDir, "play_${m.id}.wav")
                withContext(Dispatchers.IO) { tmp.writeBytes(bytes) }
                player = MediaPlayer().apply {
                    setDataSource(tmp.absolutePath)
                    setOnCompletionListener {
                        stopVoiceTimer()
                        loadedVoiceId = -1
                        adapter.playingAudioId = -1
                        adapter.notifyDataSetChanged()
                    }
                    prepare(); start()
                }
                loadedVoiceId = m.id
                adapter.playingAudioId = m.id
                adapter.notifyDataSetChanged()
                startVoiceTimer(m.id)
            } catch (e: Exception) {
                toast("Не удалось воспроизвести: ${e.message}")
            }
        }
    }

    private fun showFullImage(m: Message) {
        lifecycleScope.launch {
            val scope = if (isGroup) "group" else "dm"
            val bytes = withContext(Dispatchers.IO) {
                MediaDiskCache.get(this@ChatActivity, scope, m.id, "image_data")
                    ?: Repository.getAttachment(isGroup, m.id, "image_data")?.also {
                        MediaDiskCache.put(this@ChatActivity, scope, m.id, "image_data", it)
                    }
            } ?: return@launch
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@launch
            val iv = ImageView(this@ChatActivity).apply {
                setImageBitmap(bmp); adjustViewBounds = true
            }
            // Пользователь прямо попросил "увеличить и уменьшить фотки на
            // предосмотре... двумя пальцами жест" — раньше просмотр был
            // статичным, без какого-либо масштабирования.
            com.pismo.messenger.util.PinchZoom.attach(iv)
            AlertDialog.Builder(this@ChatActivity).setView(iv).show()
        }
    }

    /**
     * Обычное (не-кружок) видео-сообщение — старый путь через video_data,
     * оставлен ТОЛЬКО ради уже существующих в БД сообщений, отправленных до
     * этого фикса (см. attachFile() — новые обычные видео теперь идут как
     * AttachKind.FILE/file_data, как на десктопе). isPsmoVideo() — защита от
     * того, чтобы случайно попытаться проиграть настоящий кружок этим путём.
     */
    private fun playVideoInApp(m: Message) {
        lifecycleScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    Repository.getAttachment(isGroup, m.id, "video_data")
                } ?: return@launch
                if (m.isCircle || com.pismo.messenger.util.PsmoVideoCodec.isPsmoVideo(bytes)) return@launch
                openVideoPlayerSheet(bytes)
            } catch (e: Exception) {
                toast("Не удалось воспроизвести: ${e.message}")
            }
        }
    }

    // ── встроенный ПОЛНОЭКРАННЫЙ видео-плеер (Media3 ExoPlayer) ────
    // РАНЬШЕ обычное видео открывалось либо системным приложением (Intent.
    // ACTION_VIEW), либо примитивным TextureView без единого элемента
    // управления в AlertDialog, а затем — маленькой рамкой 220dp внизу экрана
    // со штатным Media3-контроллером. Пользователь уточнил, что имел в виду:
    // "снизу кнопки, а видео должно открываться в полный экран" — т.е. само
    // изображение видео должно занимать ВЕСЬ экран, а панель управления —
    // узкая полоса ПОВЕРХ него снизу (см. activity_chat.xml videoPlayerSheet:
    // теперь это FrameLayout на весь экран, PlayerView без штатного
    // контроллера, свой рисованный control bar по эскизу пользователя:
    // "▶/⏸ o---------------------- (0:00) ≡").
    private var videoPlayer: androidx.media3.exoplayer.ExoPlayer? = null
    private var videoProgressJob: Job? = null
    // Меню (≡) должно помнить выбранную скорость/зацикливание между
    // открытиями плеера в рамках одного экрана чата — иначе пользователь бы
    // каждый раз заново включал 2x на новое видео.
    private var videoSpeed: Float = 1f
    private var videoLoop: Boolean = false

    private fun openVideoPlayerSheet(bytes: ByteArray) {
        closeVideoPlayerSheet()
        val tmp = java.io.File(cacheDir, "vid_play_${System.currentTimeMillis()}.mp4")
        tmp.writeBytes(bytes)

        val exo = androidx.media3.exoplayer.ExoPlayer.Builder(this).build()
        videoPlayer = exo
        b.videoPlayerView.player = exo
        exo.setMediaItem(androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(tmp)))
        exo.repeatMode = if (videoLoop) androidx.media3.common.Player.REPEAT_MODE_ONE
        else androidx.media3.common.Player.REPEAT_MODE_OFF
        exo.playbackParameters = androidx.media3.common.PlaybackParameters(videoSpeed)
        exo.prepare()
        exo.playWhenReady = true
        b.videoPlayerSheet.visibility = View.VISIBLE
        b.btnCloseVideoPlayer.setOnClickListener { closeVideoPlayerSheet() }

        // Pinch-to-zoom применяется ТОЛЬКО к videoPlayerView (самой картинке
        // видео) — раньше zoom вешался на весь videoPlayerSheet (включая
        // control bar и крестик закрытия), поэтому при увеличении "уезжали"
        // и кнопки управления вместе с видео. Пользователь прямо попросил:
        // "приближение должно приближать видео, а не плеер и всё остальное".
        com.pismo.messenger.util.PinchZoom.attach(b.videoPlayerView)
        b.videoPlayerView.scaleX = 1f
        b.videoPlayerView.scaleY = 1f

        setupVideoControls(exo)
        setupVideoGestures(exo)
    }

    /** Свой control bar внизу поверх видео — play/pause, seek-полоса,
     *  таймер, меню (≡) со скоростью/зацикливанием. Штатный PlayerView-
     *  controller отключён (app:use_controller="false" в layout), т.к. его
     *  нельзя было растянуть на всю ширину экрана без рамки вокруг видео. */
    private fun setupVideoControls(exo: androidx.media3.exoplayer.ExoPlayer) {
        fun updatePlayPauseIcon() {
            b.btnVideoPlayPause.setImageResource(if (exo.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        }
        updatePlayPauseIcon()
        b.btnVideoPlayPause.setOnClickListener {
            if (exo.isPlaying) exo.pause() else exo.play()
            updatePlayPauseIcon()
        }

        // Пользователь тащит ползунок сам — не даём фоновому обновлению
        // прогресса (videoProgressJob) дёргать SeekBar под пальцем.
        var userSeeking = false
        b.videoSeekBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) b.tvVideoTime.text = formatMs(exo.duration.let { d -> if (d > 0) progress * d / 1000 else 0 })
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {
                userSeeking = false
                val dur = exo.duration
                if (dur > 0) exo.seekTo(sb.progress * dur / 1000)
            }
        })

        b.btnVideoMenu.setOnClickListener { showVideoSpeedMenu(exo) }

        // Обновляем seek-полосу и таймер раз в 300мс, пока лист открыт —
        // ExoPlayer сам не шлёт колбэк "тик прогресса", нужно опрашивать.
        videoProgressJob?.cancel()
        videoProgressJob = lifecycleScope.launch {
            while (isActive) {
                if (!userSeeking) {
                    val dur = exo.duration
                    if (dur > 0) {
                        b.videoSeekBar.progress = ((exo.currentPosition * 1000) / dur).toInt().coerceIn(0, 1000)
                        b.tvVideoTime.text = formatMs(exo.currentPosition)
                    }
                    updatePlayPauseIcon()
                }
                delay(300)
            }
        }
    }

    /** Меню (≡): скорость воспроизведения (0.5x/1x/1.5x/2x) + зациклить —
     *  пользователь попросил вложить в бургер-меню "скорость и ещё что-то",
     *  зацикливание — самый очевидный второй пункт для короткого видео. */
    private fun showVideoSpeedMenu(exo: androidx.media3.exoplayer.ExoPlayer) {
        val speeds = listOf(0.5f, 1f, 1.5f, 2f)
        val items = speeds.map { "Скорость ${it}x" + if (it == videoSpeed) " ✓" else "" } +
            listOf(if (videoLoop) "☑ Повтор видео" else "☐ Повтор видео")
        com.pismo.messenger.util.ContextMenu.show(b.btnVideoMenu, items) { i ->
            if (i < speeds.size) {
                videoSpeed = speeds[i]
                exo.playbackParameters = androidx.media3.common.PlaybackParameters(videoSpeed)
            } else {
                videoLoop = !videoLoop
                exo.repeatMode = if (videoLoop) androidx.media3.common.Player.REPEAT_MODE_ONE
                else androidx.media3.common.Player.REPEAT_MODE_OFF
            }
        }
    }

    /**
     * Двойной тап по левой/правой половине видео — перемотка на 5 секунд
     * назад/вперёд. РАНЬШЕ такой перемотки не было вовсе (только штатный
     * drag по seek-полосе); пользователь прямо попросил "промотать дальше
     * 5 сек и 5 секунд назад двойным нажатием, а не кнопками" (как в
     * YouTube/большинстве видео-плееров). Одиночный тап — play/pause (самый
     * ожидаемый жест поверх видео). Оверлей videoGestureOverlay лежит НАД
     * PlayerView, но ПОД control bar (см. порядок view в layout), поэтому
     * не перехватывает нажатия на кнопки/seek-полосу внизу.
     */
    private fun setupVideoGestures(exo: androidx.media3.exoplayer.ExoPlayer) {
        val gestureDetector = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                if (exo.isPlaying) exo.pause() else exo.play()
                b.btnVideoPlayPause.setImageResource(if (exo.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
                return true
            }
            override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                val isRightHalf = e.x > b.videoGestureOverlay.width / 2f
                val delta = if (isRightHalf) 5_000L else -5_000L
                val newPos = (exo.currentPosition + delta).coerceIn(0L, exo.duration.coerceAtLeast(0L))
                exo.seekTo(newPos)
                toast(if (isRightHalf) "+5 сек" else "-5 сек")
                return true
            }
        })
        b.videoGestureOverlay.setOnTouchListener { _, event -> gestureDetector.onTouchEvent(event); true }
    }

    private fun formatMs(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        return "${totalSec / 60}:${"%02d".format(totalSec % 60)}"
    }

    private fun closeVideoPlayerSheet() {
        videoProgressJob?.cancel(); videoProgressJob = null
        videoPlayer?.release()
        videoPlayer = null
        b.videoPlayerView.player = null
        b.videoGestureOverlay.setOnTouchListener(null)
        b.videoPlayerSheet.visibility = View.GONE
        // Сбрасываем масштаб к следующему открытию — иначе новое видео
        // открылось бы уже приближенным с прошлого раза.
        b.videoPlayerView.scaleX = 1f
        b.videoPlayerView.scaleY = 1f
    }

    // ── видео-кружки: воспроизведение ПРЯМО в пузыре чата ─────────
    // (как VideoCirclePlayer в десктоп-клиенте) — клик по кружку ставит/снимает
    // с паузы; одновременно играет только один кружок во всём открытом чате.
    private val circleThumbCache = LruCache<Int, Bitmap>(40)
    private var playingCircleMsgId: Int = -1
    private var circleFrameJob: Job? = null
    private var circleAudioPlayer: MediaPlayer? = null
    private var circleDecodeCache: com.pismo.messenger.util.PsmoVideoCodec.DecodedVideo? = null

    /** Быстрое превью (первый кадр без декодирования всех кадров) + длительность. */
    private fun loadCircleThumbnail(m: Message, iv: ImageView, tvDuration: android.widget.TextView) {
        circleThumbCache.get(m.id)?.let { iv.setImageBitmap(it); return }
        iv.setImageDrawable(null)
        tvDuration.text = "…"
        val scope = if (isGroup) "group" else "dm"
        lifecycleScope.launch {
            val thumb = withContext(Dispatchers.IO) {
                // Дисковый кеш байтов кружка — та же идея, что и для картинок
                // (см. loadImageInto): видео-кружки тоже жаловались на
                // "долго грузит", а video_data — самый тяжёлый blob в чате.
                val cached = MediaDiskCache.get(this@ChatActivity, scope, m.id, "video_data")
                val bytes = cached ?: Repository.getAttachment(isGroup, m.id, "video_data")?.also {
                    MediaDiskCache.put(this@ChatActivity, scope, m.id, "video_data", it)
                } ?: return@withContext null
                runCatching { com.pismo.messenger.util.PsmoVideoCodec.peekThumbnail(bytes) }.getOrNull()
            }
            if (thumb?.firstFrame != null) {
                circleThumbCache.put(m.id, thumb.firstFrame)
                iv.setImageBitmap(thumb.firstFrame)
            }
            val sec = thumb?.durationSeconds ?: 0
            tvDuration.text = "${sec / 60}:${"%02d".format(sec % 60)}"
        }
    }

    /** Play/pause кружка внутри пузыря. Останавливает ранее игравший кружок (если был). */
    private fun toggleCirclePlayback(m: Message, iv: ImageView, tvPlayIcon: android.widget.TextView) {
        if (playingCircleMsgId == m.id) {
            stopCirclePlayback()
            tvPlayIcon.text = "▶"
            tvPlayIcon.visibility = View.VISIBLE
            return
        }
        stopCirclePlayback()
        playingCircleMsgId = m.id
        adapter.playingCircleId = m.id
        // Пока видео реально играет — иконку прячем целиком (не просто меняем
        // на "⏸"), чтобы было видно САМО ВИДЕО в кружке, а не значок поверх
        // него на весь круг (см. комментарий в MessageAdapter.onBindViewHolder).
        tvPlayIcon.visibility = View.GONE

        lifecycleScope.launch {
            val scope = if (isGroup) "group" else "dm"
            val bytes = withContext(Dispatchers.IO) {
                // Тот же дисковый кеш, что и для превью (loadCircleThumbnail) —
                // если превью уже подгружало этот кружок, повторное
                // воспроизведение больше не лезет в сеть за тем же blob'ом.
                MediaDiskCache.get(this@ChatActivity, scope, m.id, "video_data")
                    ?: Repository.getAttachment(isGroup, m.id, "video_data")?.also {
                        MediaDiskCache.put(this@ChatActivity, scope, m.id, "video_data", it)
                    }
            }
            if (bytes == null) { toast("Не удалось загрузить кружок"); resetCircleUi(tvPlayIcon); return@launch }

            val decoded = withContext(Dispatchers.IO) {
                runCatching { com.pismo.messenger.util.PsmoVideoCodec.decode(bytes) }.getOrNull()
            }
            if (decoded == null || decoded.frames.isEmpty() || playingCircleMsgId != m.id) {
                if (playingCircleMsgId == m.id) { toast("Не удалось декодировать видео-кружок"); resetCircleUi(tvPlayIcon) }
                return@launch
            }
            circleDecodeCache = decoded

            if (decoded.audioWav.isNotEmpty()) {
                try {
                    val tmp = java.io.File(cacheDir, "circle_audio_playing.wav")
                    withContext(Dispatchers.IO) { tmp.writeBytes(decoded.audioWav) }
                    circleAudioPlayer = MediaPlayer().apply {
                        setDataSource(tmp.absolutePath)
                        setOnPreparedListener { it.start() }
                        setOnCompletionListener { /* видео тоже закончится по кадрам */ }
                        prepare()
                    }
                } catch (_: Exception) { /* проигрываем без звука */ }
            }

            circleFrameJob = lifecycleScope.launch {
                var idx = 0
                val intervalMs = if (decoded.fps > 0) 1000L / decoded.fps else 125L
                while (isActive && playingCircleMsgId == m.id) {
                    iv.setImageBitmap(decoded.frames[idx])
                    idx++
                    if (idx >= decoded.frames.size) {
                        // Кружок целиком проигран — останавливаемся (без зацикливания,
                        // как обычное голосовое/видео сообщение).
                        withContext(Dispatchers.Main) {
                            stopCirclePlayback()
                            tvPlayIcon.text = "▶"
                            tvPlayIcon.visibility = View.VISIBLE
                        }
                        break
                    }
                    delay(intervalMs)
                }
            }
        }
    }

    private fun resetCircleUi(tvPlayIcon: android.widget.TextView) {
        tvPlayIcon.text = "▶"
        tvPlayIcon.visibility = View.VISIBLE
        if (playingCircleMsgId != -1) playingCircleMsgId = -1
    }

    private fun stopCirclePlayback() {
        playingCircleMsgId = -1
        adapter.playingCircleId = -1
        circleFrameJob?.cancel(); circleFrameJob = null
        try { circleAudioPlayer?.release() } catch (_: Exception) {}
        circleAudioPlayer = null
        circleDecodeCache = null
    }

    private val circleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val path = res.data?.getStringExtra(CircleRecordActivity.RESULT_PATH) ?: return@registerForActivityResult
        val sec = res.data?.getIntExtra(CircleRecordActivity.RESULT_SECONDS, 0) ?: 0
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching { java.io.File(path).readBytes() }.getOrNull() }
            if (bytes == null) { toast("Не удалось прочитать кружок"); return@launch }
            pendingImage = null
            pendingFile = bytes
            pendingKind = AttachKind.VIDEO
            pendingFileName = "circle_${sec}.pvid"
            showAttachPreview("⭕ Видео-кружок ${sec} сек", null)
        }
    }

    private fun recordCircle() {
        circleLauncher.launch(Intent(this, CircleRecordActivity::class.java))
    }

    private fun openExternal(m: Message, column: String, fileName: String) {
        lifecycleScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    Repository.getAttachment(isGroup, m.id, column)
                } ?: return@launch
                val dir = File(cacheDir, "attachments").apply { mkdirs() }
                val out = File(dir, fileName)
                withContext(Dispatchers.IO) { out.writeBytes(bytes) }
                val uri = FileProvider.getUriForFile(
                    this@ChatActivity, "$packageName.fileprovider", out
                )
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, contentResolver.getType(uri) ?: "*/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, fileName))
            } catch (e: Exception) {
                toast("Не удалось открыть: ${e.message}")
            }
        }
    }

    /**
     * ДВА уровня кеша картинок — по жалобе "у чатов нету кэша чаты долго
     * грузит а имменно картинки". Уровень 1 (imageCache, LruCache в
     * памяти) — как и раньше, мгновенный повторный скролл ТЕКУЩЕЙ открытой
     * Activity. Уровень 2 (MediaDiskCache, НОВОЕ) — байты на диске,
     * переживают закрытие/переоткрытие чата и перезапуск процесса, поэтому
     * при повторном входе в тот же диалог картинки показываются мгновенно
     * БЕЗ похода в сеть за MySQL-блобом. Скачивание из БД происходит только
     * один раз на каждое сообщение с картинкой, а не при каждом открытии чата.
     */
    private fun loadImageInto(m: Message, iv: ImageView) {
        imageCache.get(m.id)?.let { iv.setImageBitmap(it); return }
        iv.setImageDrawable(null)
        val scope = if (isGroup) "group" else "dm"
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                val cached = MediaDiskCache.get(this@ChatActivity, scope, m.id, "image_data")
                val bytes = cached ?: Repository.getAttachment(isGroup, m.id, "image_data")?.also {
                    MediaDiskCache.put(this@ChatActivity, scope, m.id, "image_data", it)
                } ?: return@withContext null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
            if (bmp != null) {
                imageCache.put(m.id, bmp)
                // вью могла переиспользоваться — проверяем тег не нужен, ставим как есть
                iv.setImageBitmap(bmp)
            }
        }
    }

    // ── звонки ──────────────────────────────────────────────────
    // Звонок всегда стартует голосом (без камеры) — включить видео можно
    // прямо во время разговора на экране звонка (см. комментарий выше).
    private fun startCall() {
        val i = Intent(this, CallActivity::class.java).apply {
            putExtra(CallActivity.EXTRA_PEER_ID, peerId)
            putExtra(CallActivity.EXTRA_PEER_NAME, title)
            putExtra(CallActivity.EXTRA_VIDEO, false)
            putExtra(CallActivity.EXTRA_OUTGOING, true)
        }
        startActivity(i)
    }

    private fun openGroupInfo() {
        val i = Intent(this, GroupMembersActivity::class.java).apply {
            putExtra(GroupMembersActivity.EXTRA_GROUP_ID, peerId)
            putExtra(GroupMembersActivity.EXTRA_GROUP_NAME, title)
        }
        startActivity(i)
    }

    // ── утилиты файлов ──────────────────────────────────────────
    private data class FileData(val bytes: ByteArray, val name: String, val mime: String?)

    private fun readFile(uri: Uri): FileData {
        val mime = contentResolver.getType(uri)
        var name = "file"
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
        }
        val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        return FileData(bytes, name, mime)
    }

    private fun compressImage(uri: Uri): ByteArray {
        contentResolver.openInputStream(uri).use { input ->
            val original = BitmapFactory.decodeStream(input)
                ?: throw IllegalStateException("decode failed")
            val maxSide = 1280
            val scale = minOf(1f, maxSide.toFloat() / maxOf(original.width, original.height))
            val bmp = if (scale < 1f) Bitmap.createScaledBitmap(
                original, (original.width * scale).toInt(), (original.height * scale).toInt(), true
            ) else original
            return ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                out.toByteArray()
            }
        }
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
