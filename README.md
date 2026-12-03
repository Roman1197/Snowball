# ❄ Снежки — Kotlin Multiplatform (Android + iOS)

Онлайн-игра один на один. У каждого игрока 3 человечка.
Зажми своего человечка, оттяни палец назад (как рогатку) и отпусти:
снежок летит в противоположную сторону. Чем сильнее оттянул, тем дальше
летит и больнее бьёт. Попадание в голову даёт двойной урон.
Игроки ходят по очереди. За ход можно один раз передвинуть одного
человечка по своей половине поля (кнопка «🏃 Двигать», до 260 единиц),
а потом обязательно бросить снежок («❄ Бросать»).
Проиграл тот, у кого выбыли все человечки.

| | |
|---|---|
| Урон в тело | 12–40 (зависит от силы) |
| Урон в голову | 24–80 |
| Жизни | 100 у каждого человечка |
| Сугробы | 2 в центре поля, снежок в них застревает |

## Как устроен код

```
composeApp/src/commonMain/kotlin/com/snowballs/
  game/GameLogic.kt     — правила, физика броска, попадания (общий код)
  game/Ai.kt            — компьютерный противник (3 уровня сложности)
  net/GameSession.kt    — интерфейс сессии + игра против компьютера
  net/FirebaseLobby.kt  — онлайн через Firebase Realtime Database
  ui/App.kt             — меню
  ui/GameScreen.kt      — поле, рисование, жесты, анимация
androidMain/            — MainActivity
iosMain/                — MainViewController для iOS
iosApp/iosApp/          — Swift-обёртка для Xcode
```

Онлайн-логика: в Firebase пишется только список событий
(`move` — кто и куда встал, `throw` — кто бросил, направление, сила). Оба телефона проигрывают этот список
одной и той же детерминированной функцией `replay()`, поэтому
жизни и победитель у обоих получаются одинаковыми. Отдельный сервер не нужен.

## Настройка Firebase (один раз)

1. https://console.firebase.google.com → **Add project**.
2. **Build → Realtime Database → Create database** (любой регион).
   Во вкладке **Rules** вставь содержимое `database.rules.json`.
3. **Add app → Android**, package name `com.snowballs`.
   Скачай `google-services.json` и положи в `composeApp/`.
4. **Add app → iOS**, bundle id `com.snowballs`.
   Скачай `GoogleService-Info.plist` и положи в `iosApp/iosApp/`.

## APK для теста (GitHub Actions)

Каждый push в `main` собирает APK. Скачать его можно двумя способами:
- **Releases → «Снежки — последняя сборка» → `snowballs.apk`**. Этот вариант удобен с телефона.
- **Actions → последний запуск → Artifacts → `snowballs-apk`**.

Пока Firebase не добавлен, работает игра против компьютера.
Чтобы включить онлайн в сборке из CI, добавь секрет репозитория
`GOOGLE_SERVICES_JSON` с содержимым `google-services.json`.

## Запуск на Android

Открой папку в Android Studio (с плагином Kotlin Multiplatform),
дождись Gradle Sync и запусти конфигурацию `composeApp`.
Или в терминале: `./gradlew :composeApp:installDebug`.

## Запуск на iOS (нужен Mac с Xcode)

Проще всего создать Xcode-проект мастером:

1. На https://kmp.jetbrains.com создай проект с id `com.snowballs`,
   выбери Android + iOS и **Share UI** (Compose Multiplatform).
2. Возьми оттуда папку `iosApp/` (с `iosApp.xcodeproj`) и положи
   вместо этой. Затем замени `iOSApp.swift` и `ContentView.swift` на файлы из этого архива.
3. В Xcode: **File → Add Package Dependencies** →
   `https://github.com/firebase/firebase-ios-sdk` → добавь
   **FirebaseCore** и **FirebaseDatabase**.
4. Добавь `GoogleService-Info.plist` в таргет iosApp и запускай.

## Как играть онлайн

Игрок 1 нажимает «Создать онлайн-игру» и видит код из 4 символов.
Игрок 2 вводит этот код и нажимает «Войти». Создатель комнаты играет
красными и ходит первым. Каждый видит свою команду внизу экрана.

Игра против компьютера работает без интернета и без Firebase. Есть три уровня
сложности: на лёгком компьютер часто промахивается, на сложном почти всегда
целится в голову и прячется от ваших бросков.

## Если Gradle ругается на версии

Все версии лежат в `gradle/libs.versions.toml`. Если Android Studio
предлагает обновить Kotlin, AGP или Compose Multiplatform, соглашайся.
Firebase Kotlin SDK: `dev.gitlive:firebase-*`.

## Что можно добавить

- Ветер, который сносит снежок
- Firebase Auth (анонимный вход) и строгие правила базы
- Реванш без выхода в меню, звуки, анимацию падения
