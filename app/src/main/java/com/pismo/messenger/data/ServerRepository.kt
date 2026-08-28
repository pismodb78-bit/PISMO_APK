package com.pismo.messenger.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.sql.Statement

/**
 * Доступ к «серверам» (Discord-style) — та же MySQL-схема, что и десктоп-
 * клиент PISMO_MESSENDGER (см. scripts/servers_migration.sql,
 * server_media_migration.sql, server_reply_migration.sql,
 * voice_presence_migration.sql): таблицы servers, server_members,
 * server_channels, server_messages, server_roles, server_bans,
 * voice_presence.
 *
 * Голосовые каналы в этой версии реализованы как список "кто сейчас в
 * эфире" (voice_presence, heartbeat раз в 10 сек, TTL 20 сек — как в
 * десктопе), а сам звонок использует уже готовый 1-к-1/групповой
 * WebRTC-пайплайн (WebRtcClient/CallActivity), только "комната" = участники
 * канала, а не собеседник по call_sessions.callee_id.
 */
object ServerRepository {

    // Новое соединение на каждый вызов — та же схема, что и в Repository
    // (см. Db.kt: пул соединений ломал кодировку на нестабильной мобильной сети).
    private inline fun <T> useConn(block: (Connection) -> T): T =
        Db.open().use(block)

    private suspend fun <T> io(block: (Connection) -> T): T =
        withContext(Dispatchers.IO) { useConn(block) }

    @Volatile private var ensured = false

    /**
     * true если таблицы серверов доступны для использования. Если их ещё нет
     * (например, приложение впервые подключено к базе без десктоп-клиента),
     * создаёт их сама — та же схема, что в scripts/servers_migration.sql /
     * server_media_migration.sql / server_reply_migration.sql /
     * voice_presence_migration.sql десктоп-клиента, поэтому оба клиента
     * остаются совместимы независимо от того, кто первый создал таблицы.
     */
    suspend fun isAvailable(): Boolean = withContext(Dispatchers.IO) {
        if (ensured) return@withContext true
        runCatching {
            useConn { conn -> ensureTables(conn) }
            ensured = true
            true
        }.getOrElse {
            // Не удалось создать (нет прав DDL и т.п.) — проверяем, вдруг уже существуют.
            runCatching {
                useConn { conn ->
                    conn.prepareStatement(
                        "SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='servers'"
                    ).use { st -> st.executeQuery().use { rs -> rs.next() } }
                }
            }.getOrDefault(false)
        }
    }

