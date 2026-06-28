package com.pismo.messenger.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.sql.Timestamp

/**
 * Весь доступ к данным. Запросы повторяют логику WinForms-клиента
 * (LoginForm.cs, RegisterForm.cs, MainForm.cs), чтобы Android-приложение
 * работало с той же базой `bdauth` и было полностью совместимо.
 *
 * Все методы — suspend и выполняются на Dispatchers.IO.
 */
object Repository {

    private inline fun <T> useConn(block: (Connection) -> T): T =
        Db.open().use(block)

    // ── Авторизация ─────────────────────────────────────────────
    suspend fun login(login: String, password: String): User? =
        withContext(Dispatchers.IO) {
            useConn { conn ->
                conn.prepareStatement(
                    "SELECT id, Name, Surname, login, role FROM users " +
                            "WHERE login=? AND password=?"
                ).use { st ->
                    st.setString(1, login)
                    st.setString(2, password)
                    st.executeQuery().use { rs ->
                        if (rs.next()) rs.toUser() else null
                    }
                }
            }
        }

    /** @return null если успех, иначе текст ошибки. */
    suspend fun register(
        name: String, surname: String, login: String, password: String
    ): String? = withContext(Dispatchers.IO) {
        useConn { conn ->
            conn.prepareStatement("SELECT COUNT(*) FROM users WHERE login=?").use { st ->
                st.setString(1, login)
                st.executeQuery().use { rs ->
                    if (rs.next() && rs.getInt(1) > 0) return@useConn "Этот логин уже занят."
                }
            }
            conn.prepareStatement(
                "INSERT INTO users (login, password, Name, Surname, role) " +
                        "VALUES (?, ?, ?, ?, 'teacher')"
            ).use { st ->
                st.setString(1, login)
                st.setString(2, password)
                st.setString(3, name)
                st.setString(4, surname)
                st.executeUpdate()
            }
            null
        }
    }

    // ── Список диалогов и групп ─────────────────────────────────
    suspend fun loadConversations(myId: Int, isAdmin: Boolean): List<Conversation> =
        withContext(Dispatchers.IO) {
            useConn { conn ->
                val result = ArrayList<Conversation>()
                result += loadGroups(conn, myId)
                result += if (isAdmin) loadAllUsers(conn, myId)
                else loadDialogUsers(conn, myId)
                result
            }
        }

    private fun loadAllUsers(conn: Connection, myId: Int): List<Conversation> {
        val list = ArrayList<Conversation>()
        conn.prepareStatement(
            "SELECT id, Name, Surname, login FROM users WHERE id<>? ORDER BY Name"
        ).use { st ->
            st.setInt(1, myId)
            st.executeQuery().use { rs ->
                while (rs.next()) {
                    list += Conversation(
                        id = rs.getInt("id"),
                        title = buildName(rs.getString("Name"), rs.getString("Surname"), rs.getString("login")),
                        lastMessage = "",
                        unread = 0,
                        isGroup = false
                    )
                }
            }
        }
        return list
    }

    private fun loadDialogUsers(conn: Connection, myId: Int): List<Conversation> {
        val list = ArrayList<Conversation>()
        val sql = """
            SELECT u.id, u.Name, u.Surname, u.login,
                   (SELECT m2.text FROM messages m2
                    WHERE (m2.sender_id=? AND m2.receiver_id=u.id)
                       OR (m2.sender_id=u.id AND m2.receiver_id=?)
                    ORDER BY m2.created_at DESC LIMIT 1) AS last_msg,
                   SUM(CASE WHEN m.sender_id=u.id AND m.receiver_id=?
                            AND m.is_read=0 THEN 1 ELSE 0 END) AS unread,
                   MAX(m.created_at) AS last_time
            FROM users u
            LEFT JOIN messages m
                   ON (m.sender_id=? AND m.receiver_id=u.id)
                   OR (m.sender_id=u.id AND m.receiver_id=?)
            WHERE u.id<>?
            GROUP BY u.id, u.Name, u.Surname, u.login
            HAVING last_time IS NOT NULL
            ORDER BY last_time DESC, u.Name ASC
        """.trimIndent()
        conn.prepareStatement(sql).use { st ->
            for (i in 1..6) st.setInt(i, myId)
            st.executeQuery().use { rs ->
                while (rs.next()) {
                    list += Conversation(
                        id = rs.getInt("id"),
                        title = buildName(rs.getString("Name"), rs.getString("Surname"), rs.getString("login")),
                        lastMessage = rs.getString("last_msg") ?: "",
                        unread = rs.getInt("unread"),
                        isGroup = false
                    )
                }
            }
        }
        return list
    }

    private fun loadGroups(conn: Connection, myId: Int): List<Conversation> {
        val list = ArrayList<Conversation>()
        val sql = """
            SELECT gc.id, gc.name,
                   (SELECT gm2.text FROM group_messages gm2
                    WHERE gm2.group_id=gc.id
                    ORDER BY gm2.created_at DESC LIMIT 1) AS last_msg,
                   (SELECT MAX(gm3.created_at) FROM group_messages gm3
                    WHERE gm3.group_id=gc.id) AS last_time,
                   (SELECT COUNT(*) FROM group_members gmem2
                    WHERE gmem2.group_id=gc.id) AS member_count
            FROM group_chats gc
            JOIN group_members gmem ON gmem.group_id=gc.id AND gmem.user_id=?
            ORDER BY last_time DESC, gc.name ASC
        """.trimIndent()
        try {
            conn.prepareStatement(sql).use { st ->
                st.setInt(1, myId)
                st.executeQuery().use { rs ->
                    while (rs.next()) {
                        list += Conversation(
                            id = rs.getInt("id"),
                            title = rs.getString("name") ?: "Группа",
                            lastMessage = rs.getString("last_msg") ?: "",
                            unread = 0,
                            isGroup = true,
                            memberCount = rs.getInt("member_count")
                        )
                    }
                }
            }
        } catch (e: Exception) {
            // Таблиц групп может не быть в старой БД — это не критично.
        }
        return list
    }

