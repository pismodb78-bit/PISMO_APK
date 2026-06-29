package com.pismo.messenger.data

import android.util.Base64
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Шифрование текста сообщений.
 *
 * Ключ AES-256 получается как SHA-256 от парольной фразы (поэтому
 * «шифрование SHA-256»). Алгоритм AES/CBC/PKCS5, случайный IV на каждое
 * сообщение. Зашифрованный текст хранится в БД с префиксом ENC:: —
 * клиент при показе автоматически расшифровывает такие сообщения, а
 * обычный (незашифрованный) текст показывает как есть.
 */
object Crypto {
    private const val MARKER = "ENC::"

    // Общая парольная фраза приложения. При необходимости вынести в настройки.
    @Volatile var passphrase: String = "PISMO_secret_key_2024"

    private val key: SecretKeySpec
        get() {
            val sha = MessageDigest.getInstance("SHA-256").digest(passphrase.toByteArray(Charsets.UTF_8))
            return SecretKeySpec(sha, "AES")
        }

    /** Шифрует текст. Пустые строки не трогаем. */
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return plain
        return try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val iv = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(iv))
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            MARKER + Base64.encodeToString(iv + ct, Base64.NO_WRAP)
        } catch (e: Exception) {
            plain // в случае сбоя — отправляем как есть, чтобы не потерять текст
        }
    }

    /** Расшифровывает текст, если он зашифрован; иначе возвращает как есть. */
    fun decrypt(stored: String): String {
        if (!stored.startsWith(MARKER)) return stored
        return try {
            val data = Base64.decode(stored.substring(MARKER.length), Base64.NO_WRAP)
            val iv = data.copyOfRange(0, 16)
            val ct = data.copyOfRange(16, data.size)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            stored
        }
    }
}
