package com.pismo.messenger

import android.app.Application
import com.pismo.messenger.data.Prefs

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Загружаем сохранённые параметры подключения к БД.
        Prefs.load(this)
    }
}
