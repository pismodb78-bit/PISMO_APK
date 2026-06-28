# PISMO для Android

Android-версия мессенджера **PISMO** на **Kotlin** для Android Studio.

Это порт Windows-клиента (`PISMO_MESSENDGER`, C#/WinForms) на Android.
Приложение работает с **той же базой данных MySQL `bdauth`**, что и
десктоп-клиент, поэтому пользователи, диалоги, группы и сообщения —
общие между Windows и Android.

---

## Что реализовано (полный паритет с десктопом)

| Функция | Где |
|---------|-----|
| Вход / регистрация / смена пароля | `LoginActivity`, `RegisterActivity`, `ChangePasswordActivity` |
| Сохранение логина («запомнить меня») | `Prefs` |
| Список диалогов и групп, бейдж непрочитанных | `MainActivity` |
| Личная и групповая переписка | `ChatActivity` |
| Вложения: фото, аудио, видео, файлы | `ChatActivity` |
| Ответ / редактирование / удаление / пересылка / копирование | контекст по long-press |
| Цитата ответа, пометка «изменено», мягкое удаление | `MessageAdapter` |
| Группы: создание, участники, назначение админа, выход, удаление | `CreateGroupActivity`, `GroupMembersActivity` |
| Блокировка / разблокировка, удаление переписки | long-press по диалогу |
| Admin: «войти за пользователя» (impersonation), список всех пользователей | `MainActivity` |
| Голосовые и видеозвонки (WebRTC), входящие звонки | `CallActivity`, `call/WebRtcClient` |
| Настройки подключения к БД (host/port/uid/pass/db) | `SettingsActivity` |
| Отметка прочтения, автообновление (polling) | — |
| Discord-стиль: тёмная тема, blurple, аватары | весь UI |

Логика и SQL-запросы повторяют десктоп-клиент (`MainForm.cs`,
`MainForm_MessageActions.cs`, `CreateGroupForm.cs`, `GroupMembersForm.cs`,
`IncomingCallForm.cs` и др.).

### Звонки (WebRTC)

Десктоп использует собственный UDP-стек + сигнальный сервер. На Android
звонки реализованы через **WebRTC** (`org.webrtc`), а обмен SDP/ICE идёт
через таблицы `call_sessions` / `call_ice` в той же БД — это Android-аналог
сигнального сервера. STUN: `stun.l.google.com:19302` (для звонков за NAT
добавьте TURN-сервер в `WebRtcClient`).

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

Полная схема — в [`docs/schema.sql`](docs/schema.sql): таблицы `users`,
`messages`, `group_chats`, `group_members`, `group_messages`,
`user_blocks`, `call_sessions`, `call_participants`, `call_ice`.
Выполните этот скрипт на сервере MySQL (база `bdauth`).

Сеть устройства должна иметь доступ к MySQL-серверу (порт `3307`).
Параметры подключения можно менять прямо в приложении
(меню ⋮ → «Настройки подключения») или в `data/Db.kt`.
