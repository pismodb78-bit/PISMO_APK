package com.pismo.messenger.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection

/**
 * Discord-style статус присутствия (серый "не в сети" / жёлтый "отошёл,
 * бездействует" / зелёный "в сети") — Android-аналог MainForm_Presence.cs.
 *
 * Использует ТЕ ЖЕ колонки users.last_seen/last_active и ТУ ЖЕ пороговую
 * логику, что и десктоп (см. scripts/presence_migration.sql — колонки уже
 * существуют в реальной БД, миграция повторно не нужна):
 *   - heartbeat пишет last_seen КАЖДЫЙ раз (раз в 15 сек), last_active —
 *     только если пользователь сейчас "активен";
 *   - seenAgo > 40с  -> offline (0, серый) — heartbeat перестал приходить;
 *   - иначе activeAgo > 90с -> idle (1, жёлтый) — приложение открыто, но
 *     давно не было действий;
 *   - иначе -> online (2, зелёный).
 *
 * На Windows "активность" определяется через WinAPI GetLastInputInfo
 * (двигал мышью/печатал за последнюю минуту) — у Android такого системного
 * аналога нет (нет доступа к вводу вне своего приложения), поэтому эвристика
 * упрощена: "активен", если приложение сейчас на переднем плане (экран
 * открыт и не свёрнут) — heartbeat запускается в onResume/останавливается в
 * onPause у MainActivity/ChatActivity, поэтому пока пользователь реально
 * смотрит в приложение, last_active обновляется, а как только сворачивает —
 * перестаёт, и через 90 сек статус на других устройствах станет "жёлтым".
 */
object PresenceRepository {

    private inline fun <T> useConn(block: (Connection) -> T): T = Db.open().use(block)
    private suspend fun <T> io(block: (Connection) -> T): T =
        withContext(Dispatchers.IO) { useConn(block) }

    @Volatile private var columnsOk: Boolean? = null

    private fun presenceColumnsExist(conn: Connection): Boolean {
        columnsOk?.let { return it }
        val ok = runCatching {
            conn.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() " +
                        "AND TABLE_NAME='users' AND COLUMN_NAME IN ('last_seen','last_active')"
            ).use { st -> st.executeQuery().use { rs -> rs.next() && rs.getInt(1) >= 2 } }
        }.getOrDefault(false)
        columnsOk = ok
        return ok
    }

    suspend fun heartbeat(myId: Int, active: Boolean) = io { conn ->
        if (!presenceColumnsExist(conn)) return@io
        runCatching {
            conn.prepareStatement(
                "UPDATE users SET last_seen=NOW(), last_active=IF(?=1, NOW(), last_active) WHERE id=?"
            ).use { st ->
                st.setInt(1, if (active) 1 else 0)
                st.setInt(2, myId)
                st.executeUpdate()
            }
        }
    }

    suspend fun readStatuses(ids: List<Int>): Map<Int, Int> = io { conn ->
        if (ids.isEmpty() || !presenceColumnsExist(conn)) return@io emptyMap<Int, Int>()
        val placeholders = ids.joinToString(",") { "?" }
        val sql = "SELECT id, TIMESTAMPDIFF(SECOND, last_seen, NOW()) AS seen_ago, " +
                "TIMESTAMPDIFF(SECOND, last_active, NOW()) AS active_ago " +
                "FROM users WHERE id IN ($placeholders)"
        runCatching {
            conn.prepareStatement(sql).use { st ->
                ids.forEachIndexed { i, id -> st.setInt(i + 1, id) }
                st.executeQuery().use { rs ->
                    val result = HashMap<Int, Int>()
                    while (rs.next()) {
                        val id = rs.getInt("id")
                        val seenAgo = rs.getObject("seen_ago") as? Number
                        val activeAgo = rs.getObject("active_ago") as? Number
                        val status = when {
                            seenAgo == null || seenAgo.toInt() > 40 -> 0
                            activeAgo == null || activeAgo.toInt() > 90 -> 1
                            else -> 2
                        }
                        result[id] = status
                    }
                    result
                }
            }
        }.getOrDefault(emptyMap())
    }
}
