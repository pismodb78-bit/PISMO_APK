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

/**
 * Статус отношений "дружбы" между мной и другим пользователем — таблица
 * `friends` (user_id, friend_id, status: 0=заявка/1=принята), уже созданная
 * и используемая десктоп-клиентом на реальном сервере (см. Repository.kt
 * friendStatusBetween). Одна запись на пару пользователей — направление
 * user_id→friend_id значения не имеет для факта дружбы (status=1), но важно
 * для заявки (status=0): кто её отправил.
 */
/**
 * Приватность личных сообщений — ПЕРЕНЕСЕНО из testapk (user_prefs.dm_privacy).
 * 0 = принимать личные сообщения от всех, 1 = только от друзей. Хранится в
 * ДВУХ местах на выбор (user_prefs.dm_privacy — основное, users.dm_privacy —
 * запасное на случай если таблица user_prefs недоступна) — та же логика,
 * что и в testapk FriendsRepository, для совместимости с обеими схемами.
 */
enum class DmPrivacy(val db: Int) {
    EVERYONE(0), FRIENDS_ONLY(1);
    companion object {
        fun of(v: Int) = if (v == 1) FRIENDS_ONLY else EVERYONE
    }
}

enum class FriendStatus {
    NONE,       // не друзья, заявок нет — можно отправить заявку
    OUTGOING,   // Я отправил заявку, жду принятия
    INCOMING,   // Мне пришла заявка — можно принять/отклонить
    FRIENDS     // Уже друзья (status=1)
}

/** Пользователь + его статус дружбы со мной — для экрана поиска людей. */
data class FriendCandidate(
    val user: User,
    val status: FriendStatus
)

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
    val replySender: String? = null,
    /**
     * true, если это видео-кружок в формате PSMOVID1 (десктоп: VideoCirclePlayer),
     * а не обычный видео-файл. РАНЬШЕ кружок определялся по fileName
     * ("circle..."), но десктоп никогда не пишет fileName для видео/голосовых
     * (AttachKind на десктопе вообще не различает "кружок" — это отдельный
     * параметр videoData в SendMessage), и после унификации с десктопом
     * (fileName=null для AUDIO/VIDEO, см. ChatActivity.onSend) определять
     * кружок по имени стало нечем — ВСЕ video_data-сообщения рисовались как
     * обычное "🎬 Видео" и не открывались (пытались декодироваться как mp4).
     * Теперь флаг считается ДЁШЕВО прямо в SQL (`LEFT(video_data,8)='PSMOVID1'`,
     * см. Repository.loadMessages) — без скачивания самого блоба.
     */
    val isCircle: Boolean = false,
    /**
     * Длительность голосового сообщения в секундах (для AttachKind.AUDIO),
     * либо -1 если не голосовое/неизвестно. РАНЬШЕ на телефоне вообще не
     * было видно, сколько длится голосовое и играет ли оно сейчас —
     * пользователь просил ясный текст вида "Голосовое сообщение (0:07)" и
     * кнопку ▶/⏸. Длительность считается ДЁШЕВО прямо в SQL по размеру WAV
     * (16kHz, mono, 16 бит = 32000 байт/сек, минус 44 байта RIFF-заголовка,
     * см. MediaRec.kt/десктопный WaveFormat(16000,1)) — без скачивания
     * самого блоба.
     */
    val audioDurationSec: Int = -1,
    /** Реакции-эмодзи на это сообщение — ПЕРЕНЕСЕНО из testapk, см.
     *  SocialRepository.reactionsForMessages(). Заполняется отдельным
     *  запросом ПОСЛЕ загрузки страницы сообщений (join прямо в
     *  loadMessages усложнил бы и без того длинный SQL), поэтому по
     *  умолчанию пусто до момента подгрузки. */
    val reactions: List<ReactionSummary> = emptyList(),
    /** Закреплено ли сообщение (pinned_messages) — см. SocialRepository.pinnedIds(). */
    val isPinned: Boolean = false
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

// ════════════════════════════════════════════════════════════════
//  Серверы (Discord-style) — таблицы servers/server_members/
//  server_channels/server_messages/server_roles/server_bans/voice_presence.
//  Та же схема, что использует десктоп-клиент (PISMO_MESSENDGER), поэтому
//  сервер, созданный на ПК, сразу виден и открывается в Android-версии.
// ════════════════════════════════════════════════════════════════

/** Сервер (аналог "гильдии" Discord). */
data class Server(
    val id: Int,
    val name: String,
    val ownerId: Int,
    /**
     * Эмодзи-иконка сервера вместо инициалов — пользователь прямо попросил
     * "новенькое такое как эмодзи сервера ну для удобства" при переносе
     * функций из testapk. У testapk такой колонки тоже нет (там иконки
     * серверов — обычные инициалы, см. ServersScreen.kt), поэтому это НЕ
     * перенос готового кода, а новая колонка `servers.emoji`, добавляемая
     * тем же безопасным паттерном ALTER TABLE ... ADD COLUMN IF NOT EXISTS,
     * что и остальная схема серверов (см. ServerRepository.ensureTables).
     * Пусто — используются инициалы имени, как раньше.
     */
    val emoji: String = ""
) {
    fun isOwner(myId: Int) = ownerId == myId
}

enum class ChannelType { TEXT, VOICE }

