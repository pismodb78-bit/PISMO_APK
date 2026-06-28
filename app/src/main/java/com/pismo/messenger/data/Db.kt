package com.pismo.messenger.data

import java.sql.Connection
import java.sql.DriverManager

/**
 * Параметры подключения к той же базе `bdauth`, что использует
 * Windows-клиент (см. ip.txt в репозитории PISMO_MESSENDGER):
 *   server=85.174.248.59;port=3307;uid=user1;password=scent01;database=bdauth
 *
 * Значения вынесены в companion, чтобы их можно было переопределить
 * (например, из экрана настроек) без перекомпиляции остального кода.
 */
object Db {
    @Volatile var host: String = "85.174.248.59"
    @Volatile var port: Int = 3307
    @Volatile var database: String = "bdauth"
    @Volatile var user: String = "user1"
    @Volatile var password: String = "scent01"

    private val driverLoaded: Boolean by lazy {
        try {
            Class.forName("com.mysql.jdbc.Driver")
            true
        } catch (e: Throwable) {
            false
        }
    }

    private val jdbcUrl: String
        get() = "jdbc:mysql://$host:$port/$database" +
                "?useUnicode=true&characterEncoding=utf8" +
                "&useSSL=false&allowPublicKeyRetrieval=true" +
                "&connectTimeout=8000&socketTimeout=15000" +
                "&autoReconnect=true&serverTimezone=UTC"

    /** Открывает новое соединение. Вызывать только на Dispatchers.IO. */
    fun open(): Connection {
        check(driverLoaded) { "MySQL JDBC driver не загружен" }
        return DriverManager.getConnection(jdbcUrl, user, password)
    }
}
