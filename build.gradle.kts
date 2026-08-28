plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
    // Push-уведомления (FCM) — раньше на Android не было ни одного way
    // разбудить приложение, если процесс полностью убит системой (см.
    // ANDROID_AUDIT.md, раздел 5 "WS + FCM для пушей в фоне"): WS-релей
    // работал только пока Activity на переднем плане. Плагин парсит
    // app/google-services.json (публичная, безопасная для APK конфигурация
    // Firebase-проекта pismo-p1sm0) и генерирует нужные ресурсы/классы.
    id("com.google.gms.google-services") version "4.4.2" apply false
}

