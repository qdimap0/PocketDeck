# PocketDeck

[Русский](README.md)

An Android phone as a touch panel for your Windows PC: tiles, metrics, mixer, Claude Code sessions, notifications, song lyrics. Two parts in one repository:

- **PocketDeck** (`android/`) — the phone app;
- **PocketDeck Agent** (`agent/`) — a small Windows tray agent the phone connects to.

![PocketDeck: home](docs/pocketdeck-home.jpg)
![PocketDeck: audio](docs/pocketdeck-audio.jpg)
![PocketDeck: Claude Code](docs/pocketdeck-claude.jpg)

## Features

- **Tiles and pages** in profiles, edited right on the phone: PC apps and games (Steam, Epic, Ubisoft), hotkeys, macros, media keys, volume and per-app mixer, mic, push-to-talk, dictation (text is typed into the active PC window), screenshot, power. Audio, Smart Stack and metric tiles have an orientation: auto, horizontal or vertical.
- **Info**: CPU / GPU / RAM with graphs, network and ping, top processes with "End", battery of Bluetooth headsets and mice (and some models through their USB dongle), phone battery and temperature, Claude limits, PowerShell output from the PC, clock, Smart Stack.
- **Claude Code**: session list ("working / waiting for you / done"), notifications, Allow/Deny for permission prompts from the phone while you are away from the PC (dangerous commands need a second tap).
- **Song lyrics** from [lrclib.net](https://lrclib.net): for music on the phone (no Spotify needed) or on the PC (with your own Spotify Client ID).
- **Automatic page rules**: game → games page, music → lyrics page, Claude waiting → sessions page, no touches → night clock.
- Several PCs, USB cable or Wi-Fi, the phone wakes up when plugged in, Wake-on-LAN, notifications from any script (`POST /api/notify`), Russian and English, demo mode without a PC.

The agent is one process, ≈10 MB of memory and ≈0.1 % CPU with the phone connected.

## Install

1. **PC**: download `PocketDeck-Agent-vX.Y.Z-windows-x64.zip` from [Releases](../../releases), check its SHA-256 (the `.sha256` file next to it), unzip anywhere and run `PocketDeck.exe`.
   - **SmartScreen**: the exe is not code-signed, so Windows may say "Windows protected your PC" → "More info" → "Run anyway". If in doubt, build it yourself (see "Build").
   - Autostart is in the tray menu.
2. **Phone**: download `PocketDeck-vX.Y.Z.apk` from the same page, check its SHA-256, open it on the phone and allow the install.
3. **Pairing**: on first start the agent opens the "Connect a phone" window with a QR code (later: tray → "Connect a phone…"). In PocketDeck tap "Scan QR code" or type the 6-digit code.
   - **USB cable** works right away: the agent sets up `adb reverse`. It needs USB debugging on the phone and Android platform-tools on the PC (adb is looked up in the Android SDK and on PATH).
   - **Wi-Fi**: tray → "Allow Wi-Fi connection…" (one admin prompt). The network must be "Private" in Windows.

You can see how it looks without a PC too: pairing screen → "Try the demo".

## Spotify (optional)

Needed for lyrics and cover art of music playing **on the PC**. In development mode Spotify only lets in users added to the app, so everyone needs their own Client ID:

1. [Spotify Developer Dashboard](https://developer.spotify.com/dashboard) → **Create app** (any name).
2. **Redirect URI**: `http://127.0.0.1:8888/callback` (the app has a "Copy" button).
3. Tick **Web API** and save; in **Settings → User Management** add your Spotify e-mail.
4. In PocketDeck: ⚙ → Spotify → "Connect Spotify" → paste the Client ID → "Log in to Spotify".

Music on the phone itself needs no Spotify: ⚙ → "Lyrics for music on the phone" (notification access).

## Claude Code on the phone

1. In the agent's tray menu enable "Claude Code sessions on the phone" (and optionally "Claude permissions from the phone").
2. Add to `%USERPROFILE%\.claude\settings.json` (Claude Code on Windows runs hooks through Git Bash, which has `curl`):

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

Without a running agent `curl` gets connection refused and exits silently (0.2 s), so Claude Code works as usual and one `settings.json` can be shared between PCs. Permission prompts go to the phone only when you are away from the PC (no input for longer than a threshold, 2 min by default, set in the tray) or when "Permissions to the phone always" is on; otherwise Claude Code shows its usual prompt on the PC right away. Without Git Bash, `agent/hooks/desk-hook.ps1` works too (PowerShell, ≈2 s per event).

The agent reads Claude limits from Claude Code's own login on that PC — everyone sees their own.

## Notifications from scripts

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:47803/api/notify -ContentType 'application/json' -Body '{"title":"Backup","text":"Done"}'
```

From another machine (Wi-Fi enabled): `POST http://<pc-ip>:47800/api/notify` with `Authorization: Bearer <token>` (tray → "Copy API token").

## PowerShell command tiles

In `layout.json` next to `PocketDeck.exe`:

```json
"commands": [
  {"id": "uptime", "title": "Uptime", "cmd": "$u = (Get-Date) - (Get-CimInstance Win32_OperatingSystem).LastBootUpTime; if ($u.Days) { '{0} d {1} h' -f $u.Days, $u.Hours } else { '{0} h {1} min' -f $u.Hours, $u.Minutes }", "every": 60}
]
```

On the phone: "+" → "Info" → "Command: Uptime". Commands are defined on the PC only; the phone picks them by id.

## Devices

Battery levels Windows knows for Bluetooth headsets and mice are shown for any model. Some USB dongles (currently HyperX Cloud Core Wireless and Attack Shark X8 Ultimate) are read by modules in `agent/src/sources/`: each finds its own device and is silently skipped if it is not there. A new device is one file in that folder and one line in the list (`agent/src/sources/mod.rs`).

## Security

- **Wi-Fi on private networks only.** By default the agent listens on `127.0.0.1` only (USB via `adb reverse`); the firewall rule is created for the Private profile only.
- **Pairing** uses a one-time key from the QR code (valid for 5 minutes), then HMAC-SHA256 login — the token never goes over the network. Tokens are stored DPAPI-encrypted in `%LOCALAPPDATA%\PocketDeck`; phones can be revoked from the tray.
- The phone can run only tiles saved in the layout on the PC; a new launch target asks "Allow?" on the PC once. PowerShell commands are PC-only.
- The local API (`127.0.0.1:47803`) is not reachable from the network and rejects browser requests.
- Tokens and Spotify keys stay in the app's private data on the phone.

## Phone always on the charger

Turn on charge limiting (e.g. HyperOS: Settings → Battery → Battery protection). PocketDeck warns when the phone sits at 100 % for long or gets hot.

## Layout of the repository

```
android/   the app (Kotlin, Jetpack Compose)
agent/     the Windows agent (Rust)
  src/sources/   device modules
  hooks/         fallback Claude Code hook script (PowerShell)
docs/      screenshots
```

## Build

- **App**: Android Studio (AGP 9, JDK 17+, SDK 36) → open `android/` → `./gradlew assembleDebug`. Release builds are signed with `POCKETDECK_KEYSTORE`, `POCKETDECK_STORE_PASSWORD`, `POCKETDECK_KEY_ALIAS`, `POCKETDECK_KEY_PASSWORD`; without them, with the debug key.
- **Agent**: stable Rust (MSVC) → in `agent/` run `cargo build --release` → `agent/target/release/PocketDeck.exe`.

A `v*` tag builds both in GitHub Actions and attaches them to one release.

## Licenses

The app (`android/`) is MIT, the agent (`agent/`) is GPL-3.0-or-later. They only talk over the network, so their licenses do not affect each other. Details: [LICENSE.md](LICENSE.md).
