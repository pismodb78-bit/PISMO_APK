package com.pismo.messenger.net

import android.util.Base64
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * JWT (HS256) для регистрации на WS-релее — Android-аналог JwtAuth.cs.
 *
 * ВАЖНО: секрет здесь НЕ совпадает с тем, что закомментирован в
 * PISMO_MESSENDGER/PISMO/JwtAuth.cs ("PISMO::jwt::secret::v1::change-me-please").
 * Это исторически два разных значения: ws-server/server.js по умолчанию
 * проверяет секрет "uc5KT2e+qYwa6tb0HUXnLZwsC55VuB93szkSpkucr8i1BFjKA6RXbyIrjk0+ign9"
 * (см. server.js: `const JWT_SECRET = process.env.JWT_SECRET || '...'`), и
 * реальный работающий сервер настроен на REQUIRE_JWT=1 — то есть регистрацию
 * без корректной подписи он не просто игнорирует, а обрывает соединение.
 * Раньше Android слал пустой токен → сервер сразу закрывал сокет → WS никогда
 * не оставался живым, поэтому push-обновления не работали и помогало только
 * ручное обновление экрана. Проверено вручную (тестовый WS-клиент к этому же
 * серверу): с этим секретом регистрация проходит и сообщения долетают мгновенно,
 * с пустым/чужим — сервер отвечает auth_error и рвёт соединение.
 */
object JwtAuth {
    private const val SECRET = "uc5KT2e+qYwa6tb0HUXnLZwsC55VuB93szkSpkucr8i1BFjKA6RXbyIrjk0+ign9"

    fun create(uid: Int, login: String, ttlDays: Int = 30): String {
        val now = System.currentTimeMillis() / 1000L
        val exp = now + ttlDays.toLong() * 86400

        val header = JSONObject().apply { put("alg", "HS256"); put("typ", "JWT") }
        val payload = JSONObject().apply {
            put("uid", uid)
            put("login", login)
            put("iat", now)
            put("exp", exp)
        }

        val headerB64 = base64Url(header.toString().toByteArray(Charsets.UTF_8))
        val payloadB64 = base64Url(payload.toString().toByteArray(Charsets.UTF_8))
        val signingInput = "$headerB64.$payloadB64"

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(SECRET.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val sig = mac.doFinal(signingInput.toByteArray(Charsets.UTF_8))

        return "$signingInput.${base64Url(sig)}"
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP or Base64.NO_PADDING or Base64.URL_SAFE)
}
