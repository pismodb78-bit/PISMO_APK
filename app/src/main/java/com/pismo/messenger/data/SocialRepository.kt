package com.pismo.messenger.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Реакции-эмодзи, закреплённые сообщения и история правок.
 *
 * ПЕРЕНЕСЕНО из pismodb78-bit/testapk (полный Compose-порт актуальной
 * ПК-версии) — раньше в Android-клиенте этого не было СОВСЕМ, хотя
 * таблицы `message_reactions`, `pinned_messages`, `message_edits` уже
 * существуют на реальном сервере (проверено прямым SELECT — там уже
 * есть живые данные от десктоп-клиента). То есть это не "новая функция
 * с нуля", а давно готовая часть общей БД, которую предыдущая версия
 * Android просто не читала и не писала.
 *
 * КРИТИЧНО про эмодзи (см. testapk/ReactionsRepository.kt, тот же нюанс
 * важен и здесь): сравнение эмодзи идёт ПОБАЙТОВО через
 * `CONVERT(? USING utf8mb4) COLLATE utf8mb4_bin`. В коллациях *_ci MySQL
 * иногда считает разные эмодзи "равными" строками (особенно варианты с
 * модификаторами тона кожи/пола), и без явного COLLATE тумблер реакции
 * мог бы снять чужую реакцию вместо того, чтобы поставить новую.
 */
object SocialRepository {

    // Тот же принцип, что и в Repository/ServerRepository — новое
    // соединение на каждый вызов (см. Db.kt: пул ломал кодировку/чаты
    // на нестабильной мобильной сети).
    private inline fun <T> useConn(block: (Connection) -> T): T =
        Db.open().use(block)

    private suspend fun <T> io(block: (Connection) -> T): T =
        withContext(Dispatchers.IO) { useConn(block) }

    private const val EQ = " AND emoji = CONVERT(? USING utf8mb4) COLLATE utf8mb4_bin"

    /** Быстрые реакции — тот же набор, что в панели ПК-версии. */
    val QUICK = listOf("👍", "❤️", "😂", "😮", "😢", "🔥", "🎉", "👎")

    // ════════════════════════════════════════════════════════════
    //  Реакции
    // ════════════════════════════════════════════════════════════

    /** Поставить/снять реакцию. true — после операции реакция стоит. */
    suspend fun toggleReaction(messageId: Int, scope: Scope, userId: Int, emoji: String): Boolean {
        if (messageId <= 0 || emoji.isBlank()) return false
        return runCatching {
            io { conn ->
                val already = conn.prepareStatement(
                    "SELECT 1 FROM message_reactions WHERE message_id=? AND scope=? AND user_id=?$EQ"
                ).use { st ->
                    st.setInt(1, messageId); st.setInt(2, scope.db); st.setInt(3, userId); st.setString(4, emoji)
                    st.executeQuery().use { rs -> rs.next() }
                }
                if (already) {
                    conn.prepareStatement(
                        "DELETE FROM message_reactions WHERE message_id=? AND scope=? AND user_id=?$EQ"
                    ).use { st ->
                        st.setInt(1, messageId); st.setInt(2, scope.db); st.setInt(3, userId); st.setString(4, emoji)
                        st.executeUpdate()
                    }
                    false
                } else {
                    conn.prepareStatement(
                        "INSERT IGNORE INTO message_reactions (message_id, scope, user_id, emoji) VALUES (?,?,?,?)"
                    ).use { st ->
                        st.setInt(1, messageId); st.setInt(2, scope.db); st.setInt(3, userId); st.setString(4, emoji)
                        st.executeUpdate()
                    }
                    true
                }
            }
        }.getOrDefault(false)
    }

