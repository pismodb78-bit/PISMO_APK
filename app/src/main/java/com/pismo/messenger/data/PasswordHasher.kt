package com.pismo.messenger.data

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Хеширование паролей — ДОЛЖНО понимать тот же формат, что и десктоп-клиент,
 * который недавно (по словам пользователя, скриншот таблицы `users`) начал
 * хешировать пароли администратора при регистрации через десктоп:
 *
 *   pbkdf2$<iterations>$<salt в Base64>$<hash в Base64>
 *
 * Пример реальной строки из БД:
 *   pbkdf2$100000$zpoEhWx7Ytoj/1Em6mPKdg==$bwV3/mRM3taoPWbD/bRXdjQGp+gAp4/SgZKC9bdYM9E=
 *
 * Соль — 16 байт, хеш — 32 байта (SHA-256), количество итераций хранится в
 * самой строке (не хардкодится) — так что даже если десктоп в будущем
 * поменяет итерации по умолчанию, старые записи в БД останутся проверяемыми.
 *
 * ВАЖНО про историю: часть пользователей в БД ЕЩЁ хранит пароль ОБЫЧНЫМ
 * ТЕКСТОМ (учётные записи, созданные до перехода на pbkdf2, либо десктопной
 * версией, которая пока не переписывает существующие пароли). Именно поэтому
 * Repository.login() сравнивает ОБА варианта: если значение в колонке
 * password начинается с "pbkdf2$" — проверяем через verify(), иначе сравниваем
 * как обычный текст (старое поведение). Если проверка прошла успешно со
 * старым текстовым паролем — тут же перехешируем и сохраняем в БД в формате
 * pbkdf2, чтобы со временем ВСЕ пароли в базе стали хешированными без
 * необходимости просить пользователей вручную менять пароль.
 */
object PasswordHasher {
    private const val PREFIX = "pbkdf2"
    private const val DEFAULT_ITERATIONS = 100_000
    private const val SALT_BYTES = 16
    private const val HASH_BYTES = 32 // SHA-256 = 32 байта, как в реальных записях БД

    fun isHashed(stored: String): Boolean = stored.startsWith("$PREFIX$")

    /** Хеширует новый пароль в формате pbkdf2$iterations$salt$hash. */
    fun hash(password: String, iterations: Int = DEFAULT_ITERATIONS): String {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val hash = pbkdf2(password, salt, iterations, HASH_BYTES)
        return "$PREFIX$${iterations}$${b64(salt)}$${b64(hash)}"
    }

    /** Сверяет пароль с сохранённым хешем pbkdf2$... — молча false при
     *  повреждённой/непонятной строке (не кидает исключений наружу). */
    fun verify(password: String, stored: String): Boolean {
        val parts = stored.split("$")
        // ["pbkdf2", iterations, salt, hash] — ровно 4 части.
        if (parts.size != 4 || parts[0] != PREFIX) return false
        return try {
            val iterations = parts[1].toInt()
            val salt = Base64.decode(parts[2], Base64.DEFAULT)
            val expected = Base64.decode(parts[3], Base64.DEFAULT)
            val actual = pbkdf2(password, salt, iterations, expected.size)
            // Сравнение за постоянное время — не сливаем длину совпадения через тайминг.
            constantTimeEquals(actual, expected)
        } catch (e: Exception) {
            false
        }
    }

    private fun pbkdf2(password: String, salt: ByteArray, iterations: Int, keyLenBytes: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, keyLenBytes * 8)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return factory.generateSecret(spec).encoded
    }

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var result = 0
        for (i in a.indices) result = result or (a[i].toInt() xor b[i].toInt())
        return result == 0
    }
}
