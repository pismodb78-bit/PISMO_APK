package com.pismo.messenger.data

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Шифрование текста сообщений — ДОЛЖНО побайтово совпадать с десктоп-клиентом
 * (PISMO_MESSENDGER/PISMO/Crypto.cs), иначе сообщения между Android и Windows
 * не читаются (каждая сторона видит чужой формат как "шифрованный мусор").
 *
 * ВАЖНО ПРО ИСТОРИЮ ЭТОГО ФАЙЛА: раньше здесь была реализация ТОЛЬКО формата
 * "enc:v1:" (AES-256-CBC, без проверки целостности) — она была написана по
 * состоянию десктопного Crypto.cs НА ТОТ МОМЕНТ. Позже выяснилось (аудит,
 * см. ANDROID_AUDIT.md, раздел 4 "Шифрование"), что десктоп-клиент уже
 * ОБНОВЛЁН и теперь пишет НОВЫЕ сообщения в формате "enc:v2:" (AES-256-GCM),
 * а старый "enc:v1:" оставлен только для ЧТЕНИЯ уже сохранённой истории.
 * Реальный текст десктопного Crypto.cs пользователь прислал напрямую (он не
 * мог просто скопировать файл с ПК в песочницу) — эта реализация СВЕРЕНА
 * С НИМ построчно, включая порядок байт в комбинированном массиве
 * (nonce(12) + tag(16) + ciphertext) и использование java.security.SecureRandom
 * для генерации nonce.
 *
 * Форматы (актуально на обеих платформах):
 *   "enc:v2:" + base64(nonce(12) + tag(16) + шифртекст) — AES-256-GCM.
 *     Аутентифицированное шифрование: тег гарантирует ЦЕЛОСТНОСТЬ и подлинность
 *     (подменённый/битый шифртекст не расшифруется молча — просто не пройдёт
 *     проверку тега, GCM бросит исключение, которое мы здесь ловим и
 *     возвращаем исходную строку "как есть", а не пустоту/краш).
 *   "enc:v1:" + base64(IV(16) + шифртекст) — AES-256-CBC (LEGACY, только чтение).
 *     Именно так работал десктоп ДО перехода на GCM — нужен, чтобы старые
 *     сообщения (отправленные до этого перехода, в т.ч. с телефона) не стали
 *     нечитаемым мусором ни на ПК, ни здесь.
 *   "ENC::" — ЕЩЁ более старый Android-only формат (до того, как Android
 *     вообще был приведён в соответствие с десктопом) — тоже только чтение.
 *   Без префикса — обычный текст, возвращается как есть.
 *
 * Новые сообщения Android теперь ТОЖЕ пишет в v2/GCM (как и десктоп) — иначе
 * если бы Android продолжал писать v1, а десктоп уже писал v2, со временем
 * получилась бы путаница "кто что понимает", и v1-путь на десктопе рано или
 * поздно могли бы вообще убрать как unused legacy-код.
 *
 * ВНИМАНИЕ: ключ по-прежнему общий и зашит в приложении — это защита «не
 * прочитать/не подменить прямо в БД», но НЕ end-to-end: кто получил APK,
 * теоретически может декомпилировать и вытащить ключ. Для дружеского
 * мессенджера этого достаточно (см. ANDROID_AUDIT.md).
 */
object Crypto {
    private const val PREFIX_V1 = "enc:v1:" // AES-CBC (старый, только чтение)
    private const val PREFIX_V2 = "enc:v2:" // AES-GCM (пишем сейчас — как и десктоп)
    private const val NONCE_LEN = 12        // рекомендованный размер nonce для GCM
    private const val TAG_LEN = 16          // размер тега аутентификации GCM (байт)
    private const val TAG_LEN_BITS = TAG_LEN * 8 // GCMParameterSpec в Java хочет длину тега В БИТАХ

    // Устаревший Android-only формат, которым Android шифровал сообщения ДО
    // того, как был впервые приведён в соответствие с десктоп-клиентом.
    // Оставлен только для чтения совсем старой истории — новые сообщения им
    // больше не шифруются никогда.
    private const val LEGACY_PREFIX = "ENC::"
    private val legacyKey: SecretKeySpec by lazy {
        val sha = MessageDigest.getInstance("SHA-256")
            .digest("PISMO_secret_key_2024".toByteArray(Charsets.UTF_8))
        SecretKeySpec(sha, "AES")
    }

    // Тот же ключ, что и в десктоп-клиенте (Crypto.cs) — используется ОБОИМИ
    // форматами v1 и v2 (десктоп тоже не меняет ключ при переходе на GCM,
    // см. присланный исходник). Менять нельзя — иначе все сообщения (свои
    // старые и чужие с ПК) перестанут расшифровываться.
    private val key: SecretKeySpec by lazy {
        val sha = MessageDigest.getInstance("SHA-256")
            .digest("PISMO::message::secret::v1::do-not-change".toByteArray(Charsets.UTF_8))
        SecretKeySpec(sha, "AES")
    }

