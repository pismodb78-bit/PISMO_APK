package com.pismo.messenger.data

/** Запись пользователя из таблицы `users`. */
data class User(
    val id: Int,
    val name: String,
    val surname: String,
    val login: String,
    val role: String
) {
    val displayName: String
        get() = "$name $surname".trim().ifBlank { login }
}

/** Карточка в списке диалогов / групп. */
data class Conversation(
    val id: Int,
    val title: String,
    val lastMessage: String,
    val unread: Int,
    val isGroup: Boolean,
    val memberCount: Int = 0
)

/** Сообщение (личное или групповое). */
data class Message(
    val id: Int,
    val senderId: Int,
    val senderName: String,
    val text: String,
    val createdAt: String,
    val hasImage: Boolean,
    val imageData: ByteArray? = null
) {
    fun isMine(myId: Int) = senderId == myId
}
