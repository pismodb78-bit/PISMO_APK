package com.pismo.messenger.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pismo.messenger.data.Prefs
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityLoginBinding
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {

    private lateinit var b: ActivityLoginBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.btnLogin.setOnClickListener { doLogin() }
        b.tvGoRegister.setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
        }

        // Подставляем сохранённые данные входа («запомнить меня»).
        val (savedLogin, savedPass, _) = Prefs.savedLogin(this)
        if (savedLogin.isNotBlank()) {
            b.etLogin.setText(savedLogin)
            b.etPassword.setText(savedPass)
        }
    }

    private fun doLogin() {
        val login = b.etLogin.text.toString().trim()
        val pass = b.etPassword.text.toString()
        if (login.isBlank() || pass.isBlank()) {
            showError("Заполните логин и пароль.")
            return
        }
        setLoading(true)
        lifecycleScope.launch {
            try {
                val user = Repository.login(login, pass)
                if (user == null) {
                    showError("Неверный логин или пароль.")
                } else {
                    Session.userId = user.id
                    Session.userName = user.displayName
                    Session.role = user.role
                    Prefs.saveLogin(this@LoginActivity, login, pass, true)
                    startActivity(Intent(this@LoginActivity, MainActivity::class.java))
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
        b.btnLogin.isEnabled = !loading
    }

    private fun showError(msg: String) {
        b.tvError.text = msg
        b.tvError.visibility = View.VISIBLE
    }
}
