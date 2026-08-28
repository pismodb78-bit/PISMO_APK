package com.pismo.messenger.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Statement
import java.sql.Timestamp

/**
 * Полный слой доступа к данным. Запросы повторяют десктоп-клиент
 * (LoginForm.cs, RegisterForm.cs, MainForm.cs, MainForm_MessageActions.cs,
 * CreateGroupForm.cs, GroupMembersForm.cs, IncomingCallForm.cs) — Android
 * работает с той же базой `bdauth` и полностью совместим с Windows-версией.
 *
 * Все методы — suspend, выполняются на Dispatchers.IO.
 */
object Repository {

    // Новое соединение на каждый вызов, как и было изначально — см.
    // подробное объяснение в Db.kt (пул ломал кодировку/чаты на мобильной сети).
    private inline fun <T> useConn(block: (Connection) -> T): T =
        Db.open().use(block)

    private suspend fun <T> io(block: (Connection) -> T): T =
        withContext(Dispatchers.IO) { useConn(block) }

    // ════════════════════════════════════════════════════════════
    //  Авторизация / аккаунт
    // ════════════════════════════════════════════════════════════
    /**
     * Вход. РАНЬШЕ пароль сравнивался прямым текстом (WHERE password=?).
     * Десктоп-клиент недавно начал хешировать пароли новых/изменённых
     * аккаунтов в формате `pbkdf2$iterations$salt$hash` (PBKDF2-HMAC-SHA256,
     * см. PasswordHasher.kt) — часть строк в реальной БД уже в этом формате
     * (например, "admin"), часть ещё хранится обычным текстом (старые
     * аккаунты, которые ещё не меняли пароль). Поэтому логика такая:
     *   1) читаем сохранённое значение password по логину;
     *   2) если оно начинается с "pbkdf2$" — проверяем через PasswordHasher.verify;
     *      иначе — сравниваем как раньше, обычным текстом;
     *   3) если вход успешен ЧЕРЕЗ ТЕКСТОВОЕ сравнение (старый формат) —
     *      тут же перехешируем пароль и сохраняем в БД в формате pbkdf2,
     *      чтобы со временем все пароли в базе стали хешированными без
     *      необходимости просить пользователей менять пароль вручную.
     */
    suspend fun login(login: String, password: String): User? = io { conn ->
        val row = conn.prepareStatement(
            "SELECT id, Name, Surname, login, role, password FROM users WHERE login=?"
        ).use { st ->
            st.setString(1, login)
            st.executeQuery().use { rs -> if (rs.next()) rs.toUser() to rs.getString("password") else null }
        } ?: return@io null

        val (user, stored) = row
        if (stored == null) return@io null

        val ok: Boolean
        val needsRehash: Boolean
        if (PasswordHasher.isHashed(stored)) {
            ok = PasswordHasher.verify(password, stored)
            needsRehash = false
        } else {
            ok = stored == password
            needsRehash = ok // успешный вход старым текстовым паролем — самое время перехешировать
        }
        if (!ok) return@io null

        if (needsRehash) {
            runCatching {
                conn.prepareStatement("UPDATE users SET password=? WHERE id=?").use { st ->
                    st.setString(1, PasswordHasher.hash(password)); st.setInt(2, user.id); st.executeUpdate()
                }
            }
        }
        user
    }

    /** @return null если успех, иначе текст ошибки. */
    /** Регистрация — новый пароль СРАЗУ пишется в БД хешированным (см.
     *  PasswordHasher), как это уже делает десктоп-клиент. */
    suspend fun register(name: String, surname: String, login: String, password: String): String? =
        io { conn ->
            conn.prepareStatement("SELECT COUNT(*) FROM users WHERE login=?").use { st ->
                st.setString(1, login)
                st.executeQuery().use { rs ->
                    if (rs.next() && rs.getInt(1) > 0) return@io "Этот логин уже занят."
                }
            }
            conn.prepareStatement(
                "INSERT INTO users (login, password, Name, Surname, role) VALUES (?, ?, ?, ?, 'teacher')"
            ).use { st ->
                st.setString(1, login); st.setString(2, PasswordHasher.hash(password))
                st.setString(3, name); st.setString(4, surname)
                st.executeUpdate()
            }
            null
        }

    /** Смена пароля. Старый пароль сверяется так же, как и login() (понимает
     *  и pbkdf2-хеш, и старый текстовый формат), новый ВСЕГДА сохраняется
     *  уже хешированным. @return null если успех, иначе ошибка. */
    suspend fun changePassword(userId: Int, oldPass: String, newPass: String): String? = io { conn ->
        val stored = conn.prepareStatement("SELECT password FROM users WHERE id=?").use { st ->
            st.setInt(1, userId)
            st.executeQuery().use { rs ->
                if (!rs.next()) return@io "Пользователь не найден."
                rs.getString("password")
            }
        } ?: return@io "Пользователь не найден."

        val ok = if (PasswordHasher.isHashed(stored)) PasswordHasher.verify(oldPass, stored) else stored == oldPass
        if (!ok) return@io "Старый пароль неверен."

        conn.prepareStatement("UPDATE users SET password=? WHERE id=?").use { st ->
            st.setString(1, PasswordHasher.hash(newPass)); st.setInt(2, userId); st.executeUpdate()
        }
        null
    }

    /** Профиль пользователя по id. */
    suspend fun getUser(id: Int): User? = io { conn ->
        conn.prepareStatement(
            "SELECT id, Name, Surname, login, role FROM users WHERE id=?"
        ).use { st ->
            st.setInt(1, id)
            st.executeQuery().use { rs -> if (rs.next()) rs.toUser() else null }
        }
    }

    /** Обновление имени/фамилии. */
    suspend fun updateProfile(id: Int, name: String, surname: String) = io { conn ->
        conn.prepareStatement("UPDATE users SET Name=?, Surname=? WHERE id=?").use { st ->
            st.setString(1, name); st.setString(2, surname); st.setInt(3, id); st.executeUpdate()
        }
    }

