package com.pismo.messenger.call

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.pismo.messenger.R

/**
 * Foreground-сервис, который держит звонок "живым" (доступ к микрофону и,
 * если он реально используется, камере) ПОКА ПРИЛОЖЕНИЕ СВЕРНУТО — например,
 * когда пользователь во время звонка включает демонстрацию экрана и уходит
 * на рабочий стол посмотреть что-то ещё.
 *
 * РАНЬШЕ foreground-сервис поднимался ТОЛЬКО библиотекой LiveKit и ТОЛЬКО на
 * время демонстрации экрана (ScreenCaptureService, тип "mediaProjection").
 * Этот тип не даёт системе права продолжать писать звук с микрофона, когда
 * Activity уходит в фон — начиная с Android 10-11 система отбирает доступ к
 * RECORD_AUDIO у процессов не на переднем плане, если для этого нет
 * ОТДЕЛЬНОГО foreground-сервиса с типом "microphone" (см. официальную
 * документацию LiveKit по ScreenAudioCapturer). Именно поэтому собеседника
 * переставало быть слышно сразу после сворачивания приложения.
 *
 * КРИТИЧЕСКИЙ БАГ (нашёлся по жалобе "ошибка при звонке" + 3 скриншота
 * обычного ГОЛОСОВОГО звонка без камеры): раньше startForeground() ВСЕГДА
 * запрашивал ОБА типа — microphone И camera. Но разрешение CAMERA у
 * CallActivity запрашивается в рантайме ТОЛЬКО если звонок изначально видео
 * (EXTRA_VIDEO=true, см. CallActivity.requestPermissions) — обычный голосовой
 * звонок его вообще не просит. На Android 14 (targetSdk 34) вызов
 * startForeground(..., FOREGROUND_SERVICE_TYPE_CAMERA) БЕЗ фактически
 * выданного разрешения android.permission.CAMERA кидает
 * MissingForegroundServiceTypeException/SecurityException и рушит процесс
 * СРАЗУ в момент старта setup() — то есть при КАЖДОМ обычном голосовом
 * звонке (99% случаев в этом приложении, т.к. видео теперь включают уже
 * внутри разговора). Исправление: тип camera запрашивается у startForeground
 * ТОЛЬКО если разрешение CAMERA реально есть на момент запуска — иначе
 * сервис поднимается с одним microphone (или совсем без типов на старых
 * версиях), и добавляется/убирается через recreateWithCamera(), когда
 * пользователь включает камеру уже во время разговора (см. CallActivity.
 * toggleVideo()).
 */
class CallForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "pismo_call"
        private const val NOTIF_ID = 4821
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        return START_STICKY
    }

    /** Вызывается повторно из CallActivity, когда камера включается/выключается
     *  ВО ВРЕМЯ разговора — обновляет заявленный тип foreground-сервиса. */
    private fun startAsForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Звонок PISMO", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Звонок PISMO")
            .setContentText("Идёт разговор…")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()

        // Типы microphone/camera появились в API 30 — на более старых версиях
        // системе не требуется явно объявлять тип, обычный startForeground
        // достаточен и там таких ограничений фона ещё не было.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val hasCameraPermission = ContextCompat.checkSelfPermission(
                this, Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            // ВАЖНО: camera-тип запрашиваем ТОЛЬКО когда разрешение реально
            // выдано — см. комментарий класса, это и была причина краша при
            // обычном голосовом звонке (разрешение CAMERA не запрашивается
            // вовсе, пока пользователь не включит видео прямо в разговоре).
            val type = if (hasCameraPermission) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIF_ID, notification, type)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }
}

