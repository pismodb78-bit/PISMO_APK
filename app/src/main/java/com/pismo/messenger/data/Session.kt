package com.pismo.messenger.data

/** Аналог UserSession.cs — данные текущего пользователя + impersonation (admin). */
object Session {
    var userId: Int = 0
    var userName: String = ""
    var userLogin: String = ""
    var role: String = ""   // "admin" | "teacher"

    // Режим «войти за пользователя» (только admin)
    var impersonatedId: Int = 0
    var impersonatedName: String = ""

    val isAdmin: Boolean get() = role.equals("admin", ignoreCase = true)
    val isImpersonating: Boolean get() = impersonatedId > 0

    /** Эффективный ID с учётом impersonation. */
    val effectiveId: Int get() = if (isImpersonating) impersonatedId else userId
    val effectiveName: String get() = if (isImpersonating) impersonatedName else userName

    fun impersonate(id: Int, name: String) {
        impersonatedId = id
        impersonatedName = name
    }

    fun stopImpersonating() {
        impersonatedId = 0
        impersonatedName = ""
    }

    fun clear() {
        userId = 0
        userName = ""
        userLogin = ""
        role = ""
        stopImpersonating()
    }
}
