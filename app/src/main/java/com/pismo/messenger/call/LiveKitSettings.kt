package com.pismo.messenger.call

import android.util.Base64
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Конфигурация и генерация access-токенов для LiveKit SFU — ДОЛЖНА совпадать
 * с десктоп-клиентом (PISMO_MESSENDGER/PISMO/LiveKitSettings.cs), иначе
 * Android не сможет подключиться к той же LiveKit-комнате, что и Windows,
 * и звонки между платформами не будут работать.
 *
 * Комната = "call_<sessionId>" для обычных 1-к-1/групповых звонков (см.
 * CallForm.cs: RoomName) или "vch_<channelId>" для голосовых каналов
 * серверов (см. ServersForm.cs). Токен — JWT, подписанный HMAC-SHA256
 * общим секретом проекта — генерируется на устройстве без бэкенда.
 */
object LiveKitSettings {
    // Тот же LiveKit-сервер и ключи, что зашиты в десктоп-клиенте.
    // ВАЖНО: сервер поднят БЕЗ TLS-сертификата (голый IP, см. LiveKitSettings.cs
    // в десктоп-клиенте — там тоже ws://, а не wss://). Если тут указать wss://,
    // клиент попытается сделать TLS-рукопожатие с сервером, который отвечает
    // обычным (не-TLS) протоколом — отсюда ошибка "Unable to parse TLS packet
    // header". Используем ровно тот же адрес/схему, что и десктоп.
    const val URL = "ws://5.181.23.167:7880"
    private const val API_KEY = "APIkey5I8EkGBDSc4jdmI5QcVC"
    private const val API_SECRET = "Y3pIteGv4BxEEWSmIvE3P9YqDTBdc3nF7IzWNa51flCRS8Gx"
    private const val TOKEN_TTL_SECONDS = 6 * 60 * 60

    fun roomForSession(sessionId: Int): String = "call_$sessionId"
    fun roomForVoiceChannel(channelId: Int): String = "vch_$channelId"

    /** Генерирует JWT access-токен для входа участника в комнату LiveKit. */
    fun createToken(roomName: String, identity: String, displayName: String): String {
        val now = System.currentTimeMillis() / 1000L
        val exp = now + TOKEN_TTL_SECONDS

        val header = JSONObject().apply {
            put("alg", "HS256")
            put("typ", "JWT")
        }

        val grant = JSONObject().apply {
            put("roomJoin", true)
            put("room", roomName)
            put("canPublish", true)
            put("canSubscribe", true)
            put("canPublishData", true)
        }

        val payload = JSONObject().apply {
            put("iss", API_KEY)
            put("sub", identity)
            put("name", displayName)
            put("nbf", now)
            put("exp", exp)
            put("video", grant)
        }

        val headerB64 = base64Url(header.toString().toByteArray(Charsets.UTF_8))
        val payloadB64 = base64Url(payload.toString().toByteArray(Charsets.UTF_8))
        val signingInput = "$headerB64.$payloadB64"

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(API_SECRET.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val sig = mac.doFinal(signingInput.toByteArray(Charsets.US_ASCII))
        val sigB64 = base64Url(sig)

        return "$signingInput.$sigB64"
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
}