    /** Шифрует текст в НОВОМ формате enc:v2: (AES-256-GCM) — так же, как
     *  десктоп-клиент пишет сейчас (см. Crypto.cs.Enc). */
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return plain
        return try {
            val pt = plain.toByteArray(Charsets.UTF_8)
            val nonce = ByteArray(NONCE_LEN).also { SecureRandom().nextBytes(it) }

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_LEN_BITS, nonce))
            // В JCA (в отличие от .NET AesGcm) тег дописывается сразу В КОНЕЦ
            // ciphertext одним массивом — поэтому здесь его не нужно собирать
            // отдельно, как в C#-версии; ниже просто разрезаем результат
            // ОБРАТНО в раздельные nonce/tag/ciphertext, чтобы итоговый
            // на-проводе формат совпадал байт-в-байт с десктопом
            // (nonce(12) + tag(16) + ciphertext), а не как их даёт сам JCA
            // (ciphertext + tag(16)).
            val encrypted = cipher.doFinal(pt)
            val ctLen = encrypted.size - TAG_LEN
            val ct = encrypted.copyOfRange(0, ctLen)
            val tag = encrypted.copyOfRange(ctLen, encrypted.size)

            val combined = ByteArray(NONCE_LEN + TAG_LEN + ct.size)
            System.arraycopy(nonce, 0, combined, 0, NONCE_LEN)
            System.arraycopy(tag, 0, combined, NONCE_LEN, TAG_LEN)
            System.arraycopy(ct, 0, combined, NONCE_LEN + TAG_LEN, ct.size)
            PREFIX_V2 + Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (e: Exception) {
            plain // в случае сбоя — отправляем как есть, чтобы не потерять текст
        }
    }

    /** Расшифровывает текст: свежий enc:v2: (GCM) с проверкой целостности,
     *  legacy enc:v1: (CBC) от старых сообщений/десктопа до перехода на GCM,
     *  ещё более старый Android-only ENC:: — или возвращает как есть, если
     *  формат не распознан (обычный незашифрованный текст). */
    fun decrypt(stored: String): String {
        if (stored.isEmpty()) return stored

        // Новый формат: AES-GCM с проверкой целостности.
        if (stored.startsWith(PREFIX_V2)) {
            return try {
                val data = Base64.decode(stored.substring(PREFIX_V2.length), Base64.NO_WRAP)
                if (data.size < NONCE_LEN + TAG_LEN) return stored
                val nonce = data.copyOfRange(0, NONCE_LEN)
                val tag = data.copyOfRange(NONCE_LEN, NONCE_LEN + TAG_LEN)
                val ct = data.copyOfRange(NONCE_LEN + TAG_LEN, data.size)

                // JCA ожидает ciphertext+tag ОДНИМ массивом (в отличие от
                // раздельных параметров .NET AesGcm.Decrypt(nonce, ct, tag, pt))
                // — склеиваем обратно перед вызовом doFinal().
                val cipherInput = ByteArray(ct.size + TAG_LEN)
                System.arraycopy(ct, 0, cipherInput, 0, ct.size)
                System.arraycopy(tag, 0, cipherInput, ct.size, TAG_LEN)

                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LEN_BITS, nonce))
                // Бросит AEADBadTagException, если тег не сошёлся (подмена/порча) —
                // ловим ниже и возвращаем исходную строку, как и десктоп.
                val pt = cipher.doFinal(cipherInput)
                String(pt, Charsets.UTF_8)
            } catch (e: Exception) {
                stored // подмена/битые данные — не падаем, показываем как есть
            }
        }

        // Старый формат: AES-CBC (без проверки целостности) — читаем как
        // раньше, для истории до перехода десктопа на GCM.
        if (stored.startsWith(PREFIX_V1)) {
            return try {
                val data = Base64.decode(stored.substring(PREFIX_V1.length), Base64.NO_WRAP)
                if (data.size <= 16) return stored
                val iv = data.copyOfRange(0, 16)
                val ct = data.copyOfRange(16, data.size)
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(iv))
                String(cipher.doFinal(ct), Charsets.UTF_8)
            } catch (e: Exception) {
                stored
            }
        }

        // Ещё более старый Android-only формат (до первого приведения в
        // соответствие с десктопом) — только чтение самой ранней истории.
        if (stored.startsWith(LEGACY_PREFIX)) {
            return try {
                val data = Base64.decode(stored.substring(LEGACY_PREFIX.length), Base64.NO_WRAP)
                val iv = data.copyOfRange(0, 16)
                val ct = data.copyOfRange(16, data.size)
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(Cipher.DECRYPT_MODE, legacyKey, IvParameterSpec(iv))
                String(cipher.doFinal(ct), Charsets.UTF_8)
            } catch (e: Exception) {
                stored
            }
        }

        return stored // обычный/старый текст без шифрования
    }
}
