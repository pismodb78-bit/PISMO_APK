package com.pismo.messenger

import android.app.Application
import com.pismo.messenger.data.Prefs

class App : Application() {

    companion object {
        /** Глобальный доступ к контексту приложения — нужен дисковому кешу
         *  сообщений/медиа (MessageCache, AttachmentCache), которые живут
         *  в объекте Repository и не получают Context явно. */
        lateinit var instance: App
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Загружаем сохранённые параметры подключения к БД.
        Prefs.load(this)
        // Восстанавливаем Session (кто залогинен) из диска — см. подробный
        // комментарий в Prefs.restoreSession(). БЕЗ этого вызова Session
        // была обычным Kotlin `object`, живущим только в памяти процесса:
        // если Android выгружал приложение из памяти в фоне (обычное дело),
        // а потом восстанавливал последний открытый экран (например,
        // MainActivity) — Session.userId оказывался снова 0, хотя внешне
        // всё выглядело так, будто пользователь ещё залогинен. Это ломало
        // именно звонки ("захожу в звонок, появляется интерфейс и тут же
        // выходит, а на ПК появляется новый пользователь 0") — LiveKit
        // токен и запись в call_sessions создавались с caller_id/identity=0.
        Prefs.restoreSession(this)
        // Реальный WS-релей поднимается только после логина (нужен userId) —
        // см. LoginActivity/MainActivity, которые вызывают RealtimeClient.connect().
    }
}
