package com.pismo.messenger.data

/** Аналог UserSession.cs из Windows-клиента — данные текущего пользователя. */
object Session {
    var userId: Int = 0
    var userName: String = ""
    var role: String = ""   // "admin" | "teacher"

    val isAdmin: Boolean get() = role.equals("admin", ignoreCase = true)

    fun clear() {
        userId = 0
        userName = ""
        role = ""
    }
}
