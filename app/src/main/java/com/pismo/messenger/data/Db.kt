package com.pismo.messenger.data

import java.sql.Connection
import java.sql.DriverManager

/**
 * Параметры подключения к той же базе `bdauth`, что использует
 * Windows-клиент (см. ip.txt в репозитории PISMO_MESSENDGER):
 *   server=5.181.23.167;port=3307;uid=user1;password=scent01;database=bdauth
 *
 * ВАЖНО: хост менялся уже второй раз (сначала был 85.174.248.59, теперь
 * пользователь сообщил "у меня появился другой айпи" — переехали на
 * 5.181.23.167, тот же адрес, на котором и раньше висел LiveKit SFU).
 * WS-релей (RealtimeClient, порт 8080) берёт хост ОТСЮДА же (см. Db.host
 * ниже), поэтому его отдельно менять не нужно — правки в одном месте
 * переключают и БД, и вебсокет-реле разом.
 *
 * Значения вынесены в companion, чтобы их можно было переопределить
 * (например, из экрана настроек) без перекомпиляции остального кода.
 *
 * ВАЖНО: здесь намеренно НЕТ пула соединений. Была попытка добавить пул
 * (borrow/release) для ускорения, но в связке с `autoReconnect=true` это
 * ломало чаты: если пулированное соединение "протухало" от простоя в
 * мобильной сети, драйвер по-тихому переоткрывал TCP-сессию БЕЗ повторного
 * выполнения "SET NAMES utf8mb4" — из-за этого следующие запросы читали/
 * писали текст в неверной кодировке (выглядело как "шифрование пропало"),
 * а иногда просто зависали на мёртвом сокете (выглядело как "чат пустой").
 * Открытие нового соединения на каждый запрос медленнее, но ПРЕДСКАЗУЕМО
 * работает — именно так это было и остаётся. Скорость открытия чата
 * решается на уровне UI дисковым кешем (см. MessageCache/ConversationCache):
 * старая история показывается мгновенно, а свежие данные подгружаются в
 * фоне тем же самым способом подключения, что и раньше.
 */
object Db {
    @Volatile var host: String = "5.181.23.167"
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
                "?useUnicode=true&characterEncoding=UTF-8&characterSetResults=UTF-8" +
                "&connectionCollation=utf8mb4_unicode_ci" +
                "&useSSL=false&allowPublicKeyRetrieval=true" +
                "&connectTimeout=8000&socketTimeout=15000" +
                "&autoReconnect=true&serverTimezone=UTC"

    /** Открывает новое соединение. Вызывать только на Dispatchers.IO. */
    fun open(): Connection {
        check(driverLoaded) { "MySQL JDBC driver не загружен" }
        val conn = DriverManager.getConnection(jdbcUrl, user, password)
        // Гарантируем UTF-8 для кириллицы независимо от настроек драйвера.
        runCatching {
            conn.createStatement().use { it.execute("SET NAMES utf8mb4") }
        }
        return conn
    }

    /** Заглушка для совместимости со SettingsActivity — сбрасывать нечего,
     *  соединения не переиспользуются. */
    fun resetPool() { /* no-op: соединения не пулируются */ }
}