    /**
     * Аватарки (users.avatar_data BLOB) — РАНЬШЕ на Android аватарки вообще
     * не читались из БД: везде рисовалась только цветная буква (Avatars.
     * apply), хотя десктоп-клиент (AvatarStore.cs) давно хранит и показывает
     * настоящие фото аватаров. Пользователь прямо указал "в бд есть аватарки
     * и их можно менять в профиле, нужно сделать это [тоже на Android]".
     * hasAvatar() — дёшево (не тянет сам BLOB) для решения, рисовать фото
     * или дефолтную букву; getAvatar() — сам блоб (PNG/JPEG, как сохранил
     * десктоп UploadMyAvatar); setAvatar() — сохранение своего нового фото.
     */
    suspend fun hasAvatar(userId: Int): Boolean = io { conn ->
        runCatching {
            conn.prepareStatement("SELECT (avatar_data IS NOT NULL) FROM users WHERE id=?").use { st ->
                st.setInt(1, userId)
                st.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
            }
        }.getOrDefault(false)
    }

    suspend fun getAvatar(userId: Int): ByteArray? = io { conn ->
        runCatching {
            conn.prepareStatement("SELECT avatar_data FROM users WHERE id=?").use { st ->
                st.setInt(1, userId)
                st.executeQuery().use { rs -> if (rs.next()) rs.getBytes(1) else null }
            }
        }.getOrNull()
    }

    suspend fun setAvatar(userId: Int, png: ByteArray): Boolean = io { conn ->
        runCatching {
            conn.prepareStatement("UPDATE users SET avatar_data=? WHERE id=?").use { st ->
                st.setBytes(1, png); st.setInt(2, userId); st.executeUpdate() > 0
            }
        }.getOrDefault(false)
    }

    // ════════════════════════════════════════════════════════════
    //  Список диалогов и групп
    // ════════════════════════════════════════════════════════════
    suspend fun loadConversations(myId: Int, isAdmin: Boolean): List<Conversation> = io { conn ->
        val result = ArrayList<Conversation>()
        result += loadGroups(conn, myId)
        // РАНЬШЕ здесь показывались ВСЕ пользователи БД сразу, без какой-либо
        // системы "добавления в друзья" — по просьбе пользователя добавлена
        // заявка/принятие (таблица friends, уже существует на реальном
        // сервере вместе с колонкой status: 0=заявка, 1=принято, десктоп её
        // тоже использует). Теперь в личных чатах показываются ТОЛЬКО
        // подтверждённые друзья (status=1) — новых людей нужно найти через
        // "Найти друзей" (см. MainActivity.searchPeople) и дождаться, пока
        // заявка будет принята. Админы по-прежнему видят весь список через
        // impersonation-сайдбар (loadAllUsers), это не менялось.
        result += loadFriendDialogs(conn, myId)
        result
    }

    /** Все пользователи (для admin-сайдбара, impersonation, добавления в группу). */
    suspend fun loadAllUsers(excludeId: Int): List<User> = io { conn ->
        val list = ArrayList<User>()
        conn.prepareStatement(
            "SELECT id, Name, Surname, login, role FROM users WHERE id<>? ORDER BY Name"
        ).use { st ->
            st.setInt(1, excludeId)
            st.executeQuery().use { rs -> while (rs.next()) list += rs.toUser() }
        }
        list
    }

    /** Личные чаты — ТОЛЬКО с подтверждёнными друзьями (friends.status=1),
     *  в обе стороны (я добавил его ИЛИ он добавил меня — не важно, кто
     *  первый отправил заявку, после принятия дружба взаимна). */
    private fun loadFriendDialogs(conn: Connection, myId: Int): List<Conversation> {
        val list = ArrayList<Conversation>()
        val sql = """
            SELECT u.id, u.Name, u.Surname, u.login,
                   (SELECT m2.text FROM messages m2
                    WHERE (m2.sender_id=? AND m2.receiver_id=u.id)
                       OR (m2.sender_id=u.id AND m2.receiver_id=?)
                    ORDER BY m2.created_at DESC LIMIT 1) AS last_msg,
                   SUM(CASE WHEN m.sender_id=u.id AND m.receiver_id=? AND m.is_read=0 THEN 1 ELSE 0 END) AS unread,
                   MAX(m.created_at) AS last_time
            FROM users u
            LEFT JOIN messages m
                   ON (m.sender_id=? AND m.receiver_id=u.id)
                   OR (m.sender_id=u.id AND m.receiver_id=?)
            WHERE u.id<>? AND EXISTS (
                SELECT 1 FROM friends f
                WHERE f.status=1 AND (
                    (f.user_id=? AND f.friend_id=u.id) OR (f.user_id=u.id AND f.friend_id=?)
                )
            )
            GROUP BY u.id, u.Name, u.Surname, u.login
            ORDER BY last_time DESC, u.Name ASC
        """.trimIndent()
        try {
            conn.prepareStatement(sql).use { st ->
                for (i in 1..8) st.setInt(i, myId)
                st.executeQuery().use { rs ->
                    while (rs.next()) list += Conversation(
                        id = rs.getInt("id"),
                        title = buildName(rs.getString("Name"), rs.getString("Surname"), rs.getString("login")),
                        lastMessage = Crypto.decrypt(rs.getString("last_msg") ?: ""),
                        unread = rs.getInt("unread"), isGroup = false
                    )
                }
            }
        } catch (e: Exception) {
            // Таблица friends почему-то недоступна — не роняем весь список
            // диалогов, просто личных чатов не будет (только группы).
        }
        return list
    }

    // ════════════════════════════════════════════════════════════
    //  Друзья / заявки в друзья (таблица friends: user_id, friend_id,
    //  status 0=заявка/1=принято). Уже существует и используется десктопом
    //  (FriendsRepository.cs) — здесь та же схема, доп. состояние "заявка"
    //  (status=0) добавлено по просьбе пользователя ("нужно найти и кинуть
    //  заявку, а не сразу видеть все чаты").
    // ════════════════════════════════════════════════════════════

