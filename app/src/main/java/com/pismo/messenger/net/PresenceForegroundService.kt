package com.pismo.messenger.net

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pismo.messenger.R
import com.pismo.messenger.data.Prefs
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.ui.ChatActivity
import com.pismo.messenger.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * "Всегда на связи" — Android-аналог того, как на десктопе работает
 * NotifyIcon.ShowBalloonTip() (см. MainForm.cs): десктопный WinForms-процесс
 * просто ЖИВЁТ в трее сколько угодно и мгновенно показывает баллон при
 * входящем событии по WS. У Android НЕТ аналога "процесс живёт вечно сам по
 * себе" — систем экономии батареи регулярно убивает обычные (не foreground)
 * процессы, поэтому WS-соединение (net/RealtimeClient.kt) обрывалось, как
 * только пользователь сворачивал приложение, и push не приходили вообще —
 * ни в свёрнутом, ни тем более в закрытом виде.
 *
 * РЕШЕНИЕ БЕЗ FIREBASE (по прямой просьбе пользователя — "не хочу возиться
 * с сервером/Firebase, хочу как в Discord/Telegram"): реализован постоянный
 * foreground-сервис (тип "remoteMessaging" — Android 14 специально завёл
 * этот тип именно для приложений с долгоживущим соединением до
 * сервера-мессенджера, см. официальную документацию про типы foreground-
 * сервисов), который:
 *   1) держит то же самое WS-соединение (RealtimeClient), что и раньше
 *      использовалось только пока Activity открыта;
 *   2) показывает ОДНО постоянное малозаметное уведомление ("PISMO активен"),
 *      как трей-иконка на десктопе — это ЦЕНА за то, что Android не убивает
 *      процесс (без постоянного уведомления foreground-сервис невозможен —
 *      это ограничение самой ОС, а не наше решение);
 *   3) при получении "new_message"/"incoming_call" по WS — показывает ОБЫЧНОЕ
 *      всплывающее уведомление с именем/текстом, точно так же, как это делал
 *      бы Firebase push, но БЕЗ всякого Firebase — только пока это же
 *      уведомление-служба жива.
 *
 * ЧЕСТНОЕ ОГРАНИЧЕНИЕ (нужно понимать, в отличие от Discord/Telegram,
 * которые дополнительно используют FCM): если пользователь ПОЛНОСТЬЮ
 * закроет приложение через список последних/"Завершить" в диспетчере задач,
 * либо если производитель телефона (Xiaomi/Redmi, Huawei, Meizu и т.п. —
 * особенно агрессивные MIUI/EMUI battery-saver) выгрузит foreground-сервис
 * принудительно вопреки его "защищённому" статусу — уведомления придут
 * только когда пользователь сам откроет приложение снова. Настоящую
 * гарантию "долетит ВСЕГДА, даже если убито" даёт только push через
 * FCM/APNs (это системное ограничение Android, не наше). Чтобы служба не
 * вырубалась раньше времени — пользователю нужно вручную разрешить
 * автозапуск / снять приложение с оптимизации батареи в настройках MIUI
 * (см. SettingsActivity — там добавлена подсказка).
 */
class PresenceForegroundService : Service() {

    companion object {
        private const val CHANNEL_PRESENCE = "pismo_presence"
        private const val CHANNEL_MESSAGES = "pismo_messages_live"
        private const val NOTIF_ID_PRESENCE = 5100
        private const val NOTIF_ID_BASE = 5200

        const val ACTION_START = "com.pismo.messenger.action.PRESENCE_START"
        const val ACTION_STOP = "com.pismo.messenger.action.PRESENCE_STOP"

        /** Запускает сервис — вызывать сразу после успешного логина (см.
         *  LoginActivity/MainActivity.onResume), как WS-соединение и раньше
         *  поднималось. Безопасно вызывать повторно (Service сам не
         *  пересоздаётся, если уже запущен). */
        fun start(ctx: Context) {
            val i = Intent(ctx, PresenceForegroundService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }

        /** Останавливает сервис — вызывать при явном "Выходе" из аккаунта
         *  (см. MainActivity.logout()), иначе уведомления продолжали бы
         *  приходить уже вышедшему пользователю. */
        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, PresenceForegroundService::class.java).setAction(ACTION_STOP))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var listenerJob: Job? = null

