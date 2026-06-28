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
}
