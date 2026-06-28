# PISMO для Android

Android-версия мессенджера **PISMO** на **Kotlin** для Android Studio.

Это порт Windows-клиента (`PISMO_MESSENDGER`, C#/WinForms) на Android.
Приложение работает с **той же базой данных MySQL `bdauth`**, что и
десктоп-клиент, поэтому пользователи, диалоги, группы и сообщения —
общие между Windows и Android.

---

## Что реализовано

| Функция | Экран |
|---------|-------|
| Вход по логину/паролю | `LoginActivity` |
| Регистрация (роль `teacher`) | `RegisterActivity` |
| Список диалогов и групп | `MainActivity` |
| Личная переписка (текст + фото) | `ChatActivity` |
| Групповые чаты (текст + фото) | `ChatActivity` |
| Отметка прочтения, бейдж непрочитанных | — |
| Автообновление сообщений (polling 2 сек) | — |
| Discord-стиль: тёмная тема, blurple, аватары | весь UI |

Логика и SQL-запросы повторяют десктоп-клиент
(`LoginForm.cs`, `RegisterForm.cs`, `MainForm.cs`).

---

## Архитектура

Десктоп-клиент подключается к MySQL **напрямую** (см. `ip.txt`:
`server=85.174.248.59;port=3307;uid=user1;password=scent01;database=bdauth`).
Android-приложение делает то же самое через **JDBC**
(`mysql-connector-java`), чтобы остаться полностью совместимым с
существующим бэкендом без переписывания серверной части.

```
ui/        LoginActivity, RegisterActivity, MainActivity, ChatActivity
           + адаптеры RecyclerView, утилита аватаров
data/      Db (JDBC-соединение), Repository (все SQL), модели, Session
```

Все запросы выполняются на `Dispatchers.IO` через корутины — UI-поток
не блокируется.

> ⚠️ Прямое подключение к MySQL с устройства — то же решение, что и в
> десктоп-клиенте. Для продакшена правильнее вынести доступ к БД за
> REST/WebSocket API, но здесь сознательно сохранена совместимость
> «один-в-один» с Windows-версией.

### Настройка адреса БД

Параметры подключения заданы в
[`app/src/main/java/com/pismo/messenger/data/Db.kt`](app/src/main/java/com/pismo/messenger/data/Db.kt)
и совпадают с `ip.txt` десктопа. Поменять host/port/credentials можно там же.

---

## Сборка

Требуется **Android Studio** (Giraffe+) или Android SDK с:
- Android Gradle Plugin 8.5, Kotlin 1.9
- compileSdk 34, minSdk 24
- JDK 17

```bash
# из Android Studio: Open → выбрать папку проекта → Run ▶
# или из консоли (нужен установленный Android SDK + local.properties):
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Создайте `local.properties` с путём к SDK (Android Studio делает это сам):

```
sdk.dir=/path/to/Android/Sdk
```

---

## Требования к БД

Таблицы те же, что у десктоп-клиента (`bdauth`):
`users`, `messages`, `group_chats`, `group_members`, `group_messages`.
SQL-миграции лежат в репозитории `PISMO_MESSENDGER`
(`pismo_messenger_migration.sql`).

Сеть устройства должна иметь доступ к MySQL-серверу (порт `3307`).

---

## Дальнейшее развитие

В десктоп-клиенте есть звонки (WebRTC), видео-кружки, демонстрация
экрана, редактирование/удаление/пересылка сообщений. В этой версии
реализовано ядро мессенджера; перечисленное — следующий этап.