    private val listener = RealtimeClient.Listener { type, senderId, _, _ ->
        when (type) {
            "new_message" -> showLiveNotification(senderId, isCall = false)
            "incoming_call" -> showLiveNotification(senderId, isCall = true)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }
        startAsForeground()
        ensureConnected()
        // START_STICKY — если систему всё же вынудит убить процесс (мало
        // памяти), Android попытается перезапустить сервис позже сам, как
        // только освободятся ресурсы — лучше, чем не пытаться вовсе.
        return START_STICKY
    }

    private fun startAsForeground() {
        ensureChannels()
        val openAppIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        // Малозаметное (IMPORTANCE_LOW — без звука/всплытия) постоянное
        // уведомление — прямой аналог трей-иконки NotifyIcon на десктопе:
        // сам факт его наличия и держит процесс живым, звонить/пиликать оно
        // не должно (иначе раздражало бы постоянным присутствием в шторке).
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_PRESENCE)
            .setContentTitle("PISMO")
            .setContentText("На связи — сообщения приходят мгновенно")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID_PRESENCE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID_PRESENCE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID_PRESENCE, notification)
        }
    }

    private fun ensureConnected() {
        RealtimeClient.addListener(listener)
        val uid = Session.effectiveId
        if (uid > 0) RealtimeClient.connect(uid, Session.userLogin)
        // Периодически подстраховываемся — если WS отвалился и почему-то не
        // сам переподключился (см. RealtimeClient.scheduleReconnect — там
        // уже есть автопереподключение через 3 сек, здесь просто дополнительная
        // страховка на случай долгого сна процесса).
        listenerJob?.cancel()
        listenerJob = serviceScope.launch {
            while (true) {
                kotlinx.coroutines.delay(30_000)
                val id = Session.effectiveId
                if (id > 0 && !RealtimeClient.isConnected) RealtimeClient.connect(id, Session.userLogin)
            }
        }
    }

    private fun showLiveNotification(senderId: Int, isCall: Boolean) {
        if (senderId <= 0) return
        // Тумблер "Показывать уведомления о новых сообщениях" — НОВОЕ
        // (расширенные настройки, см. SettingsActivity/Prefs.notificationsEnabled).
        // Входящий звонок показываем ВСЕГДА независимо от этого тумблера —
        // иначе пользователь мог бы случайно пропустить реальный звонок
        // из-за настройки, задуманной только для текстовых уведомлений.
        if (!isCall && !Prefs.notificationsEnabled(this)) return
        serviceScope.launch {
            val user = runCatching { Repository.getUser(senderId) }.getOrNull()
            val name = user?.displayName?.ifBlank { null } ?: "PISMO"
            val text = if (isCall) "Входящий звонок" else "Новое сообщение"

            val intent = if (isCall) {
                Intent(this@PresenceForegroundService, MainActivity::class.java)
            } else {
                Intent(this@PresenceForegroundService, ChatActivity::class.java).apply {
                    putExtra(ChatActivity.EXTRA_ID, senderId)
                    putExtra(ChatActivity.EXTRA_TITLE, name)
                    putExtra(ChatActivity.EXTRA_IS_GROUP, false)
                }
            }
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            val pendingIntent = PendingIntent.getActivity(
                this@PresenceForegroundService, senderId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(this@PresenceForegroundService, CHANNEL_MESSAGES)
                .setContentTitle(name)
                .setContentText(text)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                // Тумблер "Звук уведомлений" — НОВОЕ, см. Prefs.notificationSoundEnabled.
                // setSilent(true) отключает и звук, и вибрацию для ЭТОГО
                // конкретного уведомления, не трогая канал целиком (канал
                // создаётся один раз при первом запуске сервиса, менять его
                // звук постфактум Android не позволяет).
                .setSilent(!Prefs.notificationSoundEnabled(this@PresenceForegroundService))
                .build()

            val mgr = ContextCompat.getSystemService(this@PresenceForegroundService, NotificationManager::class.java)
            // notification ID = senderId — сообщения от одного отправителя
            // схлопываются в одно обновляемое уведомление, как и в
            // PismoFirebaseMessagingService (тот же принцип).
            mgr?.notify(NOTIF_ID_BASE + senderId, notification)
        }
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr?.createNotificationChannel(
                NotificationChannel(CHANNEL_PRESENCE, "PISMO активен", NotificationManager.IMPORTANCE_MIN)
            )
            mgr?.createNotificationChannel(
                NotificationChannel(CHANNEL_MESSAGES, "Сообщения PISMO", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    private fun stopSelfCleanly() {
        RealtimeClient.removeListener(listener)
        listenerJob?.cancel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        RealtimeClient.removeListener(listener)
        listenerJob?.cancel()
        super.onDestroy()
    }
}
