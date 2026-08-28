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
import com.pismo.messenger.net.RealtimeClient
import com.pismo.messenger.push.PushTokenSync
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
        val (savedLogin, savedPass, remembered) = Prefs.savedLogin(this)
        if (savedLogin.isNotBlank()) {
            b.etLogin.setText(savedLogin)
            b.etPassword.setText(savedPass)
        }
        b.cbRemember.isChecked = remembered || savedLogin.isBlank()

        // Автовход: если пользователь ранее поставил "Запомнить меня" и данные
        // сохранены — сразу пробуем войти, не заставляя нажимать кнопку.
        if (remembered && savedLogin.isNotBlank() && savedPass.isNotBlank()) {
            doLogin(auto = true)
        }
    }

    private fun doLogin(auto: Boolean = false) {
        val login = b.etLogin.text.toString().trim()
        val pass = b.etPassword.text.toString()
        if (login.isBlank() || pass.isBlank()) {
            if (!auto) showError("Заполните логин и пароль.")
            return
        }
        val rememberMe = b.cbRemember.isChecked
        setLoading(true)
        lifecycleScope.launch {
            try {
                val user = Repository.login(login, pass)
                if (user == null) {
                    showError("Неверный логин или пароль.")
                } else {
                    Session.userId = user.id
                    Session.userName = user.displayName
                    Session.userLogin = user.login
                    Session.role = user.role
                    // Сохраняем Session на диск — см. подробный комментарий в
                    // Prefs.restoreSession()/App.onCreate(): без этого Android
                    // мог выгрузить процесс из памяти в фоне, а после
                    // восстановления экрана Session.userId оказывался снова 0
                    // (баг "звонок сразу закрывается, на ПК виден участник 0").
                    Prefs.saveSession(this@LoginActivity, user.id, user.displayName, user.login, user.role)
                    Prefs.saveLogin(this@LoginActivity, login, pass, rememberMe)
                    // Подключаемся к WS-релею СРАЗУ после входа — чтобы список
                    // диалогов и открытые чаты обновлялись мгновенно (push),
                    // а не только раз в несколько секунд поллингом внутри
                    // открытого экрана, как было раньше.
                    RealtimeClient.connect(user.id, user.login)
                    // "Всегда на связи" (см. net/PresenceForegroundService.kt) —
                    // держит WS живым и показывает уведомления даже когда
                    // приложение свёрнуто, без Firebase — по прямой просьбе
                    // пользователя ("не хочу возиться с сервером/Firebase,
                    // хочу как в Discord/Telegram"). РАНЬШЕ WS-соединение
                    // обрывалось, как только Android сворачивал/убивал
                    // приложение, и уведомления не приходили вообще.
                    com.pismo.messenger.net.PresenceForegroundService.start(this@LoginActivity)
                    // Push-уведомления (FCM) — РАНЬШЕ токен устройства нигде
                    // не сохранялся, поэтому сервер физически не мог знать,
                    // куда слать push этому пользователю (см. ANDROID_AUDIT.md,
                    // раздел 5). Синхронизируем сразу после успешного входа —
                    // именно тут Session.effectiveId уже точно известен
                    // (onNewToken() в PismoFirebaseMessagingService мог
                    // сработать РАНЬШЕ входа, когда сохранять было ещё не для кого).
                    PushTokenSync.syncAfterLogin(user.id)
                    startActivity(Intent(this@LoginActivity, MainActivity::class.java))
                    finish()
                }
            } catch (e: Exception) {
                if (!auto) showError("Ошибка БД: ${e.message}")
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
