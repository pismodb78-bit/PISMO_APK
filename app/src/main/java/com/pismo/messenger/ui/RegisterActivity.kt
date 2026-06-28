package com.pismo.messenger.ui

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.data.Repository
import com.pismo.messenger.databinding.ActivityRegisterBinding
import kotlinx.coroutines.launch

class RegisterActivity : AppCompatActivity() {

    private lateinit var b: ActivityRegisterBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityRegisterBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.btnRegister.setOnClickListener { doRegister() }
    }

    private fun doRegister() {
        val name = b.etName.text.toString().trim()
        val surname = b.etSurname.text.toString().trim()
        val login = b.etLogin.text.toString().trim()
        val pass = b.etPassword.text.toString()

        when {
            name.isBlank() || surname.isBlank() || login.isBlank() || pass.isBlank() ->
                return showError("Заполните все поля!")
            login.equals("admin", ignoreCase = true) ->
                return showError("Этот логин зарезервирован.")
            pass.length < 8 ->
                return showError("Пароль минимум 8 символов.")
            pass == "12345678" || pass == "87654321" ->
                return showError("Пароль слишком предсказуем!")
        }

        setLoading(true)
        lifecycleScope.launch {
            try {
                val err = Repository.register(name, surname, login, pass)
                if (err != null) {
                    showError(err)
                } else {
                    Toast.makeText(this@RegisterActivity,
                        "Аккаунт создан! Теперь войдите.", Toast.LENGTH_LONG).show()
                    finish()
                }
            } catch (e: Exception) {
                showError("Ошибка БД: ${e.message}")
            } finally {
                setLoading(false)
            }
        }
    }

    private fun setLoading(loading: Boolean) {
        b.progress.visibility = if (loading) View.VISIBLE else View.GONE
        b.btnRegister.isEnabled = !loading
    }

    private fun showError(msg: String) {
        b.tvError.text = msg
        b.tvError.visibility = View.VISIBLE
    }
}
