package com.pismo.messenger.ui

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityChangePasswordBinding
import kotlinx.coroutines.launch

class ChangePasswordActivity : AppCompatActivity() {

    private lateinit var b: ActivityChangePasswordBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityChangePasswordBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.tvBack.setOnClickListener { finish() }
        b.btnSave.setOnClickListener { save() }
    }

    private fun save() {
        val old = b.etOld.text.toString()
        val new = b.etNew.text.toString()
        val confirm = b.etConfirm.text.toString()
        when {
            old.isBlank() || new.isBlank() -> return err("Заполните все поля.")
            new.length < 8 -> return err("Новый пароль минимум 8 символов.")
            new != confirm -> return err("Пароли не совпадают.")
        }
        b.btnSave.isEnabled = false
        lifecycleScope.launch {
            val error = runCatching { Repository.changePassword(Session.userId, old, new) }
                .getOrElse { "Ошибка БД: ${it.message}" }
            if (error == null) {
                Toast.makeText(this@ChangePasswordActivity, "Пароль изменён", Toast.LENGTH_SHORT).show()
                finish()
            } else {
                err(error); b.btnSave.isEnabled = true
            }
        }
    }

    private fun err(msg: String) {
        b.tvError.text = msg
        b.tvError.visibility = View.VISIBLE
    }
}