/** Канал внутри сервера — текстовый или голосовой. */
data class ServerChannel(
    val id: Int,
    val serverId: Int,
    val name: String,
    val type: ChannelType,
    val position: Int = 0
)

/** Участник сервера (для списка участников / прав). */
data class ServerMember(
    val userId: Int,
    val displayName: String,
    val roleName: String? = null,
    val canBan: Boolean = false,
    val canKick: Boolean = false,
    val canMute: Boolean = false,
    val canManage: Boolean = false,
    val mutedNotifs: Boolean = false,
    /** Право на каналы отдельно от canManage — см. ServerRoleInfo.canChannels
     *  и миграцию 16 (перенесено из testapk). У владельца сервера всегда true. */
    val canChannels: Boolean = false,
    /** id назначенной роли — нужен для экрана "Роли" (кто в какой роли). */
    val roleId: Int? = null
)

/** Сообщение в текстовом канале сервера (server_messages). */
data class ServerMessage(
    val id: Int,
    val channelId: Int,
    val senderId: Int,
    val senderName: String,
    val text: String,
    val createdAt: String,
    val attach: AttachKind = AttachKind.NONE,
    val fileName: String? = null,
    val replyToId: Int = -1,
    val replyPreview: String? = null,
    val replySender: String? = null,
    /** См. Message.reactions/isPinned выше — тот же перенос из testapk,
     *  но для сообщений в текстовых каналах серверов (scope=SERVER).
     *  ВАЖНО: у server_messages в реальной БД (проверено SHOW CREATE TABLE)
     *  НЕТ колонок is_deleted/edited_at — правка/удаление сообщений в
     *  каналах серверов десктоп-версией не реализовано, поэтому здесь
     *  этих полей тоже нет (не выдумываем несуществующий на сервере
     *  функционал). */
    val reactions: List<ReactionSummary> = emptyList(),
    val isPinned: Boolean = false
) {
    fun isMine(myId: Int) = senderId == myId
}

/** Участник "в эфире" голосового канала сервера (voice_presence). */
data class VoicePresenceEntry(
    val channelId: Int,
    val userId: Int,
    val displayName: String,
    val streaming: Boolean
)

// ════════════════════════════════════════════════════════════════
//  Реакции / закреп / история правок — ПЕРЕНЕСЕНО из testapk
//  (pismodb78-bit/testapk, полный Compose-порт актуальной ПК-версии).
//  Раньше в Android-версии этого не было вообще, хотя таблицы
//  message_reactions/pinned_messages/message_edits УЖЕ существуют и
//  используются на реальном сервере (проверено напрямую SELECT-ом —
//  видно live-данные из десктоп-клиента). Т.е. это не "новая функция с
//  нуля", а давно готовая и рабочая часть общей БД, которую предыдущая
//  версия Android-клиента просто не читала и не писала.
// ════════════════════════════════════════════════════════════════

/**
 * Область сообщения — числовое значение ОБЯЗАНО совпадать с колонкой
 * `scope` в message_reactions/pinned_messages/message_edits на сервере
 * (см. testapk/data/model/Models.kt Scope, тот же порядок значений).
 */
enum class Scope(val db: Int) {
    DM(0), GROUP(1), SERVER(2);

    /** Таблица с самими сообщениями этой области (для JOIN при подгрузке). */
    val table: String
        get() = when (this) {
            DM -> "messages"
            GROUP -> "group_messages"
            SERVER -> "server_messages"
        }
}

/** Сводка одной реакции-эмодзи на сообщение: сколько раз, стоит ли моя. */
data class ReactionSummary(
    val emoji: String,
    val count: Int,
    val mine: Boolean
)

/** Одна запись истории правок сообщения (message_edits.old_text). */
data class MessageEditEntry(
    val oldText: String,
    val editedAt: String
)

/** Закреплённое сообщение в списке "Закреплённые" чата/канала. */
data class PinnedItem(
    val messageId: Int,
    val sender: String,
    val text: String
)

/**
 * Роль на сервере (server_roles) — раньше в Android-версии таблица только
 * СОЗДАВАЛАСЬ (ensureTables), но UI создания/назначения ролей не было
 * вовсе: права участника (canBan/canKick/...) читались, но выдать их
 * можно было только владельцу через прямой SQL. Перенесено из testapk.
 */
/**
 * Непрочитанные + упоминания по одному каналу — ПЕРЕНЕСЕНО из testapk
 * (ServerRepository.badges()). Используется бейджем в списке каналов
 * (item_server_channel.xml tvMentionBadge) и в дальнейшем может пригодиться
 * для общего счётчика на иконке сервера в рейле.
 */
data class ServerChannelBadge(
    val serverId: Int,
    val channelId: Int,
    val unread: Int,
    val mentions: Int,
    val muted: Boolean
)

data class ServerRoleInfo(
    val id: Int,
    val serverId: Int,
    val name: String,
    val colorHex: String,
    val canBan: Boolean,
    val canKick: Boolean,
    val canMute: Boolean,
    val canManage: Boolean,
    /** Отдельное право на каналы (миграция 16, can_channels) — управление
     *  каналами (создать/переименовать/удалить/лимит) НЕ входит в общее
     *  canManage, чтобы можно было доверить каналы без остальных прав. */
    val canChannels: Boolean = false,
    val position: Int = 0
)

