package com.pismo.messenger.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.widget.TextView
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import com.pismo.messenger.data.Repository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Загружает и кэширует реальные фото аватарок (users.avatar_data BLOB) поверх
 * "буквы на цветном фоне" (Avatars.kt). РАНЬШЕ Android рисовал ТОЛЬКО букву —
 * даже если в БД была настоящая фотография (десктоп её туда явно сохранил
 * через AvatarStore.SaveMyAvatar) — пользователь прямо просил "в бд есть
 * аватарки и их можно менять в профиле, нужно сделать это [и на телефоне]".
 *
 * Аватарки во всём приложении показываются на TextView с круглым фоном
 * (avatar_bg) — вместо замены на ImageView (что потребовало бы менять все
 * layout-файлы и адаптеры) сюда просто подставляется круглый
 * RoundedBitmapDrawable как compound-фон TextView, когда фото загружено;
 * если фото нет/не загрузилось — остаётся буква (Avatars.apply), поведение
 * не меняется.
 */
object AvatarLoader {
    // uid -> Bitmap. ВАЖНО: android.util.LruCache НЕ ДОПУСКАЕТ null ни как
    // ключ, ни как значение — put(key, null) кидает NullPointerException.
    // РАНЬШЕ здесь было `LruCache<Int, Bitmap?>` и код клал `cache.put(uid,
    // bmp)`, где bmp мог быть null (для пользователей БЕЗ аватарки) — это и
    // роняло приложение с крашем при открытии любого экрана со списком
    // людей (список ЛС, "Найти друзей", участники группы и т.п.), как только
    // там встречался хоть один человек без фото. Теперь "нет аватарки"
    // хранится ОТДЕЛЬНО, во множестве noPhoto, а в сам LruCache попадают
    // только реальные, ненулевые Bitmap.
    private val cache = LruCache<Int, Bitmap>(64)
    private val noPhoto = HashSet<Int>()
    private val scope = CoroutineScope(Dispatchers.Main)
    private val pending = HashSet<Int>()

    /** Сбрасывает кеш для uid — вызывается после смены СВОЕЙ аватарки. */
    fun invalidate(uid: Int) {
        cache.remove(uid)
        noPhoto.remove(uid)
    }

    /** Применяет букву+цвет СРАЗУ (без ожидания сети), затем в фоне подгружает
     *  реальное фото и подменяет фон, если оно есть. Безопасно вызывать из
     *  onBindViewHolder — если view будет переиспользован раньше, чем придёт
     *  ответ, применится к уже другому uid (см. проверку тега). */
    fun applyWithPhoto(view: TextView, name: String, uid: Int) {
        Avatars.apply(view, name, uid)
        view.tag = uid

        val cached = cache.get(uid)
        if (cached != null) {
            setRoundedBackground(view, cached)
            return
        }
        if (noPhoto.contains(uid)) return // уже знаем, что фото нет
        if (!pending.add(uid)) return

        scope.launch {
            val bytes = runCatching { Repository.getAvatar(uid) }.getOrNull()
            pending.remove(uid)
            val bmp = if (bytes != null) withContext(Dispatchers.Default) {
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            } else null
            if (bmp != null) {
                cache.put(uid, bmp)
                if (view.tag == uid) setRoundedBackground(view, bmp)
            } else {
                noPhoto.add(uid)
            }
        }
    }

    private fun setRoundedBackground(view: TextView, bmp: Bitmap) {
        val drawable: Drawable = RoundedBitmapDrawableFactory.create(view.resources, bmp).apply {
            isCircular = true
        }
        view.text = "" // прячем букву — видно только фото
        view.background = drawable
    }
}

