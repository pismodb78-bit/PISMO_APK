package com.pismo.messenger.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.pismo.messenger.data.Repository
import com.pismo.messenger.data.Session
import com.pismo.messenger.databinding.ActivityCreateGroupBinding
import kotlinx.coroutines.launch

class CreateGroupActivity : AppCompatActivity() {

    private lateinit var b: ActivityCreateGroupBinding
    private var adapter: SelectUserAdapter? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityCreateGroupBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.rvUsers.layoutManager = LinearLayoutManager(this)
        b.tvBack.setOnClickListener { finish() }
        b.btnCreate.setOnClickListener { create() }

        lifecycleScope.launch {
            val users = runCatching { Repository.loadAllUsers(Session.effectiveId) }
                .getOrDefault(emptyList())
            adapter = SelectUserAdapter(users)
            b.rvUsers.adapter = adapter
        }
    }

    private fun create() {
        val name = b.etGroupName.text.toString().trim()
        val members = adapter?.selectedIds() ?: emptyList()
        if (name.isBlank()) { toast("Введите название группы"); return }
        if (members.isEmpty()) { toast("Выберите хотя бы одного участника"); return }

        b.btnCreate.isEnabled = false
        lifecycleScope.launch {
            try {
                Repository.createGroup(name, Session.effectiveId, members)
                toast("Группа создана")
                finish()
            } catch (e: Exception) {
                toast("Ошибка: ${e.message}")
                b.btnCreate.isEnabled = true
            }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
