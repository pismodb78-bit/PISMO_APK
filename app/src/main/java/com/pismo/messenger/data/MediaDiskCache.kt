package com.pismo.messenger.data

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * Дисковый кеш БАЙТОВ вложений (в первую очередь картинок) — по прямой
 * жалобе пользователя: "у чатов нету кэша чаты долго грузит а имменно
 * картинки". РАНЬШЕ картинки кэшировались ТОЛЬКО в памяти процесса
 * (см. ChatActivity.imageCache — LruCache<Int, Bitmap> на 40 штук):
 * это ускоряло повторный скролл того же открытого чата, но при каждом
 * новом открытии Activity (свежий вход в чат, перезапуск процесса Android
 * после сворачивания — то же самое, из-за чего чинили Session в прошлой
 * сессии) кеш обнулялся, и КАЖДАЯ картинка перекачивалась из MySQL заново
 * по сети — отсюда и жалоба "долго грузит".
 *
 * Здесь — второй уровень: сырые байты вложения (то, что реально пришло из
 * image_data/video_data и т.п.) складываются на диск приложения (cacheDir,
 * не требует разрешений, чистится системой при нехватке места). Ключ —
 * "scope_messageId_column" (сообщение с одним и тем же id не могло сменить
 * вложение — на десктопе и Android редактирование вложения не поддерживается,
 * есть только правка ТЕКСТА), поэтому кеш по id безопасен и не протухает.
 */
object MediaDiskCache {

    private fun dir(ctx: Context): File = File(ctx.cacheDir, "media_cache").apply { mkdirs() }

    private fun keyFor(scope: String, messageId: Int, column: String): String {
        val raw = "${scope}_${messageId}_$column"
        // Имя файла должно быть безопасным для файловой системы — хэшируем,
        // а не просто заменяем спецсимволы (короче и предсказуемая длина).
        val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun get(ctx: Context, scope: String, messageId: Int, column: String): ByteArray? = runCatching {
        val f = File(dir(ctx), keyFor(scope, messageId, column))
        if (f.exists()) f.readBytes() else null
    }.getOrNull()

    fun put(ctx: Context, scope: String, messageId: Int, column: String, bytes: ByteArray) {
        runCatching {
            File(dir(ctx), keyFor(scope, messageId, column)).writeBytes(bytes)
        }
    }

    /** Общий размер кеша в байтах — для экрана настроек ("Очистить кеш: 12 МБ"). */
    fun sizeBytes(ctx: Context): Long = runCatching {
        dir(ctx).listFiles()?.sumOf { it.length() } ?: 0L
    }.getOrDefault(0L)

    fun clear(ctx: Context) {
        runCatching { dir(ctx).deleteRecursively() }
    }
}
