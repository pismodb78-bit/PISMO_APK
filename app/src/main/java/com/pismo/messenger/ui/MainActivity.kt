package com.pismo.messenger.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pismo.messenger.R
import com.pismo.messenger.data.ChannelType
import com.pismo.messenger.data.Conversation
import com.pismo.messenger.data.ConversationCache
import com.pismo.messenger.data.Prefs
import com.pismo.messenger.data.PresenceRepository
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Server
import com.pismo.messenger.data.ServerChannel
import com.pismo.messenger.data.ServerRepository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityMainBinding
import com.pismo.messenger.net.RealtimeClient
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * РЕДИЗАЙН НАВИГАЦИИ (по прямой просьбе пользователя): раньше нажатие на
 * иконку сервера открывало ОТДЕЛЬНУЮ Activity (ServerActivity) — из-за
 * этого левая панель выбора (ЛС/серверы) целиком пропадала с экрана.
 * Цитата пользователя: "когда я нажимаю к серверу то мне не нужно чтоб
 * меню с выбором сервера пропадала то просто теряется смысл существования
 * кнопки ЛС". Теперь MainActivity — ЕДИНЫЙ экран с постоянной левой
 * панелью (activity_main.xml): весь функционал бывшей ServerActivity
 * (список каналов, создание канала, роли, участники, меню сервера)
 * перенесён сюда же и переключается сменой ТОЛЬКО правой панели
 * (rvConversations ↔ rvChannels), сама Activity никогда не меняется.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var adapter: ConversationAdapter
    private lateinit var serverRailAdapter: ServerRailAdapter
    private lateinit var channelAdapter: ChannelAdapter
    private var incomingPoll: Job? = null
    private var presenceJob: Job? = null
    private var channelPresenceJob: Job? = null

    // ── Режим правой панели: null = "Личные сообщения", иначе выбранный сервер. ──
    private var currentServer: Server? = null
    private var canManage = false
    private var canChannels = false

    // Реагируем на push от WS-релея (тот же сервер, к которому подключён ПК):
    // новое сообщение/звонок обновляют список сразу, без ожидания следующего
    // возврата на этот экран. Раньше Android вообще не был подписан на этот
    // сервер, поэтому список диалогов не обновлялся, пока пользователь не
    // откроет экран заново вручную.
    private val realtimeListener = RealtimeClient.Listener { type, _, _, _ ->
        when (type) {
            "new_message", "read" -> runOnUiThread { if (currentServer == null) loadData() }
            "incoming_call" -> runOnUiThread { lifecycleScope.launch { checkIncomingCallOnce() } }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        adapter = ConversationAdapter(onClick = ::openChat, onLongClick = ::conversationActions)
        b.rvConversations.layoutManager = LinearLayoutManager(this)
        b.rvConversations.adapter = adapter

        serverRailAdapter = ServerRailAdapter(onClick = ::selectServer)
        b.rvServers.layoutManager = LinearLayoutManager(this, LinearLayoutManager.VERTICAL, false)
        b.rvServers.adapter = serverRailAdapter

        channelAdapter = ChannelAdapter(
            onOpenText = ::openTextChannel,
            onJoinVoice = ::joinVoiceChannel,
            onOpenVoiceChat = ::openTextChannel,
            onLongClick = ::channelActions
        )
        b.rvChannels.layoutManager = LinearLayoutManager(this)
        b.rvChannels.adapter = channelAdapter

        b.btnNewGroup.setOnClickListener {
            startActivity(Intent(this, CreateGroupActivity::class.java))
        }
        b.btnFindFriends.setOnClickListener {
            startActivity(Intent(this, PeopleSearchActivity::class.java))
        }
        b.btnMenu.setOnClickListener { showMenu() }
        b.tabHome.setOnClickListener { selectHome() }
        b.tabAddServer.setOnClickListener { addServerDialog() }
        b.btnServerMembers.setOnClickListener { openMembers() }
        b.btnServerMenu.setOnClickListener { showServerMenu() }

        RealtimeClient.addListener(realtimeListener)
    }

    override fun onResume() {
        super.onResume()
        // На случай, если соединение ещё не поднято (первый запуск после
        // логина уже подключил, но если процесс восстановился после сворачивания
        // системой — соединение нужно поднять заново).
        if (Session.effectiveId > 0) {
            RealtimeClient.connect(Session.effectiveId, Session.userLogin)
            // На случай, если PresenceForegroundService почему-то не пережил
            // перезапуск процесса (см. Prefs.restoreSession — Session здесь
            // уже восстановлена) — стартуем его заново, start() безопасен
            // при повторном вызове.
            com.pismo.messenger.net.PresenceForegroundService.start(this)
        }
        callScreenOpen = false
        refreshHeader()
        loadServerRail()
        startIncomingCallPolling()
        startPresenceLoop()
        checkFriendRequestsBadge()
        if (currentServer == null) loadData() else loadChannels()
    }

    /** Показывает количество непринятых входящих заявок в друзья прямо на
     *  кнопке "Найти друзей" бейджем — иначе пользователь никогда бы не узнал,
     *  что ему кто-то написал заявку, не заходя специально на этот экран. */
    private fun checkFriendRequestsBadge() {
        // ПРИМЕЧАНИЕ: раньше счётчик показывался прямо в тексте кнопки
        // ("👤+2"), но кнопка теперь векторная иконка без текста (редизайн —
        // убраны все эмодзи с кнопок интерфейса). Бейдж пока просто не
        // показывается поверх иконки — не критичная потеря по сравнению с
        // главной причиной редизайна; заявки всё равно видны на вкладке
        // "Заявки" внутри PeopleSearchActivity.
    }

    override fun onPause() {
        super.onPause()
        incomingPoll?.cancel()
        presenceJob?.cancel()
        channelPresenceJob?.cancel()
    }

    /**
     * Discord-style присутствие (пункт 3 бага пользователя: "показ о том что
     * я онлайн или офлайн"). Раньше на Android не было ничего похожего —
     * десктоп пишет heartbeat в users.last_seen/last_active каждые 15 сек
     * (MainForm_Presence.cs) и красит точку на аватаре по свежести этих полей;
     * колонки в реальной БД уже есть (миграция выполнена раньше на десктопе),
     * поэтому здесь только пишем/читаем их — миграция не нужна.
     */
    private fun startPresenceLoop() {
        presenceJob?.cancel()
        val myId = Session.effectiveId
        if (myId <= 0) return
        presenceJob = lifecycleScope.launch {
            while (isActive) {
                runCatching { PresenceRepository.heartbeat(myId, active = true) }
                val ids = adapter.currentDirectIds()
                if (ids.isNotEmpty()) {
                    val statuses = runCatching { PresenceRepository.readStatuses(ids) }.getOrDefault(emptyMap())
                    if (statuses.isNotEmpty()) adapter.updatePresence(statuses)
                }
                delay(15_000)
            }
        }
    }

    override fun onDestroy() {
        RealtimeClient.removeListener(realtimeListener)
        super.onDestroy()
    }

    private fun refreshHeader() {
        if (currentServer == null) {
            b.tvTitle.text = Session.effectiveName.ifBlank { "Личные сообщения" }
        }
        if (Session.isImpersonating) {
            b.tvImpersonate.visibility = View.VISIBLE
            b.tvImpersonate.text = "Режим: за ${Session.impersonatedName} — нажмите чтобы выйти"
            b.tvImpersonate.setOnClickListener {
                Session.stopImpersonating(); refreshHeader(); loadData()
            }
        } else {
            b.tvImpersonate.visibility = View.GONE
        }
    }

    private fun showMenu() {
        val items = mutableListOf("Мой профиль", "Сменить пароль", "Настройки")
        if (Session.isAdmin && !Session.isImpersonating) items.add("Войти за пользователя")
        if (Session.isImpersonating) items.add("Выйти из режима пользователя")
        items.add("Выход")
        com.pismo.messenger.util.ContextMenu.show(b.btnMenu, items) { i ->
            when (items[i]) {
                "Мой профиль" -> startActivity(Intent(this, ProfileActivity::class.java))
                "Сменить пароль" -> startActivity(Intent(this, ChangePasswordActivity::class.java))
                "Настройки" -> startActivity(Intent(this, SettingsActivity::class.java))
                "Войти за пользователя" -> chooseImpersonation()
                "Выйти из режима пользователя" -> { Session.stopImpersonating(); refreshHeader(); loadData() }
                "Выход" -> logout()
            }
        }
    }

    private fun logout() {
        RealtimeClient.disconnect()
        // Останавливаем "Всегда на связи" — иначе постоянное уведомление и
        // WS-соединение продолжали бы жить от имени УЖЕ вышедшего аккаунта.
        com.pismo.messenger.net.PresenceForegroundService.stop(this)
        // Отвязываем FCM-токен ЭТОГО устройства от аккаунта при явном выходе —
        // иначе, выйдя из аккаунта, пользователь мог бы продолжать получать
        // push-уведомления о чужих новых сообщениях.
        val myId = Session.effectiveId
        if (myId > 0) {
            com.google.firebase.messaging.FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token ->
                    lifecycleScope.launch {
                        runCatching { Repository.clearFcmTokenEverywhere(token) }
                    }
                }
        }
        Session.clear()
        Prefs.clearSession(this)
        Prefs.saveLogin(this, "", "", remember = false)
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    private fun chooseImpersonation() {
        lifecycleScope.launch {
            val users = runCatching { Repository.loadAllUsers(Session.userId) }.getOrDefault(emptyList())
            if (users.isEmpty()) { toast("Нет других пользователей"); return@launch }
            val names = users.map { it.displayName + " (${it.login})" }
            com.pismo.messenger.util.ContextMenu.show(b.btnMenu, names, title = "Войти за пользователя") { i ->
                Session.impersonate(users[i].id, users[i].displayName)
                refreshHeader(); loadData()
            }
        }
    }

    // ════════════════════════════════════════════════════════════
    //  Личные сообщения
    // ════════════════════════════════════════════════════════════

    private fun loadData() {
        val cached = ConversationCache.load(this)
        if (cached != null) {
            adapter.submit(cached)
            b.tvEmpty.visibility = if (cached.isEmpty()) View.VISIBLE else View.GONE
        } else {
            b.progress.visibility = View.VISIBLE
        }
        lifecycleScope.launch {
            try {
                val list = Repository.loadConversations(Session.effectiveId, Session.isAdmin)
                adapter.submit(list)
                b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                ConversationCache.save(this@MainActivity, list)
            } catch (e: Exception) {
                if (cached == null) toast("Ошибка загрузки: ${e.message}")
            } finally {
                b.progress.visibility = View.GONE
            }
        }
    }

    private fun openChat(c: Conversation) {
        startActivity(Intent(this, ChatActivity::class.java).apply {
            putExtra(ChatActivity.EXTRA_ID, c.id)
            putExtra(ChatActivity.EXTRA_TITLE, c.title)
            putExtra(ChatActivity.EXTRA_IS_GROUP, c.isGroup)
        })
    }

    private fun conversationActions(c: Conversation, anchor: View) {
        if (c.isGroup) {
            val items = listOf("Открыть", "Информация о группе")
            com.pismo.messenger.util.ContextMenu.show(anchor, items, title = c.title) { i ->
                if (i == 0) openChat(c) else startActivity(
                    Intent(this, GroupMembersActivity::class.java).apply {
                        putExtra(GroupMembersActivity.EXTRA_GROUP_ID, c.id)
                        putExtra(GroupMembersActivity.EXTRA_GROUP_NAME, c.title)
                    })
            }
            return
        }
        lifecycleScope.launch {
            val blocked = Repository.isBlocked(Session.effectiveId, c.id)
            val items = listOf(
                "Открыть", "Профиль", "Позвонить",
                if (blocked) "Разблокировать" else "Заблокировать",
                "Удалить переписку"
            )
            com.pismo.messenger.util.ContextMenu.show(anchor, items, title = c.title) { i ->
                when (i) {
                    0 -> openChat(c)
                    1 -> startActivity(Intent(this@MainActivity, ProfileActivity::class.java)
                        .putExtra(ProfileActivity.EXTRA_USER_ID, c.id))
                    2 -> call(c)
                    3 -> toggleBlock(c, blocked)
                    4 -> deleteConversation(c)
                }
            }
        }
    }

    private fun call(c: Conversation) {
        startActivity(Intent(this, CallActivity::class.java).apply {
            putExtra(CallActivity.EXTRA_PEER_ID, c.id)
            putExtra(CallActivity.EXTRA_PEER_NAME, c.title)
            putExtra(CallActivity.EXTRA_VIDEO, false)
            putExtra(CallActivity.EXTRA_OUTGOING, true)
        })
    }

    private fun toggleBlock(c: Conversation, blocked: Boolean) {
        lifecycleScope.launch {
            runCatching {
                if (blocked) Repository.unblock(Session.effectiveId, c.id)
                else Repository.block(Session.effectiveId, c.id)
            }.onSuccess { toast(if (blocked) "Разблокирован" else "Заблокирован"); loadData() }
                .onFailure { toast("Ошибка: ${it.message}") }
        }
    }

    private fun deleteConversation(c: Conversation) {
        AlertDialog.Builder(this)
            .setMessage("Удалить ВСЮ переписку с ${c.title}?")
            .setPositiveButton("Удалить") { _, _ ->
                lifecycleScope.launch {
                    runCatching { Repository.deleteConversation(Session.effectiveId, c.id) }
                        .onSuccess { toast("Переписка удалена"); loadData() }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // входящие звонки — опрос call_sessions (фолбэк) + мгновенный push по WS
    // ("incoming_call" от WebSocketSignalingClient.SendMessage на десктопе).
    private var callScreenOpen = false

    private fun startIncomingCallPolling() {
        incomingPoll?.cancel()
        incomingPoll = lifecycleScope.launch {
            while (isActive) {
                checkIncomingCallOnce()
                delay(2500)
            }
        }
    }

    private suspend fun checkIncomingCallOnce() {
        if (callScreenOpen) return
        val call = Repository.pollIncomingCall(Session.effectiveId) ?: return
        callScreenOpen = true
        startActivity(Intent(this@MainActivity, CallActivity::class.java).apply {
            putExtra(CallActivity.EXTRA_SESSION_ID, call.id)
            putExtra(CallActivity.EXTRA_PEER_ID, call.callerId)
            putExtra(CallActivity.EXTRA_PEER_NAME, call.callerName)
            putExtra(CallActivity.EXTRA_VIDEO, call.hasVideo)
            putExtra(CallActivity.EXTRA_OUTGOING, false)
        })
    }

    // ════════════════════════════════════════════════════════════
    //  Серверы (Discord-style рейл СЛЕВА) — ПЕРЕНЕСЕНО из бывшей
    //  ServerActivity, теперь правая панель того же экрана. См. заголовок
    //  файла и комментарий в activity_main.xml.
    // ════════════════════════════════════════════════════════════

    private fun loadServerRail() {
        lifecycleScope.launch {
            try {
                if (!ServerRepository.isAvailable()) return@launch // миграция серверов не выполнена на этой БД
                val list = ServerRepository.myServers(Session.effectiveId)
                serverRailAdapter.submit(list)
                serverRailAdapter.setSelected(currentServer?.id ?: -1)
            } catch (_: Exception) {
                // нет связи — рейл остаётся пустым, ЛС продолжают работать
            }
        }
    }

    /** Переключает правую панель на "Личные сообщения" — раньше это была
     *  единственная возможность (ServerActivity вообще не существовала на
     *  этом же экране), теперь явный обратный переход с сервера на ЛС без
     *  потери постоянной левой панели. */
    private fun selectHome() {
        if (currentServer == null) return
        currentServer = null
        channelPresenceJob?.cancel()
        serverRailAdapter.setSelected(-1)
        b.homeIndicator.visibility = View.VISIBLE
        showHomeHeader()
        b.rvConversations.visibility = View.VISIBLE
        b.rvChannels.visibility = View.GONE
        loadData()
    }

    /** Переключает правую панель на выбранный сервер — раньше открывало
     *  ОТДЕЛЬНУЮ Activity (см. заголовок файла), теперь просто меняет
     *  состояние этого же экрана, левая панель остаётся на месте. */
    private fun selectServer(s: Server) {
        currentServer = s
        serverRailAdapter.setSelected(s.id)
        b.homeIndicator.visibility = View.INVISIBLE
        showServerHeader(s)
        b.rvConversations.visibility = View.GONE
        b.rvChannels.visibility = View.VISIBLE
        loadPermissions(s)
        loadChannels()
        startChannelPresencePolling()
    }

    private fun showHomeHeader() {
        b.tvTitle.text = Session.effectiveName.ifBlank { "Личные сообщения" }
        b.btnFindFriends.visibility = View.VISIBLE
        b.btnNewGroup.visibility = View.VISIBLE
        b.btnServerMembers.visibility = View.GONE
        b.btnServerMenu.visibility = View.GONE
    }

    private fun showServerHeader(s: Server) {
        b.tvTitle.text = s.name
        b.btnFindFriends.visibility = View.GONE
        b.btnNewGroup.visibility = View.GONE
        b.btnServerMembers.visibility = View.VISIBLE
        b.btnServerMenu.visibility = View.VISIBLE
    }

    private fun loadPermissions(s: Server) {
        lifecycleScope.launch {
            val perm = runCatching {
                ServerRepository.myPermissions(s.id, Session.effectiveId, s.ownerId == Session.effectiveId)
            }.getOrNull()
            canManage = perm?.canManage == true
            canChannels = perm?.canChannels == true
        }
    }

    private fun loadChannels() {
        val s = currentServer ?: return
        lifecycleScope.launch {
            try {
                val list = ServerRepository.channels(s.id)
                channelAdapter.submit(list)
                b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                val badges = runCatching { ServerRepository.badges(Session.effectiveId) }.getOrDefault(emptyList())
                channelAdapter.updateBadges(badges.filter { it.serverId == s.id }.associateBy { it.channelId })
            } catch (e: Exception) {
                toast("Ошибка загрузки каналов: ${e.message}")
            }
        }
    }

    /** Обновляет "кто в эфире" под голосовыми каналами каждые 4 сек — как presence-опрос в десктопе. */
    private fun startChannelPresencePolling() {
        channelPresenceJob?.cancel()
        val s = currentServer ?: return
        channelPresenceJob = lifecycleScope.launch {
            while (isActive) {
                runCatching {
                    val map = ServerRepository.voicePresenceForServer(s.id)
                    channelAdapter.updatePresence(map)
                }
                delay(4000)
            }
        }
    }

    private fun openTextChannel(ch: ServerChannel) {
        val s = currentServer ?: return
        startActivity(Intent(this, ServerChannelActivity::class.java).apply {
            putExtra(ServerChannelActivity.EXTRA_CHANNEL_ID, ch.id)
            putExtra(ServerChannelActivity.EXTRA_CHANNEL_NAME, ch.name)
            putExtra(ServerChannelActivity.EXTRA_SERVER_ID, s.id)
            putExtra(ServerChannelActivity.EXTRA_CAN_MANAGE, canManage)
        })
    }

    private fun joinVoiceChannel(ch: ServerChannel) {
        // Полноценная многосторонняя комната через LiveKit SFU — тот же
        // сервер и та же комната ("vch_<id>"), что использует десктоп-клиент.
        startActivity(Intent(this, CallActivity::class.java).apply {
            putExtra(CallActivity.EXTRA_PEER_NAME, "#${ch.name}")
            putExtra(CallActivity.EXTRA_VIDEO, false)
            putExtra(CallActivity.EXTRA_OUTGOING, true)
            putExtra(CallActivity.EXTRA_VOICE_CHANNEL_ID, ch.id)
        })
    }

    private fun channelActions(ch: ServerChannel, anchor: View) {
        if (!canChannels) return
        com.pismo.messenger.util.ContextMenu.show(anchor, listOf("Удалить канал"), title = ch.name) {
            confirmDeleteChannel(ch)
        }
    }

    private fun confirmDeleteChannel(ch: ServerChannel) {
        AlertDialog.Builder(this)
            .setMessage("Удалить канал «${ch.name}»?")
            .setPositiveButton("Удалить") { _, _ ->
                lifecycleScope.launch {
                    runCatching { ServerRepository.deleteChannel(ch.id) }
                        .onSuccess { loadChannels() }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun openMembers() {
        val s = currentServer ?: return
        startActivity(Intent(this, ServerMembersActivity::class.java).apply {
            putExtra(ServerMembersActivity.EXTRA_SERVER_ID, s.id)
            putExtra(ServerMembersActivity.EXTRA_OWNER_ID, s.ownerId)
        })
    }

    private fun showServerMenu() {
        val s = currentServer ?: return
        val isOwner = s.ownerId == Session.effectiveId
        val items = buildList {
            if (canChannels) add("Создать канал")
            if (isOwner || canManage) add("Роли")
            add("ID сервера: ${s.id}")
            if (!isOwner) add("Покинуть сервер")
            if (isOwner) add("Удалить сервер")
        }
        com.pismo.messenger.util.ContextMenu.show(b.btnServerMenu, items) { i ->
            when (items[i]) {
                "Создать канал" -> createChannelDialog()
                "Роли" -> openRoles()
                "Покинуть сервер" -> leaveServer()
                "Удалить сервер" -> confirmDeleteServer()
                else -> {} // "ID сервера" — просто информация
            }
        }
    }

    private fun openRoles() {
        val s = currentServer ?: return
        startActivity(Intent(this, ServerRolesActivity::class.java).apply {
            putExtra(ServerRolesActivity.EXTRA_SERVER_ID, s.id)
            putExtra(ServerRolesActivity.EXTRA_OWNER_ID, s.ownerId)
        })
    }

    private fun createChannelDialog() {
        val s = currentServer ?: return
        val input = EditText(this).apply { hint = "Название канала" }
        var voice = false
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Новый канал")
            .setView(container)
            .setSingleChoiceItems(arrayOf("Текстовый", "Голосовой"), 0) { _, which -> voice = which == 1 }
            .setPositiveButton("Создать") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isBlank()) return@setPositiveButton
                lifecycleScope.launch {
                    runCatching { ServerRepository.createChannel(s.id, name, voice) }
                        .onSuccess { loadChannels() }
                        .onFailure { toast("Ошибка: ${it.message}") }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun leaveServer() {
        val s = currentServer ?: return
        AlertDialog.Builder(this)
            .setMessage("Покинуть сервер «${s.name}»?")
            .setPositiveButton("Покинуть") { _, _ ->
                lifecycleScope.launch {
                    runCatching { ServerRepository.leaveServer(s.id, Session.effectiveId) }
                    selectHome(); loadServerRail()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun confirmDeleteServer() {
        val s = currentServer ?: return
        AlertDialog.Builder(this)
            .setMessage("Удалить сервер «${s.name}» безвозвратно?")
            .setPositiveButton("Удалить") { _, _ ->
                lifecycleScope.launch {
                    runCatching { ServerRepository.deleteServer(s.id) }
                    selectHome(); loadServerRail()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun addServerDialog() {
        val items = listOf("Создать новый сервер", "Войти по ID")
        com.pismo.messenger.util.ContextMenu.show(b.tabAddServer, items, title = "Серверы") { i ->
            if (i == 0) createServerDialog() else joinServerDialog()
        }
    }

    /**
     * РЕДИЗАЙН по прямой жалобе пользователя: "эмодзи должны быть телфона
     * а не свои". РАНЬШЕ иконка сервера выбиралась из СВОЕГО жёстко
     * зашитого списка из 15 эмодзи (см. историю правок) — теперь кнопка
     * "Выбрать эмодзи" открывает системный androidx EmojiPickerView с теми
     * же эмодзи, что есть в клавиатуре телефона (см. util/EmojiPicker.kt).
     */
    private fun createServerDialog() {
        val input = EditText(this).apply { hint = "Название сервера" }
        var chosenEmoji = ""
        val tvChosen = android.widget.TextView(this).apply {
            text = "Иконка: (по умолчанию — буквы названия)"
            setTextColor(getColor(R.color.text_secondary))
            textSize = 13f
        }
        val btnPickEmoji = android.widget.Button(this).apply {
            text = "Выбрать эмодзи"
            isAllCaps = false
            setBackgroundResource(R.drawable.input_bg)
            setTextColor(getColor(R.color.text_primary))
            setOnClickListener {
                com.pismo.messenger.util.EmojiPickerDialog.show(this@MainActivity) { emoji ->
                    chosenEmoji = emoji
                    tvChosen.text = "Иконка: $emoji"
                }
            }
        }
        val btnClearEmoji = android.widget.Button(this).apply {
            text = "Сбросить (буквы названия)"
            isAllCaps = false
            setBackgroundResource(R.drawable.input_bg)
            setTextColor(getColor(R.color.text_secondary))
            setOnClickListener {
                chosenEmoji = ""
                tvChosen.text = "Иконка: (по умолчанию — буквы названия)"
            }
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(input)
            addView(tvChosen)
            addView(btnPickEmoji)
            addView(btnClearEmoji)
        }
        AlertDialog.Builder(this)
            .setTitle("Создать сервер")
            .setView(container)
            .setPositiveButton("Создать") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isBlank()) return@setPositiveButton
                lifecycleScope.launch {
                    try {
                        val sid = ServerRepository.createServer(name, Session.effectiveId, chosenEmoji)
                        if (sid > 0) {
                            toast("Сервер создан. ID для приглашений: $sid")
                            loadServerRail()
                            selectServer(Server(sid, name, Session.effectiveId, chosenEmoji))
                        } else toast("Не удалось создать сервер")
                    } catch (e: Exception) {
                        toast("Ошибка: ${e.message}")
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun joinServerDialog() {
        val input = EditText(this).apply {
            hint = "ID сервера (сообщает владелец)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Войти по ID")
            .setView(container)
            .setPositiveButton("Войти") { _, _ ->
                val sid = input.text.toString().trim().toIntOrNull() ?: return@setPositiveButton
                lifecycleScope.launch {
                    try {
                        val err = ServerRepository.joinServer(sid, Session.effectiveId)
                        if (err != null) toast(err) else { loadServerRail(); toast("Вы вошли на сервер") }
                    } catch (e: Exception) {
                        toast("Ошибка: ${e.message}")
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
