package com.pismo.messenger.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pismo.messenger.data.FriendCandidate
import com.pismo.messenger.data.FriendStatus
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityPeopleSearchBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Найти друзей" — экран поиска пользователей + отправка/приём заявок в
 * друзья (таблица friends: status 0=заявка/1=принято, уже используется
 * десктоп-клиентом — см. PISMO_MESSENDGER/PISMO/FriendsRepository.cs).
 *
 * РАНЬШЕ Android сразу показывал ВСЕХ пользователей БД как готовые личные
 * чаты — по просьбе пользователя ("нужно найти и кинуть заявку, а не сразу
 * показывать все чаты") личные чаты (MainActivity) теперь показывают ТОЛЬКО
 * подтверждённых друзей, а находить новых людей и отправлять/принимать
 * заявки нужно здесь.
 */
class PeopleSearchActivity : AppCompatActivity() {

    private lateinit var b: ActivityPeopleSearchBinding
    private lateinit var adapter: FriendCandidateAdapter
    private var searchJob: Job? = null
    private var showingRequests = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPeopleSearchBinding.inflate(layoutInflater)
        setContentView(b.root)

        adapter = FriendCandidateAdapter(
            onAdd = ::sendRequest,
            onAccept = ::acceptRequest,
            onReject = ::rejectRequest
        )
        b.rvPeople.layoutManager = LinearLayoutManager(this)
        b.rvPeople.adapter = adapter

        b.tvBack.setOnClickListener { finish() }
        b.tabSearch.setOnClickListener { switchTab(requests = false) }
        b.tabRequests.setOnClickListener { switchTab(requests = true) }

        b.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                // Дебаунс — не долбим БД на каждое нажатие клавиши.
                searchJob?.cancel()
                searchJob = lifecycleScope.launch { delay(300); loadSearch() }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        switchTab(requests = false)
    }

    private fun switchTab(requests: Boolean) {
        showingRequests = requests
        b.etSearch.visibility = if (requests) View.GONE else View.VISIBLE
        b.tabSearch.alpha = if (requests) 0.6f else 1f
        b.tabRequests.alpha = if (requests) 1f else 0.6f
        if (requests) loadRequests() else loadSearch()
    }

    private fun loadSearch() {
        val query = b.etSearch.text.toString().trim()
        lifecycleScope.launch {
            val list = runCatching { Repository.searchPeople(Session.effectiveId, query) }
                .getOrDefault(emptyList())
            adapter.submit(list)
            b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun loadRequests() {
        lifecycleScope.launch {
            val users = runCatching { Repository.incomingFriendRequests(Session.effectiveId) }
                .getOrDefault(emptyList())
            val list = users.map { FriendCandidate(it, FriendStatus.INCOMING) }
            adapter.submit(list)
            b.tvEmpty.text = "Нет входящих заявок"
            b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun sendRequest(c: FriendCandidate) {
        lifecycleScope.launch {
            runCatching { Repository.sendFriendRequest(Session.effectiveId, c.user.id) }
                .onSuccess { toast("Заявка отправлена: ${c.user.displayName}"); loadSearch() }
                .onFailure { toast("Ошибка: ${it.message}") }
        }
    }

    private fun acceptRequest(c: FriendCandidate) {
        lifecycleScope.launch {
            runCatching { Repository.acceptFriendRequest(Session.effectiveId, c.user.id) }
                .onSuccess {
                    toast("Теперь вы друзья с ${c.user.displayName}")
                    if (showingRequests) loadRequests() else loadSearch()
                }
                .onFailure { toast("Ошибка: ${it.message}") }
        }
    }

    private fun rejectRequest(c: FriendCandidate) {
        lifecycleScope.launch {
            runCatching { Repository.removeFriendship(Session.effectiveId, c.user.id) }
                .onSuccess { if (showingRequests) loadRequests() else loadSearch() }
                .onFailure { toast("Ошибка: ${it.message}") }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