    /** Статус дружбы между myId и otherId — см. FriendStatus. */
    suspend fun friendStatus(myId: Int, otherId: Int): FriendStatus = io { conn ->
        conn.prepareStatement(
            "SELECT user_id, status FROM friends WHERE (user_id=? AND friend_id=?) OR (user_id=? AND friend_id=?)"
        ).use { st ->
            st.setInt(1, myId); st.setInt(2, otherId)
            st.setInt(3, otherId); st.setInt(4, myId)
            st.executeQuery().use { rs ->
                if (!rs.next()) return@io FriendStatus.NONE
                val senderId = rs.getInt("user_id")
                val status = rs.getInt("status")
                return@io when {
                    status == 1 -> FriendStatus.FRIENDS
                    senderId == myId -> FriendStatus.OUTGOING
                    else -> FriendStatus.INCOMING
                }
            }
        }
    }

    /** Список кандидатов для "Найти друзей" — все пользователи БД, кроме
     *  меня, с их текущим статусом дружбы (для правильной кнопки в UI:
     *  "Добавить"/"Заявка отправлена"/"Принять"/"Уже друзья"). */
    suspend fun searchPeople(myId: Int, query: String): List<FriendCandidate> = io { conn ->
        val list = ArrayList<FriendCandidate>()
        val sql = if (query.isBlank())
            "SELECT id, Name, Surname, login, role FROM users WHERE id<>? ORDER BY Name"
        else
            "SELECT id, Name, Surname, login, role FROM users WHERE id<>? AND " +
                    "(Name LIKE ? OR Surname LIKE ? OR login LIKE ?) ORDER BY Name"
        val users = ArrayList<User>()
        conn.prepareStatement(sql).use { st ->
            st.setInt(1, myId)
            if (query.isNotBlank()) {
                val like = "%$query%"
                st.setString(2, like); st.setString(3, like); st.setString(4, like)
            }
            st.executeQuery().use { rs -> while (rs.next()) users += rs.toUser() }
        }
        // Статусы дружбы для всех найденных разом — один запрос вместо N.
        val statusMap = HashMap<Int, Pair<Int, Int>>() // otherId -> (senderId, status)
        if (users.isNotEmpty()) {
            runCatching {
                conn.prepareStatement("SELECT user_id, friend_id, status FROM friends WHERE user_id=? OR friend_id=?").use { st ->
                    st.setInt(1, myId); st.setInt(2, myId)
                    st.executeQuery().use { rs ->
                        while (rs.next()) {
                            val uId = rs.getInt("user_id"); val fId = rs.getInt("friend_id")
                            val other = if (uId == myId) fId else uId
                            statusMap[other] = uId to rs.getInt("status")
                        }
                    }
                }
            }
        }
        for (u in users) {
            val pair = statusMap[u.id]
            val status = when {
                pair == null -> FriendStatus.NONE
                pair.second == 1 -> FriendStatus.FRIENDS
                pair.first == myId -> FriendStatus.OUTGOING
                else -> FriendStatus.INCOMING
            }
            list += FriendCandidate(u, status)
        }
        list
    }

    /** Список входящих заявок (кто-то отправил мне, status=0, я — friend_id). */
    suspend fun incomingFriendRequests(myId: Int): List<User> = io { conn ->
        val list = ArrayList<User>()
        runCatching {
            conn.prepareStatement(
                "SELECT u.id, u.Name, u.Surname, u.login, u.role FROM friends f " +
                        "JOIN users u ON u.id=f.user_id WHERE f.friend_id=? AND f.status=0"
            ).use { st ->
                st.setInt(1, myId)
                st.executeQuery().use { rs -> while (rs.next()) list += rs.toUser() }
            }
        }
        list
    }

    /** Отправить заявку в друзья (INSERT status=0; если уже есть входящая
     *  заявка ОТ этого человека — сразу принимаем её, чтобы не плодить две
     *  встречные заявки). */
    suspend fun sendFriendRequest(myId: Int, otherId: Int) = io { conn ->
        if (myId == otherId) return@io
        val existingIncoming = conn.prepareStatement(
            "SELECT 1 FROM friends WHERE user_id=? AND friend_id=? AND status=0"
        ).use { st ->
            st.setInt(1, otherId); st.setInt(2, myId)
            st.executeQuery().use { it.next() }
        }
        if (existingIncoming) {
            acceptFriendRequestInternal(conn, otherId, myId)
        } else {
            conn.prepareStatement(
                "INSERT IGNORE INTO friends (user_id, friend_id, status) VALUES (?, ?, 0)"
            ).use { st -> st.setInt(1, myId); st.setInt(2, otherId); st.executeUpdate() }
        }
    }

    /** Принять входящую заявку (fromId → myId), помечаем status=1. */
    suspend fun acceptFriendRequest(myId: Int, fromId: Int) = io { conn ->
        acceptFriendRequestInternal(conn, fromId, myId)
    }

    private fun acceptFriendRequestInternal(conn: Connection, fromId: Int, toId: Int) {
        conn.prepareStatement(
            "UPDATE friends SET status=1 WHERE user_id=? AND friend_id=?"
        ).use { st -> st.setInt(1, fromId); st.setInt(2, toId); st.executeUpdate() }
    }

    /** Отклонить входящую заявку или удалить из друзей / отменить исходящую
     *  заявку — просто удаляем запись целиком, в любом направлении. */
    suspend fun removeFriendship(myId: Int, otherId: Int) = io { conn ->
        conn.prepareStatement(
            "DELETE FROM friends WHERE (user_id=? AND friend_id=?) OR (user_id=? AND friend_id=?)"
        ).use { st ->
            st.setInt(1, myId); st.setInt(2, otherId)
            st.setInt(3, otherId); st.setInt(4, myId)
            st.executeUpdate()
        }
    }

    // ════════════════════════════════════════════════════════════
    //  Приватность личных сообщений (user_prefs.dm_privacy) —
    //  ПЕРЕНЕСЕНО из testapk. Раньше на Android нельзя было ограничить
    //  входящие ЛС только от друзей — писать мог кто угодно, кто знал ID/логин.
    // ════════════════════════════════════════════════════════════

    suspend fun dmPrivacy(userId: Int): DmPrivacy = io { conn ->
        runCatching {
            conn.prepareStatement("SELECT dm_privacy FROM user_prefs WHERE user_id=?").use { st ->
                st.setInt(1, userId)
                st.executeQuery().use { rs -> if (rs.next()) return@io DmPrivacy.of(rs.getInt(1)) }
            }
        }
        runCatching {
            conn.prepareStatement("SELECT dm_privacy FROM users WHERE id=?").use { st ->
                st.setInt(1, userId)
                st.executeQuery().use { rs -> if (rs.next()) return@io DmPrivacy.of(rs.getInt(1)) }
            }
        }
        DmPrivacy.EVERYONE
    }

