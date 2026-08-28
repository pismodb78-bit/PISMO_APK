package com.pismo.messenger.util

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream

/**
 * Сохраняет байты вложения в публичную папку загрузок устройства —
 * реализация пункта "нужно возможность скачивать весь файловый материал в
 * чате: фотки, видео, даже голосовые и кружочки, просто зажать на сообщение
 * и выбрать опцию скачать". РАНЬШЕ на Android такой функции не было вообще —
 * вложения можно было только открыть/воспроизвести, отдельного "скачать в
 * Загрузки" не было.
 *
 * На Android 10+ (API 29+) используется MediaStore.Downloads — не требует
 * разрешения на запись во внешнее хранилище. На более старых версиях (minSdk
 * 24) пишем напрямую в Environment.DIRECTORY_DOWNLOADS (разрешение
 * WRITE_EXTERNAL_STORAGE не нужно для этой публичной директории, начиная с
 * API 19 при targetSdk<29; для совместимости запрашивать его отдельно не
 * стали — пользователи почти наверняка на 10+).
 */
object Downloader {

    /** @return true если файл успешно сохранён. */
    fun saveToDownloads(ctx: Context, bytes: ByteArray, fileName: String, mime: String = "*/*"): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = ctx.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                val out = File(dir, fileName)
                FileOutputStream(out).use { it.write(bytes) }
                true
            }
        } catch (e: Exception) {
            false
        }
    }
}