    /** Реакции сразу для набора сообщений — один запрос на страницу чата. */
    suspend fun reactionsForMessages(ids: List<Int>, scope: Scope, myId: Int): Map<Int, List<ReactionSummary>> {
        if (ids.isEmpty()) return emptyMap()
        val placeholders = ids.joinToString(",") { it.toString() }
        return runCatching {
            io { conn ->
                val map = LinkedHashMap<Int, MutableList<ReactionSummary>>()
                conn.prepareStatement(
                    "SELECT message_id, emoji COLLATE utf8mb4_bin AS emoji, COUNT(*) AS cnt, " +
                            "MAX(CASE WHEN user_id=? THEN 1 ELSE 0 END) AS mine " +
                            "FROM message_reactions WHERE scope=? AND message_id IN ($placeholders) " +
                            "GROUP BY message_id, emoji COLLATE utf8mb4_bin ORDER BY MIN(created_at)"
                ).use { st ->
                    st.setInt(1, myId); st.setInt(2, scope.db)
                    st.executeQuery().use { rs ->
                        while (rs.next()) {
                            val mid = rs.getInt("message_id")
                            map.getOrPut(mid) { mutableListOf() } += ReactionSummary(
                                emoji = rs.getString("emoji") ?: "",
                                count = rs.getInt("cnt"),
                                mine = rs.getInt("mine") == 1
                            )
                        }
                    }
                }
                map
            }
        }.getOrDefault(emptyMap())
    }

    // ════════════════════════════════════════════════════════════
    //  Закреплённые сообщения
    // ════════════════════════════════════════════════════════════

    suspend fun isPinned(messageId: Int, scope: Scope): Boolean = runCatching {
        io { conn ->
            conn.prepareStatement("SELECT 1 FROM pinned_messages WHERE message_id=? AND scope=?").use { st ->
                st.setInt(1, messageId); st.setInt(2, scope.db)
                st.executeQuery().use { rs -> rs.next() }
            }
        }
    }.getOrDefault(false)

    /** Тумблер закрепа. true — после операции сообщение закреплено. */
    suspend fun togglePin(messageId: Int, scope: Scope, byUserId: Int): Boolean = runCatching {
        io { conn ->
            val pinned = conn.prepareStatement("SELECT 1 FROM pinned_messages WHERE message_id=? AND scope=?").use { st ->
                st.setInt(1, messageId); st.setInt(2, scope.db)
                st.executeQuery().use { rs -> rs.next() }
            }
            if (pinned) {
                conn.prepareStatement("DELETE FROM pinned_messages WHERE message_id=? AND scope=?").use { st ->
                    st.setInt(1, messageId); st.setInt(2, scope.db); st.executeUpdate()
                }
                false
            } else {
                conn.prepareStatement(
                    "INSERT IGNORE INTO pinned_messages (message_id, scope, pinned_by) VALUES (?,?,?)"
                ).use { st ->
                    st.setInt(1, messageId); st.setInt(2, scope.db); st.setInt(3, byUserId); st.executeUpdate()
                }
                true
            }
        }
    }.getOrDefault(false)

    /** Все закреплённые id в этой области — чтобы пометить булавкой пузыри. */
    suspend fun pinnedIds(scope: Scope): Set<Int> = runCatching {
        io { conn ->
            val set = mutableSetOf<Int>()
            conn.prepareStatement("SELECT message_id FROM pinned_messages WHERE scope=?").use { st ->
                st.setInt(1, scope.db)
                st.executeQuery().use { rs -> while (rs.next()) set += rs.getInt("message_id") }
            }
            set
        }
    }.getOrDefault(emptySet())

    /** Список закреплённых личного диалога между мной и partnerId. */
    suspend fun pinnedDirect(myId: Int, partnerId: Int): List<PinnedItem> = runCatching {
        io { conn ->
            val list = mutableListOf<PinnedItem>()
            conn.prepareStatement(
                "SELECT m.id, m.text, TRIM(CONCAT(u.Name,' ',u.Surname)) AS sender, u.login " +
                        "FROM pinned_messages p JOIN messages m ON m.id = p.message_id " +
                        "JOIN users u ON u.id = m.sender_id " +
                        "WHERE p.scope=0 AND ((m.sender_id=? AND m.receiver_id=?) " +
                        "                  OR (m.sender_id=? AND m.receiver_id=?)) " +
                        "ORDER BY p.pinned_at DESC"
            ).use { st ->
                st.setInt(1, myId); st.setInt(2, partnerId); st.setInt(3, partnerId); st.setInt(4, myId)
                st.executeQuery().use { rs ->
                    while (rs.next()) {
                        val sender = (rs.getString("sender") ?: "").trim().ifBlank { rs.getString("login") ?: "" }
                        list += PinnedItem(rs.getInt("id"), sender, safeDecrypt(rs.getString("text")))
                    }
                }
            }
            list
        }
    }.getOrDefault(emptyList())