    private fun ensureTables(conn: Connection) {
        conn.createStatement().use { st ->
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS servers (
                  id INT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  name VARCHAR(120) NOT NULL,
                  owner_id INT UNSIGNED NOT NULL,
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.trimIndent()
            )
            // emoji — НОВАЯ колонка (не было ни на ПК, ни в testapk), см.
            // подробный комментарий у data class Server.emoji. Добавляется
            // безопасно: сначала проверяем, что колонки ещё нет (ALTER TABLE
            // ADD COLUMN без IF NOT EXISTS на старых MySQL кидает ошибку,
            // если колонка уже есть — тем же паттерном пользуется остальная
            // схема серверов, см. server_channels.user_limit).
            val hasEmoji = runCatching {
                conn.prepareStatement(
                    "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='servers' AND COLUMN_NAME='emoji'"
                ).use { ps -> ps.executeQuery().use { rs -> rs.next() && rs.getInt(1) > 0 } }
            }.getOrDefault(true) // если проверить не удалось — не пытаемся ALTER, чтобы не упасть
            if (!hasEmoji) {
                runCatching { st.execute("ALTER TABLE servers ADD COLUMN emoji VARCHAR(16) NOT NULL DEFAULT ''") }
            }
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS server_roles (
                  id INT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  server_id INT UNSIGNED NOT NULL,
                  name VARCHAR(80) NOT NULL,
                  color VARCHAR(9) NOT NULL DEFAULT '#99AAB5',
                  can_ban TINYINT(1) NOT NULL DEFAULT 0,
                  can_kick TINYINT(1) NOT NULL DEFAULT 0,
                  can_mute TINYINT(1) NOT NULL DEFAULT 0,
                  can_manage TINYINT(1) NOT NULL DEFAULT 0,
                  position INT NOT NULL DEFAULT 0,
                  KEY idx_srv (server_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS server_members (
                  id INT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  server_id INT UNSIGNED NOT NULL,
                  user_id INT UNSIGNED NOT NULL,
                  role_id INT UNSIGNED NULL DEFAULT NULL,
                  muted_notifs TINYINT(1) NOT NULL DEFAULT 0,
                  joined_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  UNIQUE KEY uq_member (server_id,user_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS server_channels (
                  id INT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  server_id INT UNSIGNED NOT NULL,
                  name VARCHAR(120) NOT NULL,
                  type VARCHAR(10) NOT NULL DEFAULT 'text',
                  position INT NOT NULL DEFAULT 0,
                  KEY idx_srv (server_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS server_messages (
                  id INT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  channel_id INT UNSIGNED NOT NULL,
                  sender_id INT UNSIGNED NOT NULL,
                  text MEDIUMTEXT NULL,
                  reply_to_id INT NULL,
                  image_data LONGBLOB NULL,
                  audio_data LONGBLOB NULL,
                  video_data LONGBLOB NULL,
                  file_data LONGBLOB NULL,
                  file_name VARCHAR(255) NULL,
                  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  KEY idx_ch (channel_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS server_bans (
                  id INT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
                  server_id INT UNSIGNED NOT NULL,
                  user_id INT UNSIGNED NOT NULL,
                  UNIQUE KEY uq_ban (server_id,user_id)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS voice_presence (
                  channel_id INT NOT NULL,
                  user_id INT NOT NULL,
                  joined_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  last_seen DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  streaming TINYINT NOT NULL DEFAULT 0,
                  PRIMARY KEY (channel_id, user_id),
                  INDEX idx_channel (channel_id),
                  INDEX idx_seen (last_seen)
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """.trimIndent()
            )
        }
    }

    // ────────────────────────────────────────────────────────────
    //  Серверы
    // ────────────────────────────────────────────────────────────
    suspend fun myServers(myId: Int): List<Server> = io { conn ->
        val list = ArrayList<Server>()
        // emoji читаем отдельным try — вдруг на другом окружении ensureTables()
        // ещё не успел добавить колонку (ensured=true кеширует успех ПОСЛЕ
        // первого удачного вызова, но гонка теоретически возможна).
        val sql = runCatching {
            "SELECT s.id, s.name, s.owner_id, s.emoji FROM servers s " +
                    "JOIN server_members m ON m.server_id=s.id WHERE m.user_id=? ORDER BY s.id"
        }.getOrThrow()
        try {
            conn.prepareStatement(sql).use { st ->
                st.setInt(1, myId)
                st.executeQuery().use { rs ->
                    while (rs.next()) list += Server(
                        rs.getInt("id"), rs.getString("name") ?: "", rs.getInt("owner_id"),
                        emoji = runCatching { rs.getString("emoji") ?: "" }.getOrDefault("")
                    )
                }
            }
        } catch (e: Exception) {
            // Колонки emoji ещё нет на этом сервере — падаем на старый запрос без неё.
            conn.prepareStatement(
                "SELECT s.id, s.name, s.owner_id FROM servers s " +
                        "JOIN server_members m ON m.server_id=s.id WHERE m.user_id=? ORDER BY s.id"
            ).use { st ->
                st.setInt(1, myId)
                st.executeQuery().use { rs ->
                    while (rs.next()) list += Server(rs.getInt("id"), rs.getString("name") ?: "", rs.getInt("owner_id"))
                }
            }
        }
        list
    }

    suspend fun createServer(name: String, ownerId: Int, emoji: String = ""): Int = io { conn ->
        var sid = -1
        try {
            conn.prepareStatement(
                "INSERT INTO servers (name, owner_id, emoji) VALUES (?, ?, ?)", Statement.RETURN_GENERATED_KEYS
            ).use { st ->
                st.setString(1, name); st.setInt(2, ownerId); st.setString(3, emoji); st.executeUpdate()
                st.generatedKeys.use { k -> if (k.next()) sid = k.getInt(1) }
            }
        } catch (e: Exception) {
            conn.prepareStatement(
                "INSERT INTO servers (name, owner_id) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS
            ).use { st ->
                st.setString(1, name); st.setInt(2, ownerId); st.executeUpdate()
                st.generatedKeys.use { k -> if (k.next()) sid = k.getInt(1) }
            }
        }
        if (sid > 0) {
            conn.prepareStatement("INSERT INTO server_members (server_id, user_id) VALUES (?, ?)").use { st ->
                st.setInt(1, sid); st.setInt(2, ownerId); st.executeUpdate()
            }
            // Каналы по умолчанию — как в десктопе (CreateServer в ServersForm.cs).
            conn.prepareStatement(
                "INSERT INTO server_channels (server_id,name,type,position) VALUES (?,?,?,0),(?,?,?,1)"
            ).use { st ->
                st.setInt(1, sid); st.setString(2, "основной"); st.setString(3, "text")
                st.setInt(4, sid); st.setString(5, "Общий"); st.setString(6, "voice")
                st.executeUpdate()
            }
        }
        sid
    }

    /** @return null если успех, иначе текст ошибки для показа пользователю. */
    suspend fun joinServer(serverId: Int, userId: Int): String? = io { conn ->
        conn.prepareStatement("SELECT 1 FROM server_bans WHERE server_id=? AND user_id=?").use { st ->
            st.setInt(1, serverId); st.setInt(2, userId)
            st.executeQuery().use { rs -> if (rs.next()) return@io "Вы забанены на этом сервере." }
        }
        conn.prepareStatement("SELECT name FROM servers WHERE id=?").use { st ->
            st.setInt(1, serverId)
            st.executeQuery().use { rs -> if (!rs.next()) return@io "Сервер не найден." }
        }
        conn.prepareStatement("INSERT IGNORE INTO server_members (server_id,user_id) VALUES (?,?)").use { st ->
            st.setInt(1, serverId); st.setInt(2, userId); st.executeUpdate()
        }
        null
    }

    suspend fun leaveServer(serverId: Int, userId: Int) = io { conn ->
        conn.prepareStatement("DELETE FROM server_members WHERE server_id=? AND user_id=?").use { st ->
            st.setInt(1, serverId); st.setInt(2, userId); st.executeUpdate()
        }
    }

    suspend fun deleteServer(serverId: Int) = io { conn ->
        conn.prepareStatement(
            "DELETE FROM server_messages WHERE channel_id IN (SELECT id FROM server_channels WHERE server_id=?)"
        ).use { st -> st.setInt(1, serverId); st.executeUpdate() }
        conn.prepareStatement("DELETE FROM voice_presence WHERE channel_id IN (SELECT id FROM server_channels WHERE server_id=?)").use { st ->
            st.setInt(1, serverId); st.executeUpdate()
        }
        conn.prepareStatement("DELETE FROM server_channels WHERE server_id=?").use { st -> st.setInt(1, serverId); st.executeUpdate() }
        conn.prepareStatement("DELETE FROM server_members WHERE server_id=?").use { st -> st.setInt(1, serverId); st.executeUpdate() }
        conn.prepareStatement("DELETE FROM server_roles WHERE server_id=?").use { st -> st.setInt(1, serverId); st.executeUpdate() }
        conn.prepareStatement("DELETE FROM server_bans WHERE server_id=?").use { st -> st.setInt(1, serverId); st.executeUpdate() }
        conn.prepareStatement("DELETE FROM servers WHERE id=?").use { st -> st.setInt(1, serverId); st.executeUpdate() }
    }

    // ────────────────────────────────────────────────────────────
    //  Каналы
    // ────────────────────────────────────────────────────────────
    suspend fun channels(serverId: Int): List<ServerChannel> = io { conn ->
        val list = ArrayList<ServerChannel>()
        conn.prepareStatement(
            "SELECT id,name,type,position FROM server_channels WHERE server_id=? ORDER BY position,id"
        ).use { st ->
            st.setInt(1, serverId)
            st.executeQuery().use { rs ->
                while (rs.next()) list += ServerChannel(
                    id = rs.getInt("id"), serverId = serverId, name = rs.getString("name") ?: "",
                    type = if ((rs.getString("type") ?: "text") == "voice") ChannelType.VOICE else ChannelType.TEXT,
                    position = rs.getInt("position")
                )
            }
        }
        list
    }

    suspend fun createChannel(serverId: Int, name: String, voice: Boolean) = io { conn ->
        conn.prepareStatement(
            "INSERT INTO server_channels (server_id,name,type,position) VALUES (?,?,?,99)"
        ).use { st ->
            st.setInt(1, serverId); st.setString(2, name); st.setString(3, if (voice) "voice" else "text")
            st.executeUpdate()
        }
    }

    suspend fun deleteChannel(channelId: Int) = io { conn ->
        conn.prepareStatement("DELETE FROM server_messages WHERE channel_id=?").use { st -> st.setInt(1, channelId); st.executeUpdate() }
        conn.prepareStatement("DELETE FROM voice_presence WHERE channel_id=?").use { st -> st.setInt(1, channelId); st.executeUpdate() }
        conn.prepareStatement("DELETE FROM server_channels WHERE id=?").use { st -> st.setInt(1, channelId); st.executeUpdate() }
    }

    // ────────────────────────────────────────────────────────────
    //  Права / участники
    // ────────────────────────────────────────────────────────────
    suspend fun myPermissions(serverId: Int, userId: Int, isOwner: Boolean): ServerMember = io { conn ->
        var canBan = isOwner; var canKick = isOwner; var canMute = isOwner; var canManage = isOwner
        // canChannels — отдельное право (миграция 16, can_channels), ПЕРЕНЕСЕНО
        // из testapk: раньше "canManage" отвечал сразу за ВСЁ подряд, и снять
        // у роли только управление каналами, оставив остальное, было нельзя.
        // У владельца сервера это право есть всегда, как и остальные.
        var canChannels = isOwner
        var muted = false; var roleName: String? = null; var roleId: Int? = null
        try {
            conn.prepareStatement(
                "SELECT m.muted_notifs, m.role_id, r.name AS rname, r.can_ban, r.can_kick, r.can_mute, " +
                        "r.can_manage, r.can_channels " +
                        "FROM server_members m LEFT JOIN server_roles r ON r.id=m.role_id " +
                        "WHERE m.server_id=? AND m.user_id=?"
            ).use { st ->
                st.setInt(1, serverId); st.setInt(2, userId)
                st.executeQuery().use { rs ->
                    if (rs.next()) {
                        muted = rs.getInt("muted_notifs") == 1
                        roleName = rs.getString("rname")
                        roleId = rs.getInt("role_id").let { if (rs.wasNull()) null else it }
                        if (!isOwner) {
                            canBan = canBan || rs.getInt("can_ban") == 1
                            canKick = canKick || rs.getInt("can_kick") == 1
                            canMute = canMute || rs.getInt("can_mute") == 1
                            canManage = canManage || rs.getInt("can_manage") == 1
                            canChannels = canChannels || runCatching { rs.getInt("can_channels") == 1 }.getOrDefault(false)
                        }
                    }
                }
            }
        } catch (_: Exception) { /* нет ролей — только владелец имеет права */ }
        ServerMember(userId, "", roleName, canBan, canKick, canMute, canManage, muted, canChannels, roleId)
    }

    // ────────────────────────────────────────────────────────────
    //  Роли — ПЕРЕНЕСЕНО из testapk. Раньше таблица server_roles только
    //  СОЗДАВАЛАСЬ (ensureTables) — прав ролей нельзя было ни создать, ни
    //  назначить без прямого доступа к БД. Теперь есть полноценный CRUD.
    // ────────────────────────────────────────────────────────────

    suspend fun roles(serverId: Int): List<ServerRoleInfo> = io { conn ->
        val list = ArrayList<ServerRoleInfo>()
        conn.prepareStatement(
            "SELECT id, name, color, can_ban, can_kick, can_mute, can_manage, can_channels, position " +
                    "FROM server_roles WHERE server_id=? ORDER BY position DESC, id"
        ).use { st ->
            st.setInt(1, serverId)
            st.executeQuery().use { rs ->
                while (rs.next()) {
                    list += ServerRoleInfo(
                        id = rs.getInt("id"), serverId = serverId,
                        name = rs.getString("name") ?: "",
                        colorHex = rs.getString("color") ?: "#99AAB5",
                        canBan = rs.getInt("can_ban") == 1,
                        canKick = rs.getInt("can_kick") == 1,
                        canMute = rs.getInt("can_mute") == 1,
                        canManage = rs.getInt("can_manage") == 1,
                        canChannels = runCatching { rs.getInt("can_channels") == 1 }.getOrDefault(false),
                        position = rs.getInt("position")
                    )
                }
            }
        }
        list
    }

    suspend fun createRole(serverId: Int, name: String): Int = io { conn ->
        var newId = -1
        conn.prepareStatement(
            "INSERT INTO server_roles (server_id, name) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS
        ).use { st ->
            st.setInt(1, serverId); st.setString(2, name); st.executeUpdate()
            st.generatedKeys.use { k -> if (k.next()) newId = k.getInt(1) }
        }
        newId
    }

    suspend fun updateRole(role: ServerRoleInfo) = io { conn ->
        conn.prepareStatement(
            "UPDATE server_roles SET name=?, color=?, can_ban=?, can_kick=?, can_mute=?, can_manage=?, can_channels=? WHERE id=?"
        ).use { st ->
            st.setString(1, role.name); st.setString(2, role.colorHex)
            st.setInt(3, if (role.canBan) 1 else 0); st.setInt(4, if (role.canKick) 1 else 0)
            st.setInt(5, if (role.canMute) 1 else 0); st.setInt(6, if (role.canManage) 1 else 0)
            st.setInt(7, if (role.canChannels) 1 else 0); st.setInt(8, role.id)
            st.executeUpdate()
        }
    }

    suspend fun deleteRole(roleId: Int) = io { conn ->
        // Снимаем роль у всех, кому она назначена, ПЕРЕД удалением самой
        // роли — иначе member.role_id указывал бы на несуществующую строку
        // (внешнего ключа с ON DELETE в этой схеме нет).
        conn.prepareStatement("UPDATE server_members SET role_id=NULL WHERE role_id=?").use { st ->
            st.setInt(1, roleId); st.executeUpdate()
        }
        conn.prepareStatement("DELETE FROM server_roles WHERE id=?").use { st ->
            st.setInt(1, roleId); st.executeUpdate()
        }
    }

    suspend fun assignRole(serverId: Int, userId: Int, roleId: Int?) = io { conn ->
        conn.prepareStatement("UPDATE server_members SET role_id=? WHERE server_id=? AND user_id=?").use { st ->
            if (roleId == null) st.setNull(1, java.sql.Types.INTEGER) else st.setInt(1, roleId)
            st.setInt(2, serverId); st.setInt(3, userId); st.executeUpdate()
        }
    }

    suspend fun setMuted(serverId: Int, userId: Int, muted: Boolean) = io { conn ->
        conn.prepareStatement("UPDATE server_members SET muted_notifs=? WHERE server_id=? AND user_id=?").use { st ->
            st.setInt(1, if (muted) 1 else 0); st.setInt(2, serverId); st.setInt(3, userId); st.executeUpdate()
        }
    }

    suspend fun members(serverId: Int): List<ServerMember> = io { conn ->
        val list = ArrayList<ServerMember>()
        // Роль подтягиваем LEFT JOIN'ом — ПЕРЕНЕСЕНО из testapk, раньше
        // список участников не показывал вообще, у кого какая роль назначена
        // (это можно было увидеть только через myPermissions() для СЕБЯ).
        conn.prepareStatement(
            "SELECT m.user_id, m.role_id, TRIM(CONCAT(u.Name,' ',u.Surname)) AS nm, u.login, r.name AS rname " +
                    "FROM server_members m JOIN users u ON u.id=m.user_id " +
                    "LEFT JOIN server_roles r ON r.id=m.role_id WHERE m.server_id=?"
        ).use { st ->
            st.setInt(1, serverId)
            st.executeQuery().use { rs ->
                while (rs.next()) {
                    val nm = (rs.getString("nm") ?: "").ifBlank { rs.getString("login") ?: "" }
                    val roleId = rs.getInt("role_id").let { if (rs.wasNull()) null else it }
                    list += ServerMember(rs.getInt("user_id"), nm, roleName = rs.getString("rname"), roleId = roleId)
                }
            }
        }
        list
    }

    suspend fun kickMember(serverId: Int, userId: Int) = io { conn ->
        conn.prepareStatement("DELETE FROM server_members WHERE server_id=? AND user_id=?").use { st ->
            st.setInt(1, serverId); st.setInt(2, userId); st.executeUpdate()
        }
    }

    suspend fun banMember(serverId: Int, userId: Int) = io { conn ->
        conn.prepareStatement("INSERT IGNORE INTO server_bans (server_id,user_id) VALUES (?,?)").use { st ->
            st.setInt(1, serverId); st.setInt(2, userId); st.executeUpdate()
        }
        conn.prepareStatement("DELETE FROM server_members WHERE server_id=? AND user_id=?").use { st ->
            st.setInt(1, serverId); st.setInt(2, userId); st.executeUpdate()
        }
    }

    // ────────────────────────────────────────────────────────────
    //  Сообщения канала
    // ────────────────────────────────────────────────────────────
    private var replyColOk = true
    private var mediaColOk: Boolean? = null

    private fun mediaColumnsExist(conn: Connection): Boolean {
        mediaColOk?.let { return it }
        val ok = runCatching {
            conn.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() " +
                        "AND TABLE_NAME='server_messages' AND COLUMN_NAME IN ('image_data','audio_data','video_data','file_data','file_name')"
            ).use { st -> st.executeQuery().use { rs -> rs.next() && rs.getInt(1) >= 5 } }
        }.getOrDefault(false)
        mediaColOk = ok
        return ok
    }

    suspend fun loadMessages(channelId: Int): List<ServerMessage> = io { conn ->
        val media = mediaColumnsExist(conn)
        val replyCols = if (replyColOk)
            ", sm.reply_to_id, " +
                    "(SELECT TRIM(CONCAT(ru.Name,' ',ru.Surname)) FROM server_messages rsm JOIN users ru ON ru.id=rsm.sender_id WHERE rsm.id=sm.reply_to_id) AS r_sender, " +
                    "(SELECT ru.login FROM server_messages rsm JOIN users ru ON ru.id=rsm.sender_id WHERE rsm.id=sm.reply_to_id) AS r_login, " +
                    "(SELECT rsm.text FROM server_messages rsm WHERE rsm.id=sm.reply_to_id) AS r_text"
        else ""
        val mediaCols = if (media)
            ", sm.file_name, (sm.image_data IS NOT NULL) AS has_img, (sm.audio_data IS NOT NULL) AS has_audio, " +
                    "(sm.video_data IS NOT NULL) AS has_video, (sm.file_data IS NOT NULL) AS has_file"
        else ""
        val sql = "SELECT sm.id, sm.sender_id, sm.text, sm.created_at, " +
                "TRIM(CONCAT(u.Name,' ',u.Surname)) AS nm, u.login$replyCols$mediaCols " +
                "FROM server_messages sm JOIN users u ON u.id=sm.sender_id WHERE sm.channel_id=? ORDER BY sm.id ASC"
        try {
            conn.prepareStatement(sql).use { st ->
                st.setInt(1, channelId)
                st.executeQuery().use { rs ->
                    val list = ArrayList<ServerMessage>()
                    while (rs.next()) {
                        val sender = (rs.getString("nm") ?: "").ifBlank { rs.getString("login") ?: "" }
                        val attach = when {
                            media && runCatching { rs.getBoolean("has_img") }.getOrDefault(false) -> AttachKind.IMAGE
                            media && runCatching { rs.getBoolean("has_audio") }.getOrDefault(false) -> AttachKind.AUDIO
                            media && runCatching { rs.getBoolean("has_video") }.getOrDefault(false) -> AttachKind.VIDEO
                            media && runCatching { rs.getBoolean("has_file") }.getOrDefault(false) -> AttachKind.FILE
                            else -> AttachKind.NONE
                        }
                        val replySender = if (replyColOk) runCatching {
                            (rs.getString("r_sender") ?: "").ifBlank { rs.getString("r_login") ?: "" }
                        }.getOrNull() else null
                        list += ServerMessage(
                            id = rs.getInt("id"), channelId = channelId, senderId = rs.getInt("sender_id"),
                            senderName = sender, text = Crypto.decrypt(rs.getString("text") ?: ""),
                            createdAt = rs.getTimestamp("created_at")?.toString()?.let { if (it.length >= 16) it.substring(0, 16) else it } ?: "",
                            attach = attach,
                            fileName = if (media) runCatching { rs.getString("file_name") }.getOrNull() else null,
                            replyToId = if (replyColOk) runCatching { rs.getInt("reply_to_id") }.getOrDefault(0).let { if (rs.wasNull()) -1 else it } else -1,
                            replyPreview = if (replyColOk) runCatching { rs.getString("r_text")?.let { t -> Crypto.decrypt(t) } }.getOrNull() else null,
                            replySender = replySender
                        )
                    }
                    list
                }
            }
        } catch (e: Exception) {
            // Нет колонки reply_to_id — переключаемся на упрощённый запрос (аналог обработки 1054 в десктопе).
            if (replyColOk) { replyColOk = false; return@io loadMessagesInternal(conn, channelId) }
            throw e
        }
    }

    private fun loadMessagesInternal(conn: Connection, channelId: Int): List<ServerMessage> {
        val sql = "SELECT sm.id, sm.sender_id, sm.text, sm.created_at, TRIM(CONCAT(u.Name,' ',u.Surname)) AS nm, u.login " +
                "FROM server_messages sm JOIN users u ON u.id=sm.sender_id WHERE sm.channel_id=? ORDER BY sm.id ASC"
        conn.prepareStatement(sql).use { st ->
            st.setInt(1, channelId)
            st.executeQuery().use { rs ->
                val list = ArrayList<ServerMessage>()
                while (rs.next()) {
                    val sender = (rs.getString("nm") ?: "").ifBlank { rs.getString("login") ?: "" }
                    list += ServerMessage(
                        id = rs.getInt("id"), channelId = channelId, senderId = rs.getInt("sender_id"),
                        senderName = sender, text = Crypto.decrypt(rs.getString("text") ?: ""),
                        createdAt = rs.getTimestamp("created_at")?.toString()?.let { if (it.length >= 16) it.substring(0, 16) else it } ?: ""
                    )
                }
                return list
            }
        }
    }

    suspend fun getAttachment(msgId: Int, column: String): ByteArray? = io { conn ->
        conn.prepareStatement("SELECT $column FROM server_messages WHERE id=?").use { st ->
            st.setInt(1, msgId)
            st.executeQuery().use { rs -> if (rs.next()) rs.getBytes(1) else null }
        }
    }

    /**
     * @return id вставленного сообщения (или -1, если генерированный ключ не
     *  удалось прочитать) — нужен ПОСЛЕ вставки, чтобы записать упоминания
     *  "@логин"/"@роль" (ServerMentions.record, см. там же комментарий про
     *  то, почему это нельзя сделать поиском по зашифрованному тексту).
     *  РАНЬШЕ метод ничего не возвращал — красная цифра упоминаний на
     *  сервере "не работала НИКОГДА" именно из-за этого пробела.
     */
    suspend fun sendMessage(
        channelId: Int, senderId: Int, text: String,
        image: ByteArray? = null, audio: ByteArray? = null, video: ByteArray? = null,
        file: ByteArray? = null, fileName: String? = null, replyToId: Int = -1
    ): Int = io { conn ->
        val encrypted = Crypto.encrypt(text)
        val media = mediaColumnsExist(conn)
        var newId = -1
        try {
            if (media) {
                val cols = StringBuilder("channel_id, sender_id, text")
                val marks = StringBuilder("?,?,?")
                val extras = ArrayList<Any?>()
                if (image != null) { cols.append(",image_data"); marks.append(",?"); extras += image }
                if (audio != null) { cols.append(",audio_data"); marks.append(",?"); extras += audio }
                if (video != null) { cols.append(",video_data"); marks.append(",?"); extras += video }
                if (file != null) { cols.append(",file_data"); marks.append(",?"); extras += file }
                if (fileName != null) { cols.append(",file_name"); marks.append(",?"); extras += fileName }
                if (replyToId > 0 && replyColOk) { cols.append(",reply_to_id"); marks.append(",?"); extras += replyToId }
                conn.prepareStatement("INSERT INTO server_messages ($cols) VALUES ($marks)", Statement.RETURN_GENERATED_KEYS).use { st ->
                    st.setInt(1, channelId); st.setInt(2, senderId); st.setString(3, encrypted)
                    var idx = 4
                    for (e in extras) {
                        when (e) {
                            is ByteArray -> st.setBytes(idx, e)
                            is String -> st.setString(idx, e)
                            is Int -> st.setInt(idx, e)
                            else -> st.setNull(idx, java.sql.Types.NULL)
                        }
                        idx++
                    }
                    st.executeUpdate()
                    st.generatedKeys.use { k -> if (k.next()) newId = k.getInt(1) }
                }
            } else {
                conn.prepareStatement(
                    "INSERT INTO server_messages (channel_id, sender_id, text) VALUES (?,?,?)",
                    Statement.RETURN_GENERATED_KEYS
                ).use { st ->
                    st.setInt(1, channelId); st.setInt(2, senderId); st.setString(3, encrypted); st.executeUpdate()
                    st.generatedKeys.use { k -> if (k.next()) newId = k.getInt(1) }
                }
            }
        } catch (e: Exception) {
            conn.prepareStatement(
                "INSERT INTO server_messages (channel_id, sender_id, text) VALUES (?,?,?)",
                Statement.RETURN_GENERATED_KEYS
            ).use { st ->
                st.setInt(1, channelId); st.setInt(2, senderId); st.setString(3, encrypted); st.executeUpdate()
                st.generatedKeys.use { k -> if (k.next()) newId = k.getInt(1) }
            }
        }
        newId
    }

    suspend fun editMessage(msgId: Int, newText: String) = io { conn ->
        conn.prepareStatement("UPDATE server_messages SET text=? WHERE id=?").use { st ->
            st.setString(1, Crypto.encrypt(newText)); st.setInt(2, msgId); st.executeUpdate()
        }
    }

    suspend fun deleteMessage(msgId: Int) = io { conn ->
        conn.prepareStatement("DELETE FROM server_messages WHERE id=?").use { st -> st.setInt(1, msgId); st.executeUpdate() }
    }

    suspend fun messageCount(channelId: Int): Int = withContext(Dispatchers.IO) {
        runCatching {
            useConn { conn ->
                conn.prepareStatement("SELECT COUNT(*) FROM server_messages WHERE channel_id=?").use { st ->
                    st.setInt(1, channelId)
                    st.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 }
                }
            }
        }.getOrDefault(0)
    }

    // ────────────────────────────────────────────────────────────
    //  Непрочитанные / упоминания (server_reads, server_mentions) —
    //  ПЕРЕНЕСЕНО из testapk. Раньше список каналов не показывал вообще
    //  ничего о непрочитанном/упоминаниях в серверных каналах.
    // ────────────────────────────────────────────────────────────

    /** Отмечает канал прочитанным ДО последнего реально существующего сообщения. */
    suspend fun markChannelRead(userId: Int, channelId: Int) = io { conn ->
        conn.prepareStatement(
            "INSERT INTO server_reads (user_id, channel_id, last_read_id) " +
                    "SELECT ?, ?, COALESCE(MAX(id),0) FROM server_messages WHERE channel_id=? " +
                    "ON DUPLICATE KEY UPDATE last_read_id=VALUES(last_read_id)"
        ).use { st ->
            st.setInt(1, userId); st.setInt(2, channelId); st.setInt(3, channelId); st.executeUpdate()
        }
    }

    /**
     * Непрочитанные и упоминания по каждому каналу, где я состою — одним
     * запросом (см. testapk ServerRepository.badges() — тот же SQL один в
     * один, включая объяснение ниже про то, почему mentionExpr собирается
     * списком, а не строкой).
     *
     * Упоминание = либо ответ на моё сообщение (reply_to_id), либо запись
     * в server_mentions (см. ServerMentions.kt — считать LIKE по
     * зашифрованному тексту невозможно в принципе).
     */
    suspend fun badges(myId: Int): List<ServerChannelBadge> = io { conn ->
        val hasReplyCol = replyColOk
        val hasMentionsTbl = runCatching {
            conn.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='server_mentions'"
            ).use { st -> st.executeQuery().use { rs -> rs.next() && rs.getInt(1) > 0 } }
        }.getOrDefault(false)

        val mentionParts = buildList {
            if (hasReplyCol) add("EXISTS(SELECT 1 FROM server_messages p WHERE p.id = sm.reply_to_id AND p.sender_id = ?)")
            if (hasMentionsTbl) add("EXISTS(SELECT 1 FROM server_mentions mn WHERE mn.message_id = sm.id AND mn.user_id = ?)")
        }
        val mentionExpr = if (mentionParts.isEmpty()) "0=1 " else mentionParts.joinToString(" OR ") + " "

        val sql = "SELECT sc.server_id, sm.channel_id, mm.muted_notifs, COUNT(*) AS unread, " +
                "SUM(CASE WHEN " + mentionExpr + "THEN 1 ELSE 0 END) AS mentions " +
                "FROM server_messages sm " +
                "JOIN server_channels sc ON sc.id = sm.channel_id " +
                "JOIN server_members mm ON mm.server_id = sc.server_id AND mm.user_id = ? " +
                "LEFT JOIN server_reads r ON r.user_id = ? AND r.channel_id = sm.channel_id " +
                "WHERE sm.sender_id <> ? " +
                "  AND sm.id > COALESCE(r.last_read_id, 0) " +
                "GROUP BY sc.server_id, sm.channel_id, mm.muted_notifs"

        val params = buildList<Int> {
            repeat(mentionParts.size) { add(myId) }
            add(myId); add(myId); add(myId)
        }

        runCatching {
            val list = ArrayList<ServerChannelBadge>()
            conn.prepareStatement(sql).use { st ->
                params.forEachIndexed { idx, p -> st.setInt(idx + 1, p) }
                st.executeQuery().use { rs ->
                    while (rs.next()) {
                        list += ServerChannelBadge(
                            serverId = rs.getInt("server_id"), channelId = rs.getInt("channel_id"),
                            unread = rs.getInt("unread"), mentions = rs.getInt("mentions"),
                            muted = rs.getInt("muted_notifs") == 1
                        )
                    }
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    // ────────────────────────────────────────────────────────────
    //  Присутствие в голосовых каналах (voice_presence)
    // ────────────────────────────────────────────────────────────
    suspend fun voiceHeartbeat(channelId: Int, userId: Int, streaming: Boolean = false) = io { conn ->
        try {
            conn.prepareStatement(
                "INSERT INTO voice_presence (channel_id,user_id,joined_at,last_seen,streaming) VALUES (?,?,NOW(),NOW(),?) " +
                        "ON DUPLICATE KEY UPDATE last_seen=NOW(), streaming=?"
            ).use { st ->
                st.setInt(1, channelId); st.setInt(2, userId); st.setInt(3, if (streaming) 1 else 0)
                st.setInt(4, if (streaming) 1 else 0); st.executeUpdate()
            }
        } catch (_: Exception) { /* таблица отсутствует — миграция не выполнена */ }
    }

    suspend fun voiceLeave(channelId: Int, userId: Int) = io { conn ->
        try {
            conn.prepareStatement("DELETE FROM voice_presence WHERE channel_id=? AND user_id=?").use { st ->
                st.setInt(1, channelId); st.setInt(2, userId); st.executeUpdate()
            }
        } catch (_: Exception) { }
    }

    /** Живые участники (heartbeat за последние 20 сек) ОДНОГО голосового канала. */
    suspend fun voicePresenceForChannel(channelId: Int): List<VoicePresenceEntry> = withContext(Dispatchers.IO) {
        runCatching {
            useConn { conn ->
                val list = ArrayList<VoicePresenceEntry>()
                conn.prepareStatement(
                    "SELECT vp.user_id, vp.streaming, TRIM(CONCAT(u.Name,' ',u.Surname)) AS nm, u.login " +
                            "FROM voice_presence vp JOIN users u ON u.id=vp.user_id " +
                            "WHERE vp.channel_id=? AND vp.last_seen > (NOW() - INTERVAL 20 SECOND) ORDER BY vp.joined_at ASC"
                ).use { st ->
                    st.setInt(1, channelId)
                    st.executeQuery().use { rs ->
                        while (rs.next()) {
                            val nm = (rs.getString("nm") ?: "").ifBlank { rs.getString("login") ?: "" }
                            list += VoicePresenceEntry(channelId, rs.getInt("user_id"), nm, rs.getInt("streaming") == 1)
                        }
                    }
                }
                list
            }
        }.getOrDefault(emptyList())
    }

    /** Живые участники (heartbeat за последние 20 сек) всех голосовых каналов сервера. */
    suspend fun voicePresenceForServer(serverId: Int): Map<Int, List<VoicePresenceEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            useConn { conn ->
                val map = HashMap<Int, MutableList<VoicePresenceEntry>>()
                conn.prepareStatement(
                    "SELECT vp.channel_id, vp.user_id, vp.streaming, TRIM(CONCAT(u.Name,' ',u.Surname)) AS nm, u.login " +
                            "FROM voice_presence vp JOIN server_channels sc ON sc.id=vp.channel_id JOIN users u ON u.id=vp.user_id " +
                            "WHERE sc.server_id=? AND vp.last_seen > (NOW() - INTERVAL 20 SECOND) ORDER BY vp.joined_at ASC"
                ).use { st ->
                    st.setInt(1, serverId)
                    st.executeQuery().use { rs ->
                        while (rs.next()) {
                            val cid = rs.getInt("channel_id")
                            val nm = (rs.getString("nm") ?: "").ifBlank { rs.getString("login") ?: "" }
                            map.getOrPut(cid) { ArrayList() } += VoicePresenceEntry(
                                cid, rs.getInt("user_id"), nm, rs.getInt("streaming") == 1
                            )
                        }
                    }
                }
                map
            }
        }.getOrDefault(emptyMap())
    }
}