    suspend fun setDmPrivacy(userId: Int, mode: DmPrivacy) = io { conn ->
        runCatching {
            conn.prepareStatement(
                "INSERT INTO user_prefs (user_id, dm_privacy) VALUES (?, ?) ON DUPLICATE KEY UPDATE dm_privacy=?"
            ).use { st ->
                st.setInt(1, userId); st.setInt(2, mode.db); st.setInt(3, mode.db); st.executeUpdate()
            }
        }
        runCatching {
            conn.prepareStatement("UPDATE users SET dm_privacy=? WHERE id=?").use { st ->
                st.setInt(1, mode.db); st.setInt(2, userId); st.executeUpdate()
            }
        }
    }

    /** Может ли myId написать targetId личное сообщение — учитывает приватность targetId. */
    suspend fun canWriteTo(myId: Int, targetId: Int): Boolean {
        if (dmPrivacy(targetId) == DmPrivacy.EVERYONE) return true
        return friendStatus(myId, targetId) == FriendStatus.FRIENDS
    }

    private fun loadGroups(conn: Connection, myId: Int): List<Conversation> {
        val list = ArrayList<Conversation>()
        val sql = """
            SELECT gc.id, gc.name,
                   (SELECT gm2.text FROM group_messages gm2
                    WHERE gm2.group_id=gc.id ORDER BY gm2.created_at DESC LIMIT 1) AS last_msg,
                   (SELECT MAX(gm3.created_at) FROM group_messages gm3 WHERE gm3.group_id=gc.id) AS last_time,
                   (SELECT COUNT(*) FROM group_members gmem2 WHERE gmem2.group_id=gc.id) AS member_count
            FROM group_chats gc
            JOIN group_members gmem ON gmem.group_id=gc.id AND gmem.user_id=?
            ORDER BY last_time DESC, gc.name ASC
        """.trimIndent()
        try {
            conn.prepareStatement(sql).use { st ->
                st.setInt(1, myId)
                st.executeQuery().use { rs ->
                    while (rs.next()) list += Conversation(
                        id = rs.getInt("id"),
                        title = rs.getString("name") ?: "Группа",
                        lastMessage = Crypto.decrypt(rs.getString("last_msg") ?: ""),
                        unread = 0, isGroup = true,
                        memberCount = rs.getInt("member_count")
                    )
                }
            }
        } catch (e: Exception) { /* таблиц групп может не быть */ }
        return list
    }

    // ════════════════════════════════════════════════════════════
    //  Сообщения
    // ════════════════════════════════════════════════════════════
    suspend fun loadDirectMessages(myId: Int, themId: Int): List<Message> = io { conn ->
        val where = "WHERE (m.sender_id=? AND m.receiver_id=?) OR (m.sender_id=? AND m.receiver_id=?)"
        val params: (java.sql.PreparedStatement) -> Unit = { st ->
            st.setInt(1, myId); st.setInt(2, themId); st.setInt(3, themId); st.setInt(4, myId)
        }
        loadMessages(conn, "messages", where, params)
    }

    suspend fun loadGroupMessages(groupId: Int): List<Message> = io { conn ->
        loadMessages(conn, "group_messages", "WHERE m.group_id=?") { st -> st.setInt(1, groupId) }
    }

    private fun loadMessages(
        conn: Connection, table: String, where: String,
        bind: (java.sql.PreparedStatement) -> Unit
    ): List<Message> {
        // group_messages не имеет колонки is_read — подставляем 0.
        val readExpr = if (table == "messages") "m.is_read" else "0"
        // Богатый запрос (v2-схема: reply_to_id/edited_at/is_deleted + вложения).
        // has_circle — дёшево (LEFT(...,8) не тянет весь BLOB по сети) отличает
        // видео-кружок (PSMOVID1) от обычного видео-файла в той же колонке
        // video_data. См. комментарий у Message.isCircle — раньше это решалось
        // по fileName, но десктоп для кружков fileName не пишет вовсе.
        // audio_sec — длительность голосового в СЕКУНДАХ, считаем прямо на
        // сервере MySQL по размеру WAV-блоба (без скачивания самого аудио):
        // 16000 Гц * 1 канал * 2 байта/сэмпл = 32000 байт/сек, минус 44 байта
        // RIFF-заголовка (см. MediaRec.kt и десктопный WaveFormat(16000,1)).
        // РАНЬШЕ на телефоне не было видно ни длительности, ни того, играет
        // ли голосовое прямо сейчас — пользователь явно просил текст вида
        // "Голосовое сообщение (0:07)" и кнопку ▶/⏸.
        val rich = """
            SELECT m.id, m.sender_id, m.text, m.created_at,
                   m.reply_to_id, m.edited_at, m.is_deleted, $readExpr AS is_read,
                   (m.image_data IS NOT NULL) AS has_img,
                   (m.audio_data IS NOT NULL) AS has_aud,
                   GREATEST(0, ROUND((LENGTH(m.audio_data) - 44) / 32000)) AS audio_sec,
                   (m.video_data IS NOT NULL) AS has_vid,
                   (LEFT(m.video_data, 8) = 'PSMOVID1') AS has_circle,
                   (m.file_data  IS NOT NULL) AS has_file, m.file_name,
                   TRIM(CONCAT(u.Name,' ',u.Surname)) AS sender_name, u.login,
                   r.text AS reply_text,
                   TRIM(CONCAT(ru.Name,' ',ru.Surname)) AS reply_sender, ru.login AS reply_login
            FROM $table m
            JOIN users u ON u.id=m.sender_id
            LEFT JOIN $table r ON r.id=m.reply_to_id
            LEFT JOIN users ru ON ru.id=r.sender_id
            $where
            ORDER BY m.created_at ASC
        """.trimIndent()
        try {
            conn.prepareStatement(rich).use { st ->
                bind(st)
                st.executeQuery().use { rs ->
                    val list = ArrayList<Message>()
                    while (rs.next()) list += rs.toRichMessage()
                    return list
                }
            }
        } catch (e: Exception) {
            // Старая схема без v2-колонок — простой запрос.
            val basic = """
                SELECT m.id, m.sender_id, m.text, m.created_at,
                       (m.image_data IS NOT NULL) AS has_img,
                       TRIM(CONCAT(u.Name,' ',u.Surname)) AS sender_name, u.login
                FROM $table m JOIN users u ON u.id=m.sender_id
                $where ORDER BY m.created_at ASC
            """.trimIndent()
            conn.prepareStatement(basic).use { st ->
                bind(st)
                st.executeQuery().use { rs ->
                    val list = ArrayList<Message>()
                    while (rs.next()) list += rs.toBasicMessage()
                    return list
                }
            }
        }
    }

