package com.pismo.messenger.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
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
    private var pollingJob: Job? = null
    private var pendingImage: ByteArray? = null

    private val pickImage = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? -> if (uri != null) attachImage(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityChatBinding.inflate(layoutInflater)
        setContentView(b.root)

        peerId = intent.getIntExtra(EXTRA_ID, 0)
        isGroup = intent.getBooleanExtra(EXTRA_IS_GROUP, false)
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Чат"
        b.tvTitle.text = if (isGroup) "👥 $title" else title

        adapter = MessageAdapter(myId = Session.userId, showSenderNames = isGroup)
        b.rvMessages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        b.rvMessages.adapter = adapter

        b.tvBack.setOnClickListener { finish() }
        b.btnSend.setOnClickListener { sendMessage() }
        b.btnAttach.setOnClickListener { pickImage.launch("image/*") }
    }

    override fun onResume() {
        super.onResume()
        startPolling()
    }

    override fun onPause() {
        super.onPause()
        pollingJob?.cancel()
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
                Repository.loadDirectMessages(Session.userId, peerId)

            val wasEmpty = adapter.isEmpty()
            adapter.submit(msgs)
            if (msgs.isNotEmpty() && (wasEmpty || !b.rvMessages.canScrollVertically(1))) {
                b.rvMessages.scrollToPosition(msgs.size - 1)
            }
            if (!isGroup) Repository.markRead(Session.userId, peerId)
        } catch (e: Exception) {
            // молча — следующий тик попробует снова
        }
    }

    private fun sendMessage() {
        val text = b.etMessage.text.toString().trim()
        val img = pendingImage
        if (text.isBlank() && img == null) return

        b.etMessage.setText("")
        pendingImage = null
        b.btnAttach.alpha = 1f

        lifecycleScope.launch {
            try {
                if (isGroup)
                    Repository.sendGroup(peerId, Session.userId, text, img)
                else
                    Repository.sendDirect(Session.userId, peerId, text, img)
                refresh()
            } catch (e: Exception) {
                Toast.makeText(this@ChatActivity,
                    "Ошибка отправки: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun attachImage(uri: Uri) {
        lifecycleScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { compressImage(uri) }
                pendingImage = bytes
                b.btnAttach.alpha = 0.4f
                Toast.makeText(this@ChatActivity,
                    "Фото прикреплено — нажмите ➤", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@ChatActivity,
                    "Не удалось прикрепить фото: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Сжимает выбранное изображение до разумного размера для хранения в BLOB. */
    private fun compressImage(uri: Uri): ByteArray {
        contentResolver.openInputStream(uri).use { input ->
            val original = BitmapFactory.decodeStream(input)
                ?: throw IllegalStateException("decode failed")
            val maxSide = 1280
            val scale = minOf(
                1f,
                maxSide.toFloat() / maxOf(original.width, original.height)
            )
            val bmp = if (scale < 1f) Bitmap.createScaledBitmap(
                original,
                (original.width * scale).toInt(),
                (original.height * scale).toInt(),
                true
            ) else original
            return ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                out.toByteArray()
            }
        }
    }
}
