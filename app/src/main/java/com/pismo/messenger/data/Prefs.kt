package com.pismo.messenger.data

import android.content.Context

/** Хранит параметры подключения к БД и сохранённый логин (аналог ip.txt + saved_login.dat). */
object Prefs {
    private const val FILE = "pismo_prefs"

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        Db.host = p.getString("host", Db.host) ?: Db.host
        Db.port = p.getInt("port", Db.port)
        Db.database = p.getString("database", Db.database) ?: Db.database
        Db.user = p.getString("user", Db.user) ?: Db.user
        Db.password = p.getString("password", Db.password) ?: Db.password
    }

    fun saveConnection(ctx: Context, host: String, port: Int, db: String, user: String, password: String) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("host", host).putInt("port", port)
            .putString("database", db).putString("user", user)
            .putString("password", password).apply()
        Db.host = host; Db.port = port; Db.database = db; Db.user = user; Db.password = password
    }

    fun saveLogin(ctx: Context, login: String, password: String, remember: Boolean) {
        val e = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
        if (remember) e.putString("saved_login", login).putString("saved_pass", password).putBoolean("remember", true)
        else e.remove("saved_login").remove("saved_pass").putBoolean("remember", false)
        e.apply()
    }

    fun savedLogin(ctx: Context): Triple<String, String, Boolean> {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        return Triple(
            p.getString("saved_login", "") ?: "",
            p.getString("saved_pass", "") ?: "",
            p.getBoolean("remember", false)
        )
    }

    // ────────────────────────────────────────────────────────────
    //  Персистентность Session (см. Session.kt) — БАГ: "захожу в звонок,
    //  появляется интерфейс звонка и тут же выходит, а на ПК появляется
    //  новый пользователь 0 и я, но без созвона".
    //
    //  РАНЬШЕ Session был обычным Kotlin `object` — данные жили ТОЛЬКО в
    //  памяти процесса приложения. Android регулярно убивает фоновый процесс
    //  ради экономии батареи (гораздо агрессивнее, чем это делает Windows с
    //  WinForms-процессом — отсюда и не было аналогичного бага на десктопе).
    //  Когда пользователь потом возвращался в приложение, система сама
    //  восстанавливала последнюю открытую Activity (например, MainActivity)
    //  БЕЗ повторного вызова LoginActivity — внешне всё выглядело так, будто
    //  пользователь всё ещё залогинен (виден список чатов и т.п.), но
    //  Session.userId был уже сброшен в 0 (значение по умолчанию).
    //
    //  Дальше это тихо ломало именно звонки: CallActivity.startOutgoing()
    //  вызывает Repository.startCall(myId=0, peerId=X, ...) — создаётся
    //  запись call_sessions с caller_id=0, а LiveKit-токен генерируется с
    //  identity="0" (см. CallActivity.connectAndPublish: identity =
    //  myId.toString()). Именно поэтому на десктопе в комнате звонка
    //  появлялся "участник 0" вместо реального собеседника — а сам Android
    //  сразу закрывал экран звонка, потому что дальнейшая логика (получение
    //  имени/данных текущего пользователя) с userId=0 ни на что не находит
    //  соответствия в БД.
    //
    //  Решение: Session теперь сохраняется в SharedPreferences при каждом
    //  логине/выходе и ВОССТАНАВЛИВАЕТСЯ при каждом холодном старте процесса
    //  (App.onCreate) — так же, как уже было устроено с Prefs.saveLogin для
    //  пароля/логина, просто теперь ещё и сам факт "кто вошёл" переживает
    //  перезапуск процесса, а не только форму логина.
    // ────────────────────────────────────────────────────────────
    fun saveSession(ctx: Context, userId: Int, userName: String, userLogin: String, role: String) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putInt("session_user_id", userId)
            .putString("session_user_name", userName)
            .putString("session_user_login", userLogin)
            .putString("session_role", role)
            .apply()
    }

    /** Восстанавливает Session из диска — вызывается один раз при старте
     *  процесса приложения (App.onCreate), ДО того как любая Activity
     *  успеет прочитать Session.effectiveId. Если сохранённого userId нет
     *  (пользователь никогда не логинился либо явно вышел через "Выход" —
     *  см. clearSession ниже) — Session просто остаётся пустым, как раньше,
     *  и LoginActivity откроется как обычно. */
    fun restoreSession(ctx: Context) {
        val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val uid = p.getInt("session_user_id", 0)
        if (uid <= 0) return
        Session.userId = uid
        Session.userName = p.getString("session_user_name", "") ?: ""
        Session.userLogin = p.getString("session_user_login", "") ?: ""
        Session.role = p.getString("session_role", "") ?: ""
    }

    /** Явный "Выход" из меню должен полностью забыть, кто был залогинен —
     *  иначе следующий холодный старт процесса (после того, как пользователь
     *  сам вышел и, например, свернул/снова открыл приложение) восстановил
     *  бы Session обратно в старый аккаунт поверх экрана логина. */
    fun clearSession(ctx: Context) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .remove("session_user_id")
            .remove("session_user_name")
            .remove("session_user_login")
            .remove("session_role")
            .apply()
    }

    // ────────────────────────────────────────────────────────────
    //  Настройки звонка (см. ui/CallActivity.kt: showCallSettingsDialog) —
    //  РАНЬШЕ в приложении не было НИ ОДНОЙ настройки звонка: шумодав всегда
    //  включён/выключен намертво в коде, устройство звука (динамик/наушники/
    //  Bluetooth) выбиралось LiveKit-ом полностью автоматически без
    //  возможности вмешаться, порога голоса вообще не существовало. Хранится
    //  здесь, а не только в памяти CallActivity — настройки должны
    //  сохраняться МЕЖДУ звонками, а не сбрасываться на дефолт при каждом
    //  новом разговоре.
    // ────────────────────────────────────────────────────────────
    fun callNoiseSuppression(ctx: Context): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("call_noise_suppression", true)

    fun setCallNoiseSuppression(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("call_noise_suppression", value).apply()
    }

    /** Порог голоса (voice gate) в дБFS, диапазон [-60..0]. -60 = гейт
     *  практически выключен (пропускает любой шёпот), 0 = микрофон почти
     *  всегда замьючен (нужно говорить очень громко). По умолчанию -45 —
     *  заметно приглушает тихий фон, но не мешает обычной речи. */
    fun callVoiceGateDb(ctx: Context): Int =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt("call_voice_gate_db", -45)

    fun setCallVoiceGateDb(ctx: Context, value: Int) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putInt("call_voice_gate_db", value).apply()
    }

    fun callVoiceGateEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("call_voice_gate_enabled", false)

    fun setCallVoiceGateEnabled(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("call_voice_gate_enabled", value).apply()
    }

    /** Предпочитаемое устройство звука для звонков — НОВОЕ (расширенные
     *  настройки, см. activity_settings.xml раздел "Звонки", жалоба
     *  пользователя "настройки очень скучные... посмотри на новый вариант
     *  письма там очень подробные настройки"). Хранится строкой ("Авто",
     *  "Динамик", "Наушник", "Bluetooth", "Проводная гарнитура") — реальный
     *  выбор конкретного Bluetooth-устройства всё равно происходит только
     *  во время звонка (см. CallActivity.showCallSettingsDialog), это лишь
     *  предпочтение "по умолчанию, если возможно". */
    fun preferredAudioDevice(ctx: Context): String =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("preferred_audio_device", "Авто") ?: "Авто"

    fun setPreferredAudioDevice(ctx: Context, value: String) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString("preferred_audio_device", value).apply()
    }

    // ────────────────────────────────────────────────────────────
    //  Уведомления/звук — НОВОЕ, расширение скудных настроек по прямой
    //  жалобе пользователя. РАНЬШЕ переключить звук/показ push-уведомлений
    //  можно было только через системные настройки Android для приложения
    //  целиком — здесь тумблер именно НА УРОВНЕ ПРИЛОЖЕНИЯ (проверяется в
    //  PresenceForegroundService/PismoFirebaseMessagingService перед
    //  показом каждого уведомления).
    // ────────────────────────────────────────────────────────────
    fun notificationsEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("notifications_enabled", true)

    fun setNotificationsEnabled(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("notifications_enabled", value).apply()
    }

    fun notificationSoundEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean("notification_sound_enabled", true)

    fun setNotificationSoundEnabled(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean("notification_sound_enabled", value).apply()
    }
}