    /** Блоб вложения по требованию. column: image_data|audio_data|video_data|file_data. */
    suspend fun getAttachment(isGroup: Boolean, msgId: Int, column: String): ByteArray? = io { conn ->
        val table = if (isGroup) "group_messages" else "messages"
        conn.prepareStatement("SELECT $column FROM $table WHERE id=?").use { st ->
            st.setInt(1, msgId)
            st.executeQuery().use { rs -> if (rs.next()) rs.getBytes(1) else null }
        }
    }

    /**
     * Первые [len] байт вложения — дёшево (SUBSTRING считается на сервере
     * MySQL, по сети идёт только этот маленький кусок, а не весь BLOB).
     * Используется, чтобы по магическим байтам PSMOVID1 определить видео-
     * кружок ещё до того, как решать, скачивать ли весь ролик — раньше это
     * определялось по имени файла (fileName), но после отказа от записи
     * fileName для голосовых/кружков (см. ChatActivity.onSend) отличить
     * кружок от обычного видео по метаданным стало нечем.
     */
    suspend fun getAttachmentHeader(isGroup: Boolean, msgId: Int, column: String, len: Int): ByteArray? = io { conn ->
        val table = if (isGroup) "group_messages" else "messages"
        conn.prepareStatement("SELECT SUBSTRING($column, 1, ?) FROM $table WHERE id=?").use { st ->
            st.setInt(1, len); st.setInt(2, msgId)
            st.executeQuery().use { rs -> if (rs.next()) rs.getBytes(1) else null }
        }
    }

    suspend fun sendDirect(
        myId: Int, themId: Int, text: String,
        image: ByteArray? = null, audio: ByteArray? = null,
        video: ByteArray? = null, file: ByteArray? = null, fileName: String? = null,
        replyToId: Int = -1, encrypt: Boolean = true
    ) = io { conn ->
        val t = if (encrypt) Crypto.encrypt(text) else text
        insertMessage(conn, "messages", "receiver_id", themId, myId, t,
            image, audio, video, file, fileName, replyToId)
    }

    suspend fun sendGroup(
        groupId: Int, myId: Int, text: String,
        image: ByteArray? = null, audio: ByteArray? = null,
        video: ByteArray? = null, file: ByteArray? = null, fileName: String? = null,
        replyToId: Int = -1, encrypt: Boolean = true
    ) = io { conn ->
        val t = if (encrypt) Crypto.encrypt(text) else text
        insertMessage(conn, "group_messages", "group_id", groupId, myId, t,
            image, audio, video, file, fileName, replyToId)
    }

    private fun insertMessage(
        conn: Connection, table: String, targetCol: String, targetVal: Int,
        senderId: Int, text: String,
        image: ByteArray?, audio: ByteArray?, video: ByteArray?,
        file: ByteArray?, fileName: String?, replyToId: Int
    ) {
        // Пытаемся вставить со всеми колонками; при отсутствии v2-колонок — упрощаем.
        val full = "INSERT INTO $table ($targetCol, sender_id, text, image_data, audio_data, " +
                "video_data, file_data, file_name, reply_to_id) VALUES (?,?,?,?,?,?,?,?,?)"
        try {
            conn.prepareStatement(full).use { st ->
                st.setInt(1, targetVal); st.setInt(2, senderId); st.setString(3, text)
                setBlob(st, 4, image); setBlob(st, 5, audio); setBlob(st, 6, video)
                setBlob(st, 7, file)
                if (fileName != null) st.setString(8, fileName) else st.setNull(8, java.sql.Types.VARCHAR)
                if (replyToId > 0) st.setInt(9, replyToId) else st.setNull(9, java.sql.Types.INTEGER)
                st.executeUpdate()
            }
        } catch (e: Exception) {
            conn.prepareStatement(
                "INSERT INTO $table ($targetCol, sender_id, text, image_data) VALUES (?,?,?,?)"
            ).use { st ->
                st.setInt(1, targetVal); st.setInt(2, senderId); st.setString(3, text)
                setBlob(st, 4, image)
                st.executeUpdate()
            }
        }
    }

    suspend fun editMessage(isGroup: Boolean, msgId: Int, newText: String) = io { conn ->
        val table = if (isGroup) "group_messages" else "messages"
        conn.prepareStatement("UPDATE $table SET text=?, edited_at=NOW() WHERE id=?").use { st ->
            st.setString(1, Crypto.encrypt(newText)); st.setInt(2, msgId); st.executeUpdate()
        }
    }

    /** Мягкое удаление — как в десктопе. */
    suspend fun deleteMessage(isGroup: Boolean, msgId: Int) = io { conn ->
        val table = if (isGroup) "group_messages" else "messages"
        val soft = "UPDATE $table SET is_deleted=1, text='[сообщение удалено]', " +
                "image_data=NULL, audio_data=NULL, video_data=NULL WHERE id=?"
        try {
            conn.prepareStatement(soft).use { st -> st.setInt(1, msgId); st.executeUpdate() }
        } catch (e: Exception) {
            conn.prepareStatement("DELETE FROM $table WHERE id=?").use { st ->
                st.setInt(1, msgId); st.executeUpdate()
            }
        }
    }

