package com.pismo.messenger.data

/** Запись пользователя из таблицы `users`. */
data class User(
    val id: Int,
    val name: String,
    val surname: String,
    val login: String,
    val role: String,
    val isGroupAdmin: Boolean = false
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

/** Тип вложения сообщения. */
enum class AttachKind { NONE, IMAGE, AUDIO, VIDEO, FILE }

/** Сообщение (личное или групповое). Блобы грузятся по требованию. */
data class Message(
    val id: Int,
    val senderId: Int,
    val senderName: String,
    val text: String,
    val createdAt: String,
    val attach: AttachKind = AttachKind.NONE,
    val fileName: String? = null,
    val isEdited: Boolean = false,
    val isDeleted: Boolean = false,
    val isRead: Boolean = false,
    val replyToId: Int = -1,
    val replyPreview: String? = null,
    val replySender: String? = null
) {
    fun isMine(myId: Int) = senderId == myId
}

/** Активная сессия звонка (таблица call_sessions). */
data class CallSession(
    val id: Int,
    val callerId: Int,
    val calleeId: Int,
    val groupId: Int,
    val status: String,     // ringing | active | rejected | ended
    val hasVideo: Boolean,
    val callerName: String = ""
)
