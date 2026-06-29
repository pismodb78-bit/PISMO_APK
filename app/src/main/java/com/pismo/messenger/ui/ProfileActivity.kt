package com.pismo.messenger.ui

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityProfileBinding
import com.pismo.messenger.util.Avatars
import kotlinx.coroutines.launch

class ProfileActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_USER_ID = "user_id"
    }

    private lateinit var b: ActivityProfileBinding
    private var userId = 0
    private var isSelf = false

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
            Avatars.apply(b.tvAvatar, u.displayName, u.id)
        }
    }

    private fun save() {
        val name = b.etName.text.toString().trim()
        val surname = b.etSurname.text.toString().trim()
        if (name.isBlank()) { toast("Введите имя"); return }
        lifecycleScope.launch {
            runCatching { Repository.updateProfile(userId, name, surname) }
                .onSuccess {
                    if (isSelf) Session.userName = "$name $surname".trim()
                    toast("Профиль обновлён"); finish()
                }
                .onFailure { toast("Ошибка: ${it.message}") }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