    /** Список закреплённых группы. */
    suspend fun pinnedGroup(groupId: Int): List<PinnedItem> = runCatching {
        io { conn ->
            val list = mutableListOf<PinnedItem>()
            conn.prepareStatement(
                "SELECT gm.id, gm.text, TRIM(CONCAT(u.Name,' ',u.Surname)) AS sender, u.login " +
                        "FROM pinned_messages p JOIN group_messages gm ON gm.id = p.message_id " +
                        "JOIN users u ON u.id = gm.sender_id " +
                        "WHERE p.scope=1 AND gm.group_id=? ORDER BY p.pinned_at DESC"
            ).use { st ->
                st.setInt(1, groupId)
                st.executeQuery().use { rs ->
                    while (rs.next()) {
                        val sender = (rs.getString("sender") ?: "").trim().ifBlank { rs.getString("login") ?: "" }
                        list += PinnedItem(rs.getInt("id"), sender, safeDecrypt(rs.getString("text")))
                    }
                }
            }
            list
        }
    }.getOrDefault(emptyList())

    /** Список закреплённых канала сервера. */
    suspend fun pinnedChannel(channelId: Int): List<PinnedItem> = runCatching {
        io { conn ->
            val list = mutableListOf<PinnedItem>()
            conn.prepareStatement(
                "SELECT sm.id, sm.text, TRIM(CONCAT(u.Name,' ',u.Surname)) AS sender, u.login " +
                        "FROM pinned_messages p JOIN server_messages sm ON sm.id = p.message_id " +
                        "JOIN users u ON u.id = sm.sender_id " +
                        "WHERE p.scope=2 AND sm.channel_id=? ORDER BY p.pinned_at DESC"
            ).use { st ->
                st.setInt(1, channelId)
                st.executeQuery().use { rs ->
                    while (rs.next()) {
                        val sender = (rs.getString("sender") ?: "").trim().ifBlank { rs.getString("login") ?: "" }
                        list += PinnedItem(rs.getInt("id"), sender, safeDecrypt(rs.getString("text")))
                    }
                }
            }
            list
        }
    }.getOrDefault(emptyList())

    // ════════════════════════════════════════════════════════════
    //  История правок (message_edits.old_text — снимок ДО правки)
    // ════════════════════════════════════════════════════════════

    private val editDateFmt = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault())

    /**
     * Сохраняет снимок текста ПЕРЕД правкой — вызывать из editMessage()
     * ДО обновления самого сообщения, пока старый текст ещё актуален
     * в переменной (не нужно читать его повторно из БД).
     */
    suspend fun recordEditSnapshot(messageId: Int, scope: Scope, oldPlainText: String) = runCatching {
        io { conn ->
            conn.prepareStatement(
                "INSERT INTO message_edits (message_id, scope, old_text) VALUES (?,?,?)"
            ).use { st ->
                st.setInt(1, messageId); st.setInt(2, scope.db)
                // old_text хранится тем же зашифрованным форматом, что и
                // основной text — расшифровка при чтении, шифрование при записи,
                // чтобы история правок не оказалась единственным местом с
                // сообщением в открытом виде.
                st.setString(3, Crypto.encrypt(oldPlainText))
                st.executeUpdate()
            }
        }
    }

    /** История правок сообщения, от старой к новой. */
    suspend fun editHistory(messageId: Int, scope: Scope): List<MessageEditEntry> = runCatching {
        io { conn ->
            val list = mutableListOf<MessageEditEntry>()
            conn.prepareStatement(
                "SELECT old_text, edited_at FROM message_edits WHERE message_id=? AND scope=? ORDER BY edited_at ASC"
            ).use { st ->
                st.setInt(1, messageId); st.setInt(2, scope.db)
                st.executeQuery().use { rs ->
                    while (rs.next()) {
                        val ts = rs.getTimestamp("edited_at")
                        list += MessageEditEntry(
                            oldText = safeDecrypt(rs.getString("old_text")),
                            editedAt = if (ts != null) editDateFmt.format(ts) else ""
                        )
                    }
                }
            }
            list
        }
    }.getOrDefault(emptyList())

    private fun safeDecrypt(stored: String?): String {
        if (stored.isNullOrEmpty()) return ""
        return runCatching { Crypto.decrypt(stored) }.getOrDefault(stored)
    }
}
