package com.pismo.messenger.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Дисковый кеш списка диалогов/групп — для мгновенной отрисовки главного экрана. */
object ConversationCache {
    private fun file(ctx: Context) = File(ctx.cacheDir, "conversations.json")

    fun save(ctx: Context, list: List<Conversation>) {
        runCatching {
            val arr = JSONArray()
            for (c in list) arr.put(JSONObject().apply {
                put("id", c.id); put("title", c.title); put("lastMessage", c.lastMessage)
                put("unread", c.unread); put("isGroup", c.isGroup); put("memberCount", c.memberCount)
            })
            file(ctx).writeText(arr.toString())
        }
    }

    fun load(ctx: Context): List<Conversation>? = runCatching {
        val f = file(ctx)
        if (!f.exists()) return null
        val arr = JSONArray(f.readText())
        val list = ArrayList<Conversation>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list += Conversation(
                id = o.optInt("id"), title = o.optString("title", ""),
                lastMessage = o.optString("lastMessage", ""), unread = o.optInt("unread"),
                isGroup = o.optBoolean("isGroup"), memberCount = o.optInt("memberCount")
            )
        }
        list
    }.getOrNull()
}