    // ── Сообщения ───────────────────────────────────────────────
    suspend fun loadDirectMessages(myId: Int, themId: Int): List<Message> =
        withContext(Dispatchers.IO) {
            useConn { conn ->
                val list = ArrayList<Message>()
                val sql = """
                    SELECT m.id, m.sender_id, m.text, m.image_data, m.created_at,
                           TRIM(CONCAT(u.Name,' ',u.Surname)) AS sender_name, u.login
                    FROM messages m
                    JOIN users u ON u.id=m.sender_id
                    WHERE (m.sender_id=? AND m.receiver_id=?)
                       OR (m.sender_id=? AND m.receiver_id=?)
                    ORDER BY m.created_at ASC
                """.trimIndent()
                conn.prepareStatement(sql).use { st ->
                    st.setInt(1, myId); st.setInt(2, themId)
                    st.setInt(3, themId); st.setInt(4, myId)
                    st.executeQuery().use { rs -> while (rs.next()) list += rs.toMessage() }
                }
                list
            }
        }

    suspend fun loadGroupMessages(groupId: Int): List<Message> =
        withContext(Dispatchers.IO) {
            useConn { conn ->
                val list = ArrayList<Message>()
                val sql = """
                    SELECT gm.id, gm.sender_id, gm.text, gm.image_data, gm.created_at,
                           TRIM(CONCAT(u.Name,' ',u.Surname)) AS sender_name, u.login
                    FROM group_messages gm
                    JOIN users u ON u.id=gm.sender_id
                    WHERE gm.group_id=?
                    ORDER BY gm.created_at ASC
                """.trimIndent()
                conn.prepareStatement(sql).use { st ->
                    st.setInt(1, groupId)
                    st.executeQuery().use { rs -> while (rs.next()) list += rs.toMessage() }
                }
                list
            }
        }

    suspend fun sendDirect(myId: Int, themId: Int, text: String, image: ByteArray?) =
        withContext(Dispatchers.IO) {
            useConn { conn ->
                conn.prepareStatement(
                    "INSERT INTO messages (sender_id, receiver_id, text, image_data) " +
                            "VALUES (?, ?, ?, ?)"
                ).use { st ->
                    st.setInt(1, myId)
                    st.setInt(2, themId)
                    st.setString(3, text)
                    if (image != null) st.setBytes(4, image) else st.setNull(4, java.sql.Types.BLOB)
                    st.executeUpdate()
                }
            }
        }

    suspend fun sendGroup(groupId: Int, myId: Int, text: String, image: ByteArray?) =
        withContext(Dispatchers.IO) {
            useConn { conn ->
                conn.prepareStatement(
                    "INSERT INTO group_messages (group_id, sender_id, text, image_data) " +
                            "VALUES (?, ?, ?, ?)"
                ).use { st ->
                    st.setInt(1, groupId)
                    st.setInt(2, myId)
                    st.setString(3, text)
                    if (image != null) st.setBytes(4, image) else st.setNull(4, java.sql.Types.BLOB)
                    st.executeUpdate()
                }
            }
        }

    suspend fun markRead(myId: Int, themId: Int) = withContext(Dispatchers.IO) {
        runCatching {
            useConn { conn ->
                conn.prepareStatement(
                    "UPDATE messages SET is_read=1 WHERE sender_id=? AND receiver_id=? AND is_read=0"
                ).use { st ->
                    st.setInt(1, themId); st.setInt(2, myId); st.executeUpdate()
                }
            }
        }
        Unit
    }

    // ── helpers ─────────────────────────────────────────────────
    private fun buildName(name: String?, surname: String?, login: String?): String {
        val full = "${name ?: ""} ${surname ?: ""}".trim()
        return full.ifBlank { login ?: "Пользователь" }
    }

    private fun java.sql.ResultSet.toUser(): User {
        val name = getString("Name") ?: ""
        val surname = getString("Surname") ?: ""
        val login = getString("login") ?: ""
        return User(
            id = getInt("id"),
            name = name,
            surname = surname,
            login = login,
            role = (getString("role") ?: "").lowercase()
        )
    }

    private fun java.sql.ResultSet.toMessage(): Message {
        val img = getBytes("image_data")
        val name = (getString("sender_name") ?: "").ifBlank { getString("login") ?: "" }
        val ts: Timestamp? = runCatching { getTimestamp("created_at") }.getOrNull()
        return Message(
            id = getInt("id"),
            senderId = getInt("sender_id"),
            senderName = name,
            text = getString("text") ?: "",
            createdAt = ts?.toString()?.substring(0, 16) ?: "",
            hasImage = img != null && img.isNotEmpty(),
            imageData = img
        )
    }
}