    suspend fun deleteConversation(myId: Int, partnerId: Int) = io { conn ->
        conn.prepareStatement(
            "DELETE FROM messages WHERE (sender_id=? AND receiver_id=?) OR (sender_id=? AND receiver_id=?)"
        ).use { st ->
            st.setInt(1, myId); st.setInt(2, partnerId); st.setInt(3, partnerId); st.setInt(4, myId)
            st.executeUpdate()
        }
    }

    suspend fun markRead(myId: Int, themId: Int): Unit = withContext(Dispatchers.IO) {
        runCatching {
            useConn { conn ->
                conn.prepareStatement(
                    "UPDATE messages SET is_read=1 WHERE sender_id=? AND receiver_id=? AND is_read=0"
                ).use { st -> st.setInt(1, themId); st.setInt(2, myId); st.executeUpdate() }
            }
        }
        Unit
    }

    // ════════════════════════════════════════════════════════════
    //  Push-уведомления (FCM) — таблица user_devices (новая, миграция id=12
    //  "user_devices: FCM push-токены Android" в schema_migrations).
    //
    //  РАНЬШЕ на Android не было вообще никакого способа разбудить
    //  приложение, если процесс полностью убит системой — единственный canal
    //  доставки был WS-релей (net/RealtimeClient.kt), а он работает ТОЛЬКО
    //  пока приложение открыто/на переднем плане (см. ANDROID_AUDIT.md,
    //  раздел 5 "WS + FCM для пушей в фоне"). Десктоп этой проблемы не имеет
    //  вообще (WinForms-процесс обычно не завершается системой принудительно
    //  на фоне, как это делает Android battery-optimization), поэтому ЭТА
    //  таблица — Android-специфичное дополнение к схеме, у десктопа нет и не
    //  должно быть аналога (там нечего слать через FCM).
    //
    //  ВАЖНО про безопасность: сама отправка push (вызов Firebase Admin SDK
    //  с ключом сервисного аккаунта) НЕ МОЖЕТ находиться в этом файле и вообще
    //  в APK — Admin-ключ даёт полный доступ к проекту Firebase, поэтому он
    //  живёт ТОЛЬКО на сервере (ws-server), а не на телефоне. Android здесь
    //  только СОХРАНЯЕТ свой токен в БД, чтобы сервер знал, куда слать —
    //  саму отправку делает серверный код (см. ws-server/server.js).
    // ════════════════════════════════════════════════════════════
    suspend fun saveFcmToken(userId: Int, token: String) = io { conn ->
        conn.prepareStatement(
            "INSERT INTO user_devices (user_id, fcm_token, platform) VALUES (?, ?, 'android') " +
                    "ON DUPLICATE KEY UPDATE updated_at=NOW()"
        ).use { st -> st.setInt(1, userId); st.setString(2, token); st.executeUpdate() }
    }

    /** Удаляет ИМЕННО этот токен у ЛЮБОГО пользователя, у которого он мог
     *  остаться от предыдущего входа на этом же устройстве (например, если
     *  на одном телефоне сначала заходили одним аккаунтом, вышли, зашли
     *  другим) — иначе push от чужих сообщений мог бы продолжать сыпаться
     *  на устройство человека, который уже вышел из того аккаунта. */
    suspend fun clearFcmTokenEverywhere(token: String) = io { conn ->
        conn.prepareStatement("DELETE FROM user_devices WHERE fcm_token=?")
            .use { st -> st.setString(1, token); st.executeUpdate() }
    }

