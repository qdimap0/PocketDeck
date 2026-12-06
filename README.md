# PocketDeck

[English](README.en.md)

Android-телефон как сенсорная панель для ПК с Windows: плитки, метрики, микшер, сессии Claude Code, уведомления, текст песни. Две части в одном репозитории:

- **PocketDeck** (`android/`) — приложение для телефона;
- **PocketDeck Agent** (`agent/`) — маленький агент в трее Windows, к которому подключается телефон.

![PocketDeck: главная](docs/pocketdeck-home.jpg)
![PocketDeck: звук](docs/pocketdeck-audio.jpg)
![PocketDeck: Claude Code](docs/pocketdeck-claude.jpg)

## Что умеет

- **Плитки и страницы** в профилях, редактор прямо на телефоне: программы и игры с ПК (Steam, Epic, Ubisoft), хоткеи, макросы, медиа, громкость и микшер по приложениям, микрофон, push-to-talk, диктовка (текст печатается в активное окно ПК), скриншот, питание. У плиток звука, Smart Stack и метрик есть ориентация: авто, горизонтально или вертикально.
- **Информация**: CPU / GPU / RAM с графиками, сеть и пинг, топ процессов с «Завершить», заряд Bluetooth-наушников и мышей (и отдельных моделей через USB-донгл), заряд и температура телефона, лимиты Claude, вывод PowerShell-команд с ПК, часы, Smart Stack.
- **Claude Code**: список сессий («работает / ждёт тебя / закончил»), уведомления, Allow/Deny для запросов разрешений с телефона, когда ты отошёл от ПК (опасные команды — двойное подтверждение).
- **Текст песни** с [lrclib.net](https://lrclib.net): для музыки на телефоне (без Spotify) или на ПК (через свой Spotify Client ID).
- **Правила автопереключения страниц**: игра → игровая страница, музыка → страница с лирикой, Claude ждёт → страница сессий, без касаний → ночные часы.
- Несколько ПК, USB-кабель или Wi-Fi, телефон просыпается при подключении USB, Wake-on-LAN, уведомления из любого скрипта (`POST /api/notify`), русский и английский, демо-режим без ПК.

Агент — один процесс, ≈10 МБ памяти и ≈0,1 % CPU при подключённом телефоне.

## Установка

1. **ПК**: скачай `PocketDeck-Agent-vX.Y.Z-windows-x64.zip` со страницы [Releases](../../releases), проверь SHA-256 (файл `.sha256` рядом), распакуй в любую папку и запусти `PocketDeck.exe`.
   - **SmartScreen**: exe не подписан сертификатом, Windows может показать «Windows защитила ваш компьютер» → «Подробнее» → «Выполнить в любом случае». Если сомневаешься — собери сам (см. «Сборка»).
   - Автозапуск включается в меню трея.
2. **Телефон**: скачай `PocketDeck-vX.Y.Z.apk` там же, проверь SHA-256, открой на телефоне и разреши установку.
3. **Сопряжение**: при первом запуске агент сам откроет окно «Подключить телефон» с QR-кодом (потом — трей → «Подключить телефон…»). В PocketDeck нажми «Сканировать QR-код» или введи 6-значный код.
   - **USB-кабель** работает сразу: агент сам делает `adb reverse`. Нужны «Отладка по USB» на телефоне и Android platform-tools на ПК (adb ищется в Android SDK и в PATH).
   - **Wi-Fi**: трей → «Разрешить подключение по Wi-Fi…» (одно окно прав администратора). Сеть в Windows должна быть «Частной».

Посмотреть, как всё выглядит, можно и без ПК: экран сопряжения → «Посмотреть демо».

## Spotify (необязательно)

Нужен для лирики и обложки музыки, которая играет **на ПК**. В режиме разработки Spotify пускает только пользователей, добавленных в приложение, поэтому у каждого свой Client ID:

1. [Spotify Developer Dashboard](https://developer.spotify.com/dashboard) → **Create app** (любое имя).
2. **Redirect URI**: `http://127.0.0.1:8888/callback` (в приложении есть кнопка «Скопировать»).
3. Отметь **Web API**, сохрани; в **Settings → User Management** добавь свой e-mail Spotify.
4. В PocketDeck: ⚙ → Spotify → «Подключить Spotify» → вставь Client ID → «Войти в Spotify».

Для музыки на самом телефоне Spotify не нужен: ⚙ → «Лирика для музыки на телефоне» (доступ к уведомлениям).

## Claude Code на телефоне

1. В трее агента включи «Сессии Claude Code на телефоне» (и при желании «Разрешения Claude с телефона»).
2. Добавь в `%USERPROFILE%\.claude\settings.json` (Claude Code на Windows выполняет хуки через Git Bash, `curl` в нём есть):

```json
"hooks": {
  "SessionStart":      [{"hooks": [{"type": "command", "command": "curl -s -o /dev/null -m 5 --connect-timeout 1 -H \"Content-Type: application/json\" --data-binary @- http://127.0.0.1:47803/api/hook 2>/dev/null || true", "timeout": 10, "async": true}]}],
  "UserPromptSubmit":  [{"hooks": [{"type": "command", "command": "curl -s -o /dev/null -m 5 --connect-timeout 1 -H \"Content-Type: application/json\" --data-binary @- http://127.0.0.1:47803/api/hook 2>/dev/null || true", "timeout": 10, "async": true}]}],
  "Notification":      [{"hooks": [{"type": "command", "command": "curl -s -o /dev/null -m 5 --connect-timeout 1 -H \"Content-Type: application/json\" --data-binary @- http://127.0.0.1:47803/api/hook 2>/dev/null || true", "timeout": 10, "async": true}]}],
  "Stop":              [{"hooks": [{"type": "command", "command": "curl -s -o /dev/null -m 5 --connect-timeout 1 -H \"Content-Type: application/json\" --data-binary @- http://127.0.0.1:47803/api/hook 2>/dev/null || true", "timeout": 10, "async": true}]}],
  "SessionEnd":        [{"hooks": [{"type": "command", "command": "curl -s -o /dev/null -m 5 --connect-timeout 1 -H \"Content-Type: application/json\" --data-binary @- http://127.0.0.1:47803/api/hook 2>/dev/null || true", "timeout": 5, "async": true}]}],
  "PermissionRequest": [{"hooks": [{"type": "command", "command": "curl -s -m 330 --connect-timeout 1 -H \"Content-Type: application/json\" --data-binary @- http://127.0.0.1:47803/api/hook 2>/dev/null || true", "timeout": 330}]}]
}
```

Без запущенного агента `curl` сразу получает отказ соединения и молча выходит (0,2 с) — Claude Code работает как обычно, один `settings.json` можно держать на нескольких ПК. Запрос разрешения уходит на телефон, только если ты отошёл от ПК (нет ввода дольше порога, по умолчанию 2 мин; меняется в трее) или включено «Разрешения на телефон всегда»; иначе Claude Code сразу показывает обычный запрос на ПК. Без Git Bash подойдёт `agent/hooks/desk-hook.ps1` (PowerShell, ≈2 с на событие).

Лимиты Claude агент читает из входа самого Claude Code на этом ПК — у каждого свои.

## Уведомления со скриптов

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:47803/api/notify -ContentType 'application/json' -Body '{"title":"Бэкап","text":"Готово"}'
```

С другой машины (Wi-Fi включён): `POST http://<ip-пк>:47800/api/notify` с заголовком `Authorization: Bearer <токен>` (трей → «Скопировать токен API»).

## Команды PowerShell для плиток

В `layout.json` рядом с `PocketDeck.exe`:

```json
"commands": [
  {"id": "uptime", "title": "Аптайм", "cmd": "$u = (Get-Date) - (Get-CimInstance Win32_OperatingSystem).LastBootUpTime; if ($u.Days) { '{0} д {1} ч' -f $u.Days, $u.Hours } else { '{0} ч {1} мин' -f $u.Hours, $u.Minutes }", "every": 60}
]
```

На телефоне: «+» → «Инфо» → «Команда: Аптайм». Команды задаются только на ПК, телефон выбирает их по ID.

## Устройства

Заряд Bluetooth-наушников и мышей, который знает Windows, показывается для любых моделей. Отдельные USB-донглы (сейчас HyperX Cloud Core Wireless и Attack Shark X8 Ultimate) читаются модулями в `agent/src/sources/`: они сами находят своё устройство, а если его нет — молча пропускаются. Новое устройство — один файл в этой папке и одна строка в списке (`agent/src/sources/mod.rs`).

## Безопасность

- **Wi-Fi только в частной сети.** По умолчанию агент слушает только `127.0.0.1` (USB через `adb reverse`); правило брандмауэра создаётся только для профиля «Частная».
- **Сопряжение** по одноразовому ключу из QR (живёт 5 минут), дальше вход по HMAC-SHA256 — токен по сети не передаётся. Токены хранятся зашифрованными (DPAPI) в `%LOCALAPPDATA%\PocketDeck`, отзыв — в трее.
- Телефон запускает только плитки из раскладки на ПК; новый путь запуска ПК один раз спрашивает «Разрешить?». PowerShell-команды — только на ПК.
- Локальный API (`127.0.0.1:47803`) не виден из сети и отклоняет запросы браузеров.
- Токены и ключи Spotify хранятся только в данных приложения на телефоне.

## Телефон постоянно на зарядке

Включи ограничение заряда (например, HyperOS: Настройки → Батарея → Защита батареи → «Защита аккумулятора»). PocketDeck предупредит, если телефон долго стоит на 100% или греется.

## Структура

```
android/   приложение (Kotlin, Jetpack Compose)
agent/     агент для Windows (Rust)
  src/sources/   модули устройств
  hooks/         запасной хук-скрипт для Claude Code (PowerShell)
docs/      скриншоты
```

## Сборка

- **Приложение**: Android Studio (AGP 9, JDK 17+, SDK 36) → открыть `android/` → `./gradlew assembleDebug`. Release подписывается ключом из `POCKETDECK_KEYSTORE`, `POCKETDECK_STORE_PASSWORD`, `POCKETDECK_KEY_ALIAS`, `POCKETDECK_KEY_PASSWORD`; без них — debug-ключом.
- **Агент**: Rust stable (MSVC) → в `agent/` выполнить `cargo build --release` → `agent/target/release/PocketDeck.exe`.

Тег `v*` собирает оба файла в GitHub Actions и прикладывает их к одному релизу.

## Лицензии

Приложение (`android/`) — MIT, агент (`agent/`) — GPL-3.0-or-later. Они общаются только по сети и лицензии друг на друга не влияют. Подробности — [LICENSE.md](LICENSE.md).
