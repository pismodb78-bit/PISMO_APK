package com.pismo.messenger.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.pismo.messenger.R
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.ui.ChatActivity
import com.pismo.messenger.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Push-уведомления (FCM) — Android-СПЕЦИФИЧНОЕ дополнение, которого нет и не
 * должно быть на десктопе (см. ANDROID_AUDIT.md, раздел 5 "WS + FCM для
 * пушей в фоне"). РАНЬШЕ единственный канал доставки был WS-релей
 * (net/RealtimeClient.kt) — он живёт только пока приложение открыто на
 * переднем плане; если Android полностью убивал процесс (система agressивно
 * убивает фоновые приложения ради батареи, особенно вне Google Pixel/
 * "чистого" Android), новые сообщения не долетали никак, пока пользователь
 * сам не откроет приложение заново.
 *
 * ВАЖНО про архитектуру: этот файл только ПОЛУЧАЕТ push и показывает
 * уведомление — саму ОТПРАВКУ (вызов Firebase Admin SDK, который требует
 * секретного service-account ключа) делает СЕРВЕР (ws-server), не приложение.
 * Класть Admin-ключ в APK нельзя ни при каких обстоятельствах — см.
 * предупреждение, которое уже было дано пользователю в чате при получении
 * такого ключа по ошибке.
 */
class PismoFirebaseMessagingService : FirebaseMessagingService() {

    companion object {
        private const val CHANNEL_ID = "pismo_messages"
        private const val NOTIF_ID_BASE = 9000
    }

    /**
     * Вызывается системой при первом запуске и при принудительном обновлении
     * токена (переустановка приложения, сброс данных Google Play Services и
     * т.п.). РАНЬШЕ такого коллбэка не было — сохраняем токен в БД (таблица
     * user_devices, миграция id=12), чтобы сервер знал, КУДА слать push для
     * этого пользователя. Если Session ещё не залогинен (например, первый
     * запуск до входа) — токен всё равно придёт повторно в onNewToken или
     * будет запрошен явно после логина (см. LoginActivity/MainActivity).
     */
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val uid = Session.effectiveId
        if (uid > 0) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { Repository.saveFcmToken(uid, token) }
            }
        }
    }

    /**
     * Пришёл push, пока приложение в фоне/закрыто. Формат data-payload
     * (а не notification-payload) — потому что notification-payload Android
     * показывает СИСТЕМОЙ автоматически без вызова этого метода, если
     * приложение свёрнуто, а нам нужно самим решить, как выглядит
     * уведомление (открыть конкретный чат по тапу) — сервер должен слать
     * ИМЕННО data-сообщение с полями type/senderId/senderName/text/isGroup.
     */
    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        val type = data["type"] ?: return
        when (type) {
            "new_message" -> showMessageNotification(data)
            "incoming_call" -> showMessageNotification(data, isCall = true)
        }
    }

    private fun showMessageNotification(data: Map<String, String>, isCall: Boolean = false) {
        // Тумблер "Показывать уведомления о новых сообщениях" — НОВОЕ (см.
        // Prefs.notificationsEnabled). Звонок показываем всегда — см.
        // тот же принцип в PresenceForegroundService.showLiveNotification.
        if (!isCall && !com.pismo.messenger.data.Prefs.notificationsEnabled(this)) return
        val senderId = data["senderId"]?.toIntOrNull() ?: return
        val senderName = data["senderName"] ?: "PISMO"
        val text = data["text"] ?: if (isCall) "Входящий звонок" else "Новое сообщение"
        val isGroup = data["isGroup"] == "1"

        ensureChannel()

        // Тап по уведомлению открывает конкретный чат — так же, как десктоп
        // разворачивает окно на нужный диалог при клике по системному тосту
        // (см. MainForm.cs). Если это звонок — открываем список чатов (сам
        // экран звонка поднимется через обычный поллинг/WS, как раньше).
        val intent = if (isCall) {
            Intent(this, MainActivity::class.java)
        } else {
            Intent(this, ChatActivity::class.java).apply {
                putExtra(ChatActivity.EXTRA_ID, senderId)
                putExtra(ChatActivity.EXTRA_TITLE, senderName)
                putExtra(ChatActivity.EXTRA_IS_GROUP, isGroup)
            }
        }
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP

        val pendingIntent = PendingIntent.getActivity(
            this, senderId, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(senderName)
            .setContentText(text)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setSilent(!com.pismo.messenger.data.Prefs.notificationSoundEnabled(this))
            .build()

        val mgr = getSystemService(NotificationManager::class.java)
        // notification ID = senderId, чтобы несколько сообщений от ОДНОГО
        // отправителя схлопывались в одно обновляемое уведомление, а не
        // заваливали шторку десятком одинаковых карточек подряд.
        mgr?.notify(NOTIF_ID_BASE + senderId, notification)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Сообщения PISMO", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }
}

/**
 * Утилита для запроса текущего FCM-токена и сохранения его в БД сразу после
 * успешного логина — тот момент, когда Session.effectiveId уже известен
 * (в отличие от onNewToken(), который мог сработать ДО входа пользователя).
 * Вызывается из LoginActivity/MainActivity.onCreate().
 */
object PushTokenSync {
    fun syncAfterLogin(userId: Int) {
        if (userId <= 0) return
        FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { Repository.saveFcmToken(userId, token) }
            }
        }
    }
}
