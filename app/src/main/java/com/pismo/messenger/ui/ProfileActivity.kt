package com.pismo.messenger.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.data.DmPrivacy
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityProfileBinding
import com.pismo.messenger.util.AvatarLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class ProfileActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_USER_ID = "user_id"
    }

    private lateinit var b: ActivityProfileBinding
    private var userId = 0
    private var isSelf = false

    /**
     * Выбор фото для аватарки — ТОЛЬКО для своего профиля (isSelf), как и на
     * десктопе (UploadMyAvatar — там тоже нельзя менять чужой аватар).
     * РАНЬШЕ на Android аватарки вообще нельзя было ни посмотреть, ни
     * поменять — пользователь прямо просил "в бд есть аватарки и их можно
     * менять в профиле, нужно сделать это [и на телефоне]".
     */
    private val pickAvatar = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? -> if (uri != null) uploadAvatar(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityProfileBinding.inflate(layoutInflater)
        setContentView(b.root)

        userId = intent.getIntExtra(EXTRA_USER_ID, Session.userId)
        isSelf = userId == Session.userId

        b.tvBack.setOnClickListener { finish() }
        b.btnSave.setOnClickListener { save() }
        b.etName.isEnabled = isSelf
        b.etSurname.isEnabled = isSelf
        b.btnSave.visibility = if (isSelf) View.VISIBLE else View.GONE
        // Приватность ЛС — ПЕРЕНЕСЕНО из testapk, только для своего профиля.
        b.swDmFriendsOnly.visibility = if (isSelf) View.VISIBLE else View.GONE
        if (isSelf) {
            lifecycleScope.launch {
                val mode = runCatching { Repository.dmPrivacy(userId) }.getOrDefault(DmPrivacy.EVERYONE)
                b.swDmFriendsOnly.isChecked = mode == DmPrivacy.FRIENDS_ONLY
            }
        }
        // Клик по своей аватарке — выбор нового фото (как клик по аватарке
        // в шапке десктопа открывает OpenFileDialog в UploadMyAvatar).
        if (isSelf) b.tvAvatar.setOnClickListener { pickAvatar.launch("image/*") }

        load()
    }

    private fun load() {
        lifecycleScope.launch {
            val u = Repository.getUser(userId) ?: run { toast("Профиль не найден"); finish(); return@launch }
            b.etName.setText(u.name)
            b.etSurname.setText(u.surname)
            b.tvLogin.text = "@${u.login}"
            b.tvRole.text = when (u.role) {
                "admin" -> "Администратор"
                else -> "Преподаватель"
            }
            AvatarLoader.applyWithPhoto(b.tvAvatar, u.displayName, u.id)
        }
    }

    /**
     * Сжимает выбранное фото в квадрат 256×256 (центр-кроп) и PNG — точно как
     * десктопный UploadMyAvatar (MainForm.cs: `Math.Min(256, side)` + PNG),
     * чтобы формат аватарки в БД был одинаковым независимо от того, с какой
     * платформы её загрузили.
     */
    private fun uploadAvatar(uri: Uri) {
        lifecycleScope.launch {
            try {
                val png = withContext(Dispatchers.IO) {
                    val input = contentResolver.openInputStream(uri) ?: return@withContext null
                    val src = input.use { BitmapFactory.decodeStream(it) } ?: return@withContext null
                    val side = minOf(src.width, src.height)
                    val sx = (src.width - side) / 2
                    val sy = (src.height - side) / 2
                    val cropped = Bitmap.createBitmap(src, sx, sy, side, side)
                    val target = minOf(256, side)
                    val scaled = Bitmap.createScaledBitmap(cropped, target, target, true)
                    val out = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
                    out.toByteArray()
                } ?: run { toast("Не удалось прочитать изображение"); return@launch }

                val ok = Repository.setAvatar(userId, png)
                if (ok) {
                    AvatarLoader.invalidate(userId)
                    AvatarLoader.applyWithPhoto(b.tvAvatar, Session.effectiveName, userId)
                    toast("Аватар обновлён")
                } else {
                    toast("Не удалось сохранить аватар")
                }
            } catch (e: Exception) {
                toast("Ошибка: ${e.message}")
            }
        }
    }

    private fun save() {
        val name = b.etName.text.toString().trim()
        val surname = b.etSurname.text.toString().trim()
        if (name.isBlank()) { toast("Введите имя"); return }
        val privacy = if (b.swDmFriendsOnly.isChecked) DmPrivacy.FRIENDS_ONLY else DmPrivacy.EVERYONE
        lifecycleScope.launch {
            runCatching { Repository.updateProfile(userId, name, surname) }
                .onSuccess {
                    if (isSelf) {
                        Session.userName = "$name $surname".trim()
                        // ПЕРЕНЕСЕНО из testapk — сохраняем приватность ЛС вместе с профилем.
                        runCatching { Repository.setDmPrivacy(userId, privacy) }
                    }
                    toast("Профиль обновлён"); finish()
                }
                .onFailure { toast("Ошибка: ${it.message}") }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
