pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        // LiveKit Android SDK зависит от нескольких пакетов, которые публикуются через JitPack.
        maven(url = "https://jitpack.io")
    }
}

rootProject.name = "PISMO"
include(":app")
