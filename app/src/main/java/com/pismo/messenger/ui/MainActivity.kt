package com.pismo.messenger.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var adapter: ConversationAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.tvTitle.text = Session.userName.ifBlank { "Личные сообщения" }

        adapter = ConversationAdapter { c -> openChat(c) }
        b.rvConversations.layoutManager = LinearLayoutManager(this)
        b.rvConversations.adapter = adapter

        b.tvLogout.setOnClickListener {
            Session.clear()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        loadData()
    }

    private fun loadData() {
        b.progress.visibility = View.VISIBLE
        b.tvEmpty.visibility = View.GONE
        lifecycleScope.launch {
            try {
                val list = Repository.loadConversations(Session.userId, Session.isAdmin)
                adapter.submit(list)
                b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity,
                    "Ошибка загрузки: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                b.progress.visibility = View.GONE
            }
        }
    }

    private fun openChat(c: com.pismo.messenger.data.Conversation) {
        val i = Intent(this, ChatActivity::class.java).apply {
            putExtra(ChatActivity.EXTRA_ID, c.id)
            putExtra(ChatActivity.EXTRA_TITLE, c.title)
            putExtra(ChatActivity.EXTRA_IS_GROUP, c.isGroup)
        }
        startActivity(i)
    }
}