    // ════════════════════════════════════════════════════════════
    //  Блокировки
    // ════════════════════════════════════════════════════════════
    suspend fun isBlocked(blockerId: Int, blockedId: Int): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            useConn { conn ->
                conn.prepareStatement(
                    "SELECT 1 FROM user_blocks WHERE blocker_id=? AND blocked_id=? LIMIT 1"
                ).use { st ->
                    st.setInt(1, blockerId); st.setInt(2, blockedId)
                    st.executeQuery().use { rs -> rs.next() }
                }
            }
        }.getOrDefault(false)
    }

    suspend fun block(blockerId: Int, blockedId: Int) = io { conn ->
        conn.prepareStatement(
            "INSERT IGNORE INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)"
        ).use { st -> st.setInt(1, blockerId); st.setInt(2, blockedId); st.executeUpdate() }
    }

    suspend fun unblock(blockerId: Int, blockedId: Int) = io { conn ->
        conn.prepareStatement(
            "DELETE FROM user_blocks WHERE blocker_id=? AND blocked_id=?"
        ).use { st -> st.setInt(1, blockerId); st.setInt(2, blockedId); st.executeUpdate() }
    }

    // ════════════════════════════════════════════════════════════
    //  Группы
    // ════════════════════════════════════════════════════════════
    suspend fun createGroup(name: String, creatorId: Int, memberIds: List<Int>): Int = io { conn ->
        val gid: Int
        conn.prepareStatement(
            "INSERT INTO group_chats (name, created_by) VALUES (?, ?)",
            Statement.RETURN_GENERATED_KEYS
        ).use { st ->
            st.setString(1, name); st.setInt(2, creatorId); st.executeUpdate()
            st.generatedKeys.use { k -> k.next(); gid = k.getInt(1) }
        }
        conn.prepareStatement(
            "INSERT INTO group_members (group_id, user_id, is_admin) VALUES (?, ?, 1)"
        ).use { st -> st.setInt(1, gid); st.setInt(2, creatorId); st.executeUpdate() }
        for (uid in memberIds.filter { it != creatorId }) {
            conn.prepareStatement(
                "INSERT INTO group_members (group_id, user_id, is_admin) VALUES (?, ?, 0)"
            ).use { st -> st.setInt(1, gid); st.setInt(2, uid); st.executeUpdate() }
        }
        gid
    }

    suspend fun loadGroupMembers(groupId: Int): List<User> = io { conn ->
        val list = ArrayList<User>()
        conn.prepareStatement(
            """SELECT u.id, u.Name, u.Surname, u.login, u.role, gm.is_admin
               FROM users u JOIN group_members gm ON gm.user_id=u.id
               WHERE gm.group_id=? ORDER BY gm.is_admin DESC, u.Name ASC"""
        ).use { st ->
            st.setInt(1, groupId)
            st.executeQuery().use { rs ->
                while (rs.next()) list += rs.toUser().copy(isGroupAdmin = rs.getBoolean("is_admin"))
            }
        }
        list
    }

    suspend fun usersNotInGroup(groupId: Int): List<User> = io { conn ->
        val list = ArrayList<User>()
        conn.prepareStatement(
            """SELECT id, Name, Surname, login, role FROM users
               WHERE id NOT IN (SELECT user_id FROM group_members WHERE group_id=?) ORDER BY Name"""
        ).use { st ->
            st.setInt(1, groupId)
            st.executeQuery().use { rs -> while (rs.next()) list += rs.toUser() }
        }
        list
    }

    suspend fun addGroupMember(groupId: Int, userId: Int) = io { conn ->
        conn.prepareStatement(
            "INSERT IGNORE INTO group_members (group_id, user_id, is_admin) VALUES (?, ?, 0)"
        ).use { st -> st.setInt(1, groupId); st.setInt(2, userId); st.executeUpdate() }
    }

    suspend fun removeGroupMember(groupId: Int, userId: Int) = io { conn ->
        conn.prepareStatement(
            "DELETE FROM group_members WHERE group_id=? AND user_id=?"
        ).use { st -> st.setInt(1, groupId); st.setInt(2, userId); st.executeUpdate() }
    }

    suspend fun setGroupAdmin(groupId: Int, userId: Int, admin: Boolean) = io { conn ->
        conn.prepareStatement(
            "UPDATE group_members SET is_admin=? WHERE group_id=? AND user_id=?"
        ).use { st -> st.setInt(1, if (admin) 1 else 0); st.setInt(2, groupId); st.setInt(3, userId); st.executeUpdate() }
    }

    suspend fun isGroupAdmin(groupId: Int, userId: Int): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            useConn { conn ->
                conn.prepareStatement(
                    "SELECT is_admin FROM group_members WHERE group_id=? AND user_id=?"
                ).use { st ->
                    st.setInt(1, groupId); st.setInt(2, userId)
                    st.executeQuery().use { rs -> rs.next() && rs.getBoolean(1) }
                }
            }
        }.getOrDefault(false)
    }

    suspend fun groupCreator(groupId: Int): Int = withContext(Dispatchers.IO) {
        runCatching {
            useConn { conn ->
                conn.prepareStatement("SELECT created_by FROM group_chats WHERE id=?").use { st ->
                    st.setInt(1, groupId)
                    st.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else -1 }
                }
            }
        }.getOrDefault(-1)
    }

    suspend fun leaveGroup(groupId: Int, userId: Int) = removeGroupMember(groupId, userId)

    suspend fun deleteGroup(groupId: Int) = io { conn ->
        conn.prepareStatement("DELETE FROM group_messages WHERE group_id=?").use { st ->
            st.setInt(1, groupId); st.executeUpdate()
        }
        conn.prepareStatement("DELETE FROM group_members WHERE group_id=?").use { st ->
            st.setInt(1, groupId); st.executeUpdate()
        }
        conn.prepareStatement("DELETE FROM group_chats WHERE id=?").use { st ->
            st.setInt(1, groupId); st.executeUpdate()
        }
    }

    // ════════════════════════════════════════════════════════════
    //  Звонки (сигнализация через таблицу call_sessions)
    // ════════════════════════════════════════════════════════════
    suspend fun startCall(callerId: Int, calleeId: Int, groupId: Int, withVideo: Boolean): Int = io { conn ->
        var sid = -1
        conn.prepareStatement(
            "INSERT INTO call_sessions (caller_id, callee_id, group_id, status, has_video) " +
                    "VALUES (?, ?, ?, 'ringing', ?)",
            Statement.RETURN_GENERATED_KEYS
        ).use { st ->
            st.setInt(1, callerId)
            if (calleeId > 0) st.setInt(2, calleeId) else st.setNull(2, java.sql.Types.INTEGER)
            if (groupId >= 0) st.setInt(3, groupId) else st.setNull(3, java.sql.Types.INTEGER)
            st.setInt(4, if (withVideo) 1 else 0)
            st.executeUpdate()
            st.generatedKeys.use { k -> if (k.next()) sid = k.getInt(1) }
        }
        sid
    }

    /**
     * Опрос входящего звонка для пользователя (status='ringing').
     *
     * Защиты от "фантомного" звонка при запуске приложения:
     *  - myId<=0 (сессия ещё не установлена/только запустились) — не опрашиваем вовсе;
     *  - callee_id<=0 (звонок без адресата, например старая/битая запись) — игнорируем;
     *  - звонок старше 45 сек считается пропущенным — не показываем всплывающий экран
     *    на давно забытую запись, которая осталась в БД (никто её не завершил).
     */
    suspend fun pollIncomingCall(myId: Int): CallSession? {
        if (myId <= 0) return null
        return withContext(Dispatchers.IO) {
        runCatching {
            useConn { conn ->
                conn.prepareStatement(
                    """SELECT cs.id, cs.caller_id, cs.callee_id, cs.group_id, cs.status, cs.has_video,
                              TRIM(CONCAT(u.Name,' ',u.Surname)) AS caller_name, u.login
                       FROM call_sessions cs JOIN users u ON u.id=cs.caller_id
                       WHERE cs.status='ringing' AND cs.callee_id=? AND cs.callee_id>0
                             AND cs.created_at > (NOW() - INTERVAL 45 SECOND)
                       ORDER BY cs.id DESC LIMIT 1"""
                ).use { st ->
                    st.setInt(1, myId)
                    st.executeQuery().use { rs ->
                        if (rs.next()) CallSession(
                            id = rs.getInt("id"),
                            callerId = rs.getInt("caller_id"),
                            calleeId = rs.getInt("callee_id"),
                            groupId = rs.getInt("group_id"),
                            status = rs.getString("status") ?: "",
                            hasVideo = rs.getInt("has_video") == 1,
                            callerName = (rs.getString("caller_name") ?: "").ifBlank { rs.getString("login") ?: "" }
                        ) else null
                    }
                }
            }
        }.getOrNull()
        }
    }

    suspend fun callStatus(sessionId: Int): String = withContext(Dispatchers.IO) {
        runCatching {
            useConn { conn ->
                conn.prepareStatement("SELECT status FROM call_sessions WHERE id=?").use { st ->
                    st.setInt(1, sessionId)
                    st.executeQuery().use { rs -> if (rs.next()) rs.getString(1) ?: "" else "ended" }
                }
            }
        }.getOrDefault("ended")
    }

    suspend fun setCallStatus(sessionId: Int, status: String) = io { conn ->
        val sql = when (status) {
            "active" -> "UPDATE call_sessions SET status='active', answered_at=NOW() WHERE id=?"
            else -> "UPDATE call_sessions SET status=?, ended_at=NOW() WHERE id=?"
        }
        conn.prepareStatement(sql).use { st ->
            if (status == "active") st.setInt(1, sessionId)
            else { st.setString(1, status); st.setInt(2, sessionId) }
            st.executeUpdate()
        }
    }

    // ── WebRTC-сигнализация через БД ────────────────────────────
    suspend fun setSdp(sessionId: Int, isOffer: Boolean, sdp: String) = io { conn ->
        val col = if (isOffer) "sdp_offer" else "sdp_answer"
        conn.prepareStatement("UPDATE call_sessions SET $col=? WHERE id=?").use { st ->
            st.setString(1, sdp); st.setInt(2, sessionId); st.executeUpdate()
        }
    }

    suspend fun getSdp(sessionId: Int, isOffer: Boolean): String? = withContext(Dispatchers.IO) {
        val col = if (isOffer) "sdp_offer" else "sdp_answer"
        runCatching {
            useConn { conn ->
                conn.prepareStatement("SELECT $col FROM call_sessions WHERE id=?").use { st ->
                    st.setInt(1, sessionId)
                    st.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
                }
            }
        }.getOrNull()
    }

    suspend fun addIce(sessionId: Int, senderId: Int, candidate: String) = io { conn ->
        conn.prepareStatement(
            "INSERT INTO call_ice (call_id, sender_id, candidate) VALUES (?, ?, ?)"
        ).use { st ->
            st.setInt(1, sessionId); st.setInt(2, senderId); st.setString(3, candidate); st.executeUpdate()
        }
    }

    /** ICE-кандидаты собеседника после afterId. @return пары (id, candidate). */
    suspend fun getIce(sessionId: Int, exceptSenderId: Int, afterId: Int): List<Pair<Int, String>> =
        withContext(Dispatchers.IO) {
            runCatching {
                useConn { conn ->
                    val list = ArrayList<Pair<Int, String>>()
                    conn.prepareStatement(
                        "SELECT id, candidate FROM call_ice WHERE call_id=? AND sender_id<>? AND id>? ORDER BY id ASC"
                    ).use { st ->
                        st.setInt(1, sessionId); st.setInt(2, exceptSenderId); st.setInt(3, afterId)
                        st.executeQuery().use { rs ->
                            while (rs.next()) list += rs.getInt(1) to (rs.getString(2) ?: "")
                        }
                    }
                    list
                }
            }.getOrDefault(emptyList())
        }

    // ════════════════════════════════════════════════════════════
    //  helpers
    // ════════════════════════════════════════════════════════════
    private fun buildName(name: String?, surname: String?, login: String?): String {
        val full = "${name ?: ""} ${surname ?: ""}".trim()
        return full.ifBlank { login ?: "Пользователь" }
    }

    private fun setBlob(st: java.sql.PreparedStatement, idx: Int, data: ByteArray?) {
        if (data != null) st.setBytes(idx, data) else st.setNull(idx, java.sql.Types.BLOB)
    }

    private fun ResultSet.toUser(): User = User(
        id = getInt("id"),
        name = getString("Name") ?: "",
        surname = getString("Surname") ?: "",
        login = getString("login") ?: "",
        role = (runCatching { getString("role") }.getOrNull() ?: "").lowercase()
    )

    private fun attachOf(rs: ResultSet): AttachKind = when {
        runCatching { rs.getBoolean("has_img") }.getOrDefault(false) -> AttachKind.IMAGE
        runCatching { rs.getBoolean("has_aud") }.getOrDefault(false) -> AttachKind.AUDIO
        runCatching { rs.getBoolean("has_vid") }.getOrDefault(false) -> AttachKind.VIDEO
        runCatching { rs.getBoolean("has_file") }.getOrDefault(false) -> AttachKind.FILE
        else -> AttachKind.NONE
    }

    private fun ResultSet.timeStr(): String {
        val ts: Timestamp? = runCatching { getTimestamp("created_at") }.getOrNull()
        return ts?.toString()?.let { if (it.length >= 16) it.substring(0, 16) else it } ?: ""
    }

    private fun ResultSet.senderStr(): String =
        (getString("sender_name") ?: "").ifBlank { getString("login") ?: "" }

    private fun ResultSet.toBasicMessage(): Message = Message(
        id = getInt("id"),
        senderId = getInt("sender_id"),
        senderName = senderStr(),
        text = Crypto.decrypt(getString("text") ?: ""),
        createdAt = timeStr(),
        attach = attachOf(this)
    )

    private fun ResultSet.toRichMessage(): Message {
        val replyText = getString("reply_text")?.let { Crypto.decrypt(it) }
        val replySender = runCatching {
            (getString("reply_sender") ?: "").ifBlank { getString("reply_login") ?: "" }
        }.getOrNull()
        return Message(
            id = getInt("id"),
            senderId = getInt("sender_id"),
            senderName = senderStr(),
            text = Crypto.decrypt(getString("text") ?: ""),
            createdAt = timeStr(),
            attach = attachOf(this),
            fileName = getString("file_name"),
            isEdited = runCatching { getTimestamp("edited_at") != null }.getOrDefault(false),
            isDeleted = runCatching { getBoolean("is_deleted") }.getOrDefault(false),
            isRead = runCatching { getBoolean("is_read") }.getOrDefault(false),
            replyToId = runCatching { getInt("reply_to_id") }.getOrDefault(0).let { if (wasNull()) -1 else it },
            replyPreview = replyText,
            replySender = replySender,
            isCircle = runCatching { getBoolean("has_circle") }.getOrDefault(false),
            audioDurationSec = runCatching { getInt("audio_sec") }.getOrDefault(-1)
                .let { if (wasNull()) -1 else it }
        )
    }
}
