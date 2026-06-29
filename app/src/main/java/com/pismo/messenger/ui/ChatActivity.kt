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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.util.MediaRec
import androidx.recyclerview.widget.LinearLayoutManager
import com.pismo.messenger.data.AttachKind
import com.pismo.messenger.data.Message
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityChatBinding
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

    private var pendingImage: ByteArray? = null
    private var pendingFile: ByteArray? = null
    private var pendingFileName: String? = null
    private var pendingKind: AttachKind = AttachKind.NONE

    private var replyToId: Int = -1
    private var editingId: Int = -1

    private val imageCache = LruCache<Int, Bitmap>(40)

    private val recorder = MediaRec()
    private var isRecording = false
    private var recordTimerJob: Job? = null
    private var player: MediaPlayer? = null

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
        b.tvTitle.text = if (isGroup) "👥 $title" else title

        adapter = MessageAdapter(
            myId = Session.effectiveId,
            showSenderNames = isGroup,
            onAction = ::showMessageActions,
            onAttachmentClick = ::openAttachment,
            loadImageInto = ::loadImageInto
        )
        b.rvMessages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        b.rvMessages.adapter = adapter

        b.tvBack.setOnClickListener { finish() }
        b.btnSend.setOnClickListener { onSend() }
        b.btnAttach.setOnClickListener { showAttachMenu() }
        b.btnCancelReply.setOnClickListener { clearReplyEdit() }
        b.btnCancelAttach.setOnClickListener {
            if (isRecording) cancelRecording() else clearAttachments()
        }
        b.btnMic.setOnClickListener { toggleRecording() }
        b.btnCircle.setOnClickListener { recordCircle() }

        // звонки только для личных чатов
        if (isGroup) {
            b.btnCall.visibility = View.GONE
            b.btnVideoCall.visibility = View.GONE
            b.btnGroupInfo.setOnClickListener { openGroupInfo() }
        } else {
            b.btnGroupInfo.visibility = View.GONE
            b.btnCall.setOnClickListener { startCall(false) }
            b.btnVideoCall.setOnClickListener { startCall(true) }
        }
    }

    override fun onResume() {
        super.onResume()
        startPolling()
    }

    override fun onPause() {
        super.onPause()
        pollingJob?.cancel()
        if (isRecording) cancelRecording()
        player?.release(); player = null
    }

    private fun startPolling() {
        pollingJob?.cancel()
        pollingJob = lifecycleScope.launch {
            while (isActive) {
                refresh()
                delay(2000)
            }
        }
    }

    private suspend fun refresh() {
        try {
            val msgs: List<Message> = if (isGroup)
                Repository.loadGroupMessages(peerId)
            else
                Repository.loadDirectMessages(Session.effectiveId, peerId)

            val wasEmpty = adapter.isEmpty()
            val atBottom = !b.rvMessages.canScrollVertically(1)
            adapter.submit(msgs)
            if (msgs.isNotEmpty() && (wasEmpty || atBottom)) {
                b.rvMessages.scrollToPosition(msgs.size - 1)
            }
            if (!isGroup) Repository.markRead(Session.effectiveId, peerId)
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
            clearReplyEdit()
            b.etMessage.setText("")
            lifecycleScope.launch {
                runCatching { Repository.editMessage(isGroup, id, text) }
                    .onFailure { toast("Ошибка редактирования: ${it.message}") }
                refresh()
            }
            return
        }

        val img = pendingImage
        val file = pendingFile
        if (text.isBlank() && img == null && file == null) return

        val rid = replyToId
        val fname = pendingFileName
        val kind = pendingKind
        b.etMessage.setText("")
        clearAttachments()
        clearReplyEdit()

        lifecycleScope.launch {
            try {
                val audio = if (kind == AttachKind.AUDIO) file else null
                val video = if (kind == AttachKind.VIDEO) file else null
                val generic = if (kind == AttachKind.FILE) file else null
                if (isGroup)
                    Repository.sendGroup(peerId, Session.effectiveId, text, img, audio, video, generic, fname, rid)
                else
                    Repository.sendDirect(Session.effectiveId, peerId, text, img, audio, video, generic, fname, rid)
                refresh()
            } catch (e: Exception) {
                toast("Ошибка отправки: ${e.message}")
            }
        }
    }

    // ── контекстное меню сообщения ──────────────────────────────
    private fun showMessageActions(m: Message, anchor: View) {
        val mine = m.isMine(Session.effectiveId)
        val actions = buildList {
            add("Ответить")
            if (m.text.isNotBlank()) add("Копировать")
            add("Переслать")
            if (mine) { add("Редактировать"); add("Удалить") }
        }
        AlertDialog.Builder(this)
            .setItems(actions.toTypedArray()) { _, i ->
                when (actions[i]) {
                    "Ответить" -> startReply(m)
                    "Копировать" -> copyText(m.text)
                    "Переслать" -> forwardMessage(m)
                    "Редактировать" -> startEdit(m)
                    "Удалить" -> confirmDelete(m)
                }
            }
            .show()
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

    private fun forwardMessage(m: Message) {
        lifecycleScope.launch {
            val convs = runCatching {
                Repository.loadConversations(Session.effectiveId, Session.isAdmin)
            }.getOrDefault(emptyList())
            if (convs.isEmpty()) { toast("Некуда переслать"); return@launch }
            val titles = convs.map { if (it.isGroup) "👥 ${it.title}" else it.title }.toTypedArray()
            AlertDialog.Builder(this@ChatActivity)
                .setTitle("Переслать кому")
                .setItems(titles) { _, i ->
                    val target = convs[i]
                    lifecycleScope.launch {
                        try {
                            val img = if (m.attach == AttachKind.IMAGE)
                                Repository.getAttachment(isGroup, m.id, "image_data") else null
                            val fwdText = if (m.text.isNotBlank()) m.text else ""
                            if (target.isGroup)
                                Repository.sendGroup(target.id, Session.effectiveId, fwdText, img)
                            else
                                Repository.sendDirect(Session.effectiveId, target.id, fwdText, img)
                            toast("Переслано")
                        } catch (e: Exception) {
                            toast("Ошибка пересылки: ${e.message}")
                        }
                    }
                }
                .show()
        }
    }

    private fun copyText(text: String) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("message", text))
        toast("Скопировано")
    }

    // ── вложения ────────────────────────────────────────────────
    private fun showAttachMenu() {
        AlertDialog.Builder(this)
            .setItems(arrayOf("📷 Фото", "📎 Файл")) { _, i ->
                if (i == 0) pickImage.launch("image/*") else pickFile.launch("*/*")
            }
            .show()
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
                pendingKind = when {
                    mime?.startsWith("audio") == true -> AttachKind.AUDIO
                    mime?.startsWith("video") == true -> AttachKind.VIDEO
                    mime?.startsWith("image") == true -> AttachKind.IMAGE.also { pendingImage = bytes; pendingFile = null }
                    else -> AttachKind.FILE
                }
                val label = when (pendingKind) {
                    AttachKind.AUDIO -> "🎵 $name"
                    AttachKind.VIDEO -> "🎬 $name"
                    AttachKind.IMAGE -> "🖼 $name"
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

    private fun openAttachment(m: Message) {
        when (m.attach) {
            AttachKind.IMAGE -> showFullImage(m)
            AttachKind.AUDIO -> playAudioInApp(m)
            AttachKind.VIDEO -> playVideoInApp(m)
            AttachKind.FILE -> openExternal(m, "file_data", m.fileName ?: "file_${m.id}")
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
        b.btnMic.alpha = 0.4f
        b.attachBar.visibility = View.VISIBLE
        b.ivAttachPreview.visibility = View.GONE
        recordTimerJob = lifecycleScope.launch {
            while (isActive && isRecording) {
                val sec = ((System.currentTimeMillis() - recorder.startMs) / 1000).toInt()
                b.tvAttachName.text = "🔴 Запись… ${sec / 60}:${"%02d".format(sec % 60)}"
                delay(500)
            }
        }
    }

    private fun stopRecordingAndAttach() {
        recordTimerJob?.cancel()
        isRecording = false
        b.btnMic.alpha = 1f
        val sec = recorder.stop()
        val file = recorder.outputFile
        if (file == null || sec < 0) { clearAttachments(); return }
        val bytes = runCatching { file.readBytes() }.getOrNull()
        if (bytes == null) { clearAttachments(); return }
        pendingImage = null
        pendingFile = bytes
        pendingKind = AttachKind.AUDIO
        pendingFileName = "voice_${sec}.m4a"
        showAttachPreview("🎵 Голосовое ${sec} сек", null)
    }

    private fun cancelRecording() {
        recordTimerJob?.cancel()
        isRecording = false
        b.btnMic.alpha = 1f
        recorder.cancel()
        clearAttachments()
    }

    private fun playAudioInApp(m: Message) {
        lifecycleScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    Repository.getAttachment(isGroup, m.id, "audio_data")
                } ?: return@launch
                val tmp = java.io.File(cacheDir, "play_${m.id}.m4a")
                withContext(Dispatchers.IO) { tmp.writeBytes(bytes) }
                player?.release()
                player = MediaPlayer().apply {
                    setDataSource(tmp.absolutePath)
                    setOnCompletionListener { it.release(); if (player === it) player = null }
                    prepare(); start()
                }
                toast("▶ Воспроизведение…")
            } catch (e: Exception) {
                toast("Не удалось воспроизвести: ${e.message}")
            }
        }
    }

    private fun showFullImage(m: Message) {
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                Repository.getAttachment(isGroup, m.id, "image_data")
            } ?: return@launch
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@launch
            val iv = ImageView(this@ChatActivity).apply {
                setImageBitmap(bmp); adjustViewBounds = true
            }
            AlertDialog.Builder(this@ChatActivity).setView(iv).show()
        }
    }

    private fun playVideoInApp(m: Message) {
        val circle = m.fileName?.startsWith("circle") == true
        lifecycleScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    Repository.getAttachment(isGroup, m.id, "video_data")
                } ?: return@launch
                val tmp = java.io.File(cacheDir, "vid_${m.id}.mp4")
                withContext(Dispatchers.IO) { tmp.writeBytes(bytes) }

                val size = (resources.displayMetrics.density * if (circle) 280 else 320).toInt()
                val texture = android.view.TextureView(this@ChatActivity)
                if (circle) {
                    texture.clipToOutline = true
                    texture.outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: View, o: android.graphics.Outline) =
                            o.setOval(0, 0, v.width, v.height)
                    }
                }
                var mp: MediaPlayer? = null
                texture.surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                        mp = MediaPlayer().apply {
                            setDataSource(tmp.absolutePath)
                            setSurface(android.view.Surface(st))
                            isLooping = circle
                            setOnPreparedListener { it.start() }
                            prepare()
                        }
                    }
                    override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
                    override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                        mp?.release(); mp = null; return true
                    }
                }
                val container = android.widget.FrameLayout(this@ChatActivity)
                container.addView(texture, android.widget.FrameLayout.LayoutParams(size, size).apply {
                    gravity = android.view.Gravity.CENTER
                })
                AlertDialog.Builder(this@ChatActivity)
                    .setView(container)
                    .setOnDismissListener { mp?.release(); mp = null }
                    .show()
            } catch (e: Exception) {
                toast("Не удалось воспроизвести: ${e.message}")
            }
        }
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
            pendingFileName = "circle_${sec}.mp4"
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

    private fun loadImageInto(m: Message, iv: ImageView) {
        imageCache.get(m.id)?.let { iv.setImageBitmap(it); return }
        iv.setImageDrawable(null)
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                val bytes = Repository.getAttachment(isGroup, m.id, "image_data") ?: return@withContext null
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
    private fun startCall(withVideo: Boolean) {
        val i = Intent(this, CallActivity::class.java).apply {
            putExtra(CallActivity.EXTRA_PEER_ID, peerId)
            putExtra(CallActivity.EXTRA_PEER_NAME, title)
            putExtra(CallActivity.EXTRA_VIDEO, withVideo)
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
