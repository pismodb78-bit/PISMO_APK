package com.pismo.messenger.net

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * WebSocket-клиент мгновенной доставки — Android-аналог
 * WebSocketSignalingClient.cs, подключается К ТОМУ ЖЕ релею
 * (ws-server/server.js, порт 8080), что и десктоп-клиент.
 *
 * До этого Android вообще не подключался к этому серверу: список диалогов и
 * открытый чат обновлялись ТОЛЬКО поллингом раз в 2 сек внутри самого экрана
 * чата, а список диалогов на главном экране — только при возврате на экран
 * руками. С ПК, наоборот, сообщения летят мгновенно через этот WS-релей —
 * отсюда "у меня само не обновляется, только вручную". Теперь Android тоже
 * подписан и рассылает те же события ("new_message", "read" и т.д.), поэтому
 * открытые экраны обновляются сразу, без ожидания следующего тика поллинга.
 *
 * Протокол идентичен десктопу:
 *   → {"type":"register","userId":<id>,"token":""}
 *   → {"type":<t>,"userId":<my>,"targetUserId":<to|0>,"sessionId":<id>,"payload":<str>}
 *   ← пересылка того же формата от сервера (адресно или broadcast при target=0)
 */
object RealtimeClient {
    private const val TAG = "RealtimeClient"

    fun interface Listener {
        /** type, senderUserId, sessionId, payload */
        fun onMessage(type: String, senderId: Int, sessionId: Int, payload: String)
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private var ws: WebSocket? = null
    private var myUserId: Int = 0
    private var myLogin: String = ""
    private var reconnectJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO)
    private val listeners = CopyOnWriteArrayList<Listener>()

    @Volatile var isConnected: Boolean = false
        private set

    fun addListener(l: Listener) { listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    /** Адрес WS-релея — тот же хост, что и БД (см. ip.txt на десктопе: ws=ws://host:8080). */
    private fun wsUrl(): String {
        val host = com.pismo.messenger.data.Db.host
        return "ws://$host:8080/"
    }

    /**
     * @param login нужен только для подписи JWT (сервер работает в строгом
     * REQUIRE_JWT-режиме и рвёт соединение при неверном/пустом токене — без
     * подписанного токена push от сервера никогда не доходил, и обновление
     * работало только вручную). Можно не указывать — тогда используется id.
     */
    fun connect(userId: Int, login: String = "") {
        if (userId <= 0) return
        myUserId = userId
        myLogin = login.ifBlank { userId.toString() }
        if (isConnected) return
        reconnectJob?.cancel()

        try {
            val req = Request.Builder().url(wsUrl()).build()
            ws = client.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                    isConnected = true
                    Log.d(TAG, "connected to ${wsUrl()}")
                    val reg = JSONObject().apply {
                        put("type", "register")
                        put("userId", myUserId)
                        put("token", JwtAuth.create(myUserId, myLogin))
                    }
                    webSocket.send(reg.toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleIncoming(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleIncoming(bytes.utf8())
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    isConnected = false
                    scheduleReconnect()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                    isConnected = false
                    Log.d(TAG, "WS failure: ${t.message}")
                    scheduleReconnect()
                }
            })
        } catch (e: Exception) {
            isConnected = false
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(3000)
            // Раньше здесь звался connect(myUserId) БЕЗ логина — после
            // авто-реконнекта JWT переподписывался с login=id вместо
            // реального логина пользователя. Не ломало auth (сервер сверяет
            // только подпись, а не содержимое payload), но было неконсистентно
            // с тем, что реально хранится в payload токена. Сохраняем логин.
            if (myUserId > 0) connect(myUserId, myLogin)
        }
    }

    private fun handleIncoming(json: String) {
        try {
            val o = JSONObject(json)
            val type = o.optString("type", "")
            if (type.isEmpty()) return
            val senderId = o.optInt("userId", 0)
            val sessionId = o.optInt("sessionId", 0)
            val payload = o.optString("payload", "")
            for (l in listeners) runCatching { l.onMessage(type, senderId, sessionId, payload) }
        } catch (e: Exception) {
            Log.d(TAG, "parse error: ${e.message}")
        }
    }

    /** targetUserId=0 → широковещательно (группа/сервер), как в десктопе. */
    fun send(type: String, targetUserId: Int, sessionId: Int, payload: String) {
        val socket = ws ?: return
        if (!isConnected) return
        try {
            val msg = JSONObject().apply {
                put("type", type)
                put("userId", myUserId)
                put("targetUserId", targetUserId)
                put("sessionId", sessionId)
                put("payload", payload)
            }
            socket.send(msg.toString())
        } catch (_: Exception) { }
    }

    fun disconnect() {
        reconnectJob?.cancel()
        try { ws?.close(1000, "bye") } catch (_: Exception) {}
        ws = null
        isConnected = false
    }
}
