package com.pismo.messenger.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Дисковый кеш истории переписок (аналог MessageCache.cs в десктоп-клиенте).
 *
 * Раньше открытие чата ВСЕГДА ждало полного ответа от удалённой БД (MySQL за
 * границей локальной сети — сотни мс на round-trip), поэтому экран висел на
 * пустом списке несколько секунд. Теперь при открытии чата сразу
 * показывается последняя сохранённая версия из кеша (мгновенно), а свежие
 * данные подгружаются в фоне и заменяют список, когда придут.
 *
 * Хранится как JSON-массив сообщений на диске приложения — не требует
 * разрешений и переживает перезапуск процесса.
 */
object MessageCache {
    private fun dir(ctx: Context) = File(ctx.cacheDir, "msgcache").apply { mkdirs() }

    fun directKey(me: Int, them: Int): String {
        val (a, b) = if (me <= them) me to them else them to me
        return "d_${a}_${b}"
    }

    fun groupKey(groupId: Int): String = "g_$groupId"

    private fun fileFor(ctx: Context, key: String): File =
        File(dir(ctx), key.replace(Regex("[^A-Za-z0-9_]"), "_") + ".json")

    fun save(ctx: Context, key: String, messages: List<Message>) {
        runCatching {
            val arr = JSONArray()
            for (m in messages) arr.put(toJson(m))
            fileFor(ctx, key).writeText(arr.toString())
        }
    }

    fun load(ctx: Context, key: String): List<Message>? = runCatching {
        val f = fileFor(ctx, key)
        if (!f.exists()) return null
        val arr = JSONArray(f.readText())
        val list = ArrayList<Message>(arr.length())
        for (i in 0 until arr.length()) list += fromJson(arr.getJSONObject(i))
        list
    }.getOrNull()

    fun clear(ctx: Context) {
        runCatching { dir(ctx).deleteRecursively() }
    }

    private fun toJson(m: Message): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("senderId", m.senderId)
        put("senderName", m.senderName)
        put("text", m.text)
        put("createdAt", m.createdAt)
        put("attach", m.attach.name)
        put("fileName", m.fileName)
        put("isEdited", m.isEdited)
        put("isDeleted", m.isDeleted)
        put("isRead", m.isRead)
        put("replyToId", m.replyToId)
        put("replyPreview", m.replyPreview)
        put("replySender", m.replySender)
        put("isCircle", m.isCircle)
        put("audioDurationSec", m.audioDurationSec)
    }

    private fun fromJson(o: JSONObject): Message = Message(
        id = o.optInt("id"),
        senderId = o.optInt("senderId"),
        senderName = o.optString("senderName", ""),
        text = o.optString("text", ""),
        createdAt = o.optString("createdAt", ""),
        attach = runCatching { AttachKind.valueOf(o.optString("attach", "NONE")) }.getOrDefault(AttachKind.NONE),
        fileName = if (o.isNull("fileName")) null else o.optString("fileName"),
        isEdited = o.optBoolean("isEdited"),
        isDeleted = o.optBoolean("isDeleted"),
        isRead = o.optBoolean("isRead"),
        replyToId = o.optInt("replyToId", -1),
        replyPreview = if (o.isNull("replyPreview")) null else o.optString("replyPreview"),
        replySender = if (o.isNull("replySender")) null else o.optString("replySender"),
        isCircle = o.optBoolean("isCircle", false),
        audioDurationSec = o.optInt("audioDurationSec", -1)
    )
}
