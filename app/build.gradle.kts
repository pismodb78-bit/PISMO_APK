plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    // См. корневой build.gradle.kts — читает app/google-services.json.
    id("com.google.gms.google-services")
}

android {
    namespace = "com.pismo.messenger"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.pismo.messenger"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        // Нативный шумодав RNNoise (см. cpp/CMakeLists.txt, cpp/rnnoise_jni.c) —
        // собираем только под реальные архитектуры телефонов (armeabi-v7a — старые
        // 32-битные, arm64-v8a — почти все современные Android-телефоны). x86/
        // x86_64 не нужны — это была бы поддержка эмуляторов, а не реальных устройств,
        // и она только раздувала бы APK лишними .so без практической пользы.
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    // ВАЖНО: до этого коммита в проекте не было НИ ОДНОЙ строчки C/C++ —
    // весь код был чистый Kotlin. RNNoise (десктопный аналог: FFI-обёртка
    // над тем же алгоритмом, см. Native/RnnoiseDenoiser.cs в справочнике)
    // — единственная часть, которую разумно не переписывать на Kotlin
    // (нейросеть с уже готовыми C-весами, переписывание на чистую JVM было
    // бы избыточной работой и риском внести числовые ошибки в веса модели).
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
    }
    // MySQL JDBC driver ships duplicate license/meta files
    packaging {
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt"
            )
        }
        // WebRTC падал с UnsatisfiedLinkError: "libjingle_peerconnection_so.so
        // not found" — с новым (сжатым, page-aligned) форматом упаковки нативных
        // библиотек Android иногда не может найти .so из этого конкретного AAR
        // на некоторых устройствах/версиях Android. Legacy-упаковка (некомпрессированные
        // .so, извлекаются при установке в /data/app/.../lib/<abi>/) чинит это.
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // ПРИМЕЧАНИЕ про androidx.emoji2:emoji2-emojipicker (было подключено
    // здесь ранее): официальный виджет Google рисует сетку эмодзи, но сам
    // список эмодзи и шрифт он ДОКАЧИВАЕТ через Google Play Services по
    // сети при первом использовании — на реальном устройстве пользователя
    // это не сработало ("эмодзи не загружаются", пустая сетка). Убрано —
    // см. util/EmojiPicker.kt, там теперь свой список Unicode-эмодзи,
    // который рендерится ШРИФТОМ САМОГО ТЕЛЕФОНА (обычный TextView уже
    // умеет показывать эмодзи без какой-либо докачки), без интернета.

    // Firebase BOM держит совместимые версии всех firebase-* библиотек между
    // собой — достаточно объявить только messaging, остальное (firebase-common
    // и т.п.) подтягивается транзитивно с правильными версиями.
    implementation(platform("com.google.firebase:firebase-bom:33.5.1"))
    implementation("com.google.firebase:firebase-messaging-ktx")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Direct MySQL access (same backend as the Windows/WinForms client).
    // 5.1.x is the last branch that works on Android (no java.sql.* gaps).
    implementation("mysql:mysql-connector-java:5.1.49")

    // WebRTC — используется LiveKit-ом внутри (см. ниже) под собственным
    // префиксом пакета (livekit.org.webrtc), поэтому конфликтов с этой
    // прямой зависимостью нет; она нужна отдельным местам, использующим
    // org.webrtc.* напрямую.
    implementation("io.github.webrtc-sdk:android:114.5735.08")

    // LiveKit — SFU-сервер для звонков, ТОТ ЖЕ, что и десктоп-клиент
    // использует через WebView2 (PISMO_MESSENDGER/PISMO/WebRtcTransport.cs).
    // Без этого Android и Windows-клиенты говорят на разных протоколах
    // звонков (Android ждал raw SDP/ICE через БД, десктоп их больше не
    // пишет) — звонки между платформами не проходили.
    implementation("io.livekit:livekit-android:2.18.2")

    // WebSocket-клиент для мгновенной доставки сообщений/звонков — тот же
    // ws-server (ws-server/server.js), к которому уже подключается десктоп
    // (WebSocketSignalingClient.cs). Версия совпадает с той, что тянет
    // LiveKit транзитивно, чтобы не плодить два разных okhttp в APK.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Media3 ExoPlayer — встроенный видео-плеер с полным контролем воспроизведения
    // (пауза/продолжить/перемотка/прогресс-бар). РАНЬШЕ обычные видео из БД
    // (file_data) открывались через системный Intent.ACTION_VIEW (сторонним
    // приложением) или примитивным TextureView без каких-либо элементов
    // управления — пользователь прямо попросил "плеер в самом низу экрана...
    // чтобы можно было останавливать, прокрутить, продолжить".
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")

    // CameraX — запись видео-кружочков.
    val camerax = "1.3.4"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
}
