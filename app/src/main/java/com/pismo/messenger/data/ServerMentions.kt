package com.pismo.messenger.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection

/**
 * Упоминания "@логин"/"@роль"/"@все" в текстовых каналах серверов —
 * ПЕРЕНЕСЕНО из testapk (pismodb78-bit/testapk, ServerMentions.kt, порт
 * PISMO/ServerMentions.cs, миграция 15 — таблица server_mentions уже
 * существует и используется на реальном сервере).
 *
 * Зачем отдельная таблица, а не LIKE по тексту: текст сообщений в БД
 * лежит ЗАШИФРОВАННЫМ (Crypto.encrypt → AES-GCM в Base64), поэтому искать
 * "@логин" запросом LIKE по server_messages.text невозможно в принципе —
 * в алфавите Base64 нет даже символа "@". Раньше (в самой первой версии
 * ПК-клиента) красная цифра упоминаний считалась именно так и не
 * срабатывала НИКОГДА. Теперь адресаты вычисляются ОДИН РАЗ при отправке,
 * пока открытый текст ещё на руках (до шифрования), и складываются
 * простыми строками (message_id, channel_id, user_id) — бейдж после
 * этого обычный COUNT по индексу, от шифрования не зависящий.
 */
object ServerMentions {

    private inline fun <T> useConn(block: (Connection) -> T): T = Db.open().use(block)
    private suspend fun <T> io(block: (Connection) -> T): T = withContext(Dispatchers.IO) { useConn(block) }

    @Volatile private var tableOk = true

    /**
     * Разбирает "@…" в тексте и записывает упоминания. Вызывать сразу
     * после вставки сообщения, с ОТКРЫТЫМ текстом и id вставленной строки.
     */
    suspend fun record(messageId: Int, channelId: Int, senderId: Int, plainText: String?) {
        if (!tableOk || messageId <= 0 || channelId <= 0) return
        if (plainText.isNullOrEmpty() || !plainText.contains('@')) return

        val lower = plainText.lowercase()
        val all = lower.contains("@все") || lower.contains("@all") || lower.contains("@everyone")

        runCatching {
            io { conn ->
                // Кандидаты — участники сервера, которому принадлежит канал,
                // вместе с логином и названием роли. Сравниваем вхождением
                // подстроки, а не разбором на отдельные слова: названия ролей
                // бывают из нескольких слов.
                val targets = mutableListOf<Triple<Int, String, String>>()
                conn.prepareStatement(
                    "SELECT m.user_id, u.login, r.name AS role_name " +
                            "FROM server_channels sc " +
                            "JOIN server_members m ON m.server_id = sc.server_id " +
                            "JOIN users u ON u.id = m.user_id " +
                            "LEFT JOIN server_roles r ON r.id = m.role_id " +
                            "WHERE sc.id = ?"
                ).use { st ->
                    st.setInt(1, channelId)
                    st.executeQuery().use { rs ->
                        while (rs.next()) {
                            targets += Triple(rs.getInt("user_id"), rs.getString("login") ?: "", rs.getString("role_name") ?: "")
                        }
                    }
                }
                val matched = targets.filter { (uid, login, role) ->
                    when {
                        uid == senderId -> false // сам себя не упоминаешь
                        all -> true
                        login.isNotEmpty() && lower.contains("@${login.lowercase()}") -> true
                        role.isNotBlank() && lower.contains("@${role.lowercase()}") -> true
                        else -> false
                    }
                }.map { it.first }

                if (matched.isEmpty()) return@io

                val values = matched.joinToString(",") { "(?,?,?)" }
                conn.prepareStatement("INSERT IGNORE INTO server_mentions (message_id, channel_id, user_id) VALUES $values").use { st ->
                    var idx = 1
                    for (uid in matched) {
                        st.setInt(idx++, messageId); st.setInt(idx++, channelId); st.setInt(idx++, uid)
                    }
                    st.executeUpdate()
                }
            }
        }.onFailure { e ->
            // Таблицы нет (миграция 15 не применена на этом сервере) —
            // больше не пытаемся, чтобы не заваливать логи ошибками на
            // каждое отправленное сообщение.
            if (e.message?.contains("doesn't exist", ignoreCase = true) == true) tableOk = false
        }
    }

    /** Сколько непрочитанных упоминаний у меня в этом канале — для бейджа. */
    suspend fun countUnread(channelId: Int, userId: Int, lastReadId: Int): Int = runCatching {
        io { conn ->
            conn.prepareStatement(
                "SELECT COUNT(*) FROM server_mentions WHERE channel_id=? AND user_id=? AND message_id>?"
            ).use { st ->
                st.setInt(1, channelId); st.setInt(2, userId); st.setInt(3, lastReadId)
                st.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
            }
        }
    }.getOrDefault(0)

    /**
     * Упоминания при пересылке намеренно НЕ записываются: повторная отправка
     * старого сообщения не должна пинговать всех, кто внутри него назван.
     * Так же сделано в ПК-версии/testapk.
     */
    suspend fun clearForMessage(messageId: Int) = runCatching {
        io { conn ->
            conn.prepareStatement("DELETE FROM server_mentions WHERE message_id=?").use { st ->
                st.setInt(1, messageId); st.executeUpdate()
            }
        }
    }
}
