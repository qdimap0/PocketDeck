# Changelog

## v1.1 (not released yet)

PocketDeck (Android):
- Tiles are resized like home-screen widgets: in edit mode drag the corner handle; the tile follows the finger, ticks at every cell and snaps to whole cells. Drag the tile itself to move it.
- Edit mode: long press on a tile or on empty space; tiles wiggle. Tap empty space or "Done" to leave, long press an empty cell to add a tile there, "+ tile" adds one at the first free cell.
- Neighbours make room (they move to the nearest free cells, preferring below/right). If the page has no room, the outline turns red and nothing changes.
- Size limits per tile kind (e.g. lyrics and Claude Code sessions from 2×2, mixer from 2×1); a Smart Stack follows the strictest of its tiles. Content switches layout with the size (e.g. CPU/GPU/RAM show a graph under the value in tall tiles).
- Changes are saved on the PC by themselves shortly after the finger lifts (one request for a quick series of drags). "Undo all" restores the layout as it was when edit mode started.
- The size buttons are gone from the tiles; tile settings keep a size choice as a fallback.

## v1.0.1

PocketDeck (Android):
- Fixed: scanning the pairing QR code crashed the release build (ML Kit classes were removed by R8). Pairing by the 6-digit code worked in v1.0.0 too.
- Tile orientation: volume / mixer, Smart Stack (paging direction) and CPU / GPU / RAM tiles have an "Auto / Horizontal / Vertical" setting instead of separate vertical tiles. Auto follows the tile shape: tall is vertical, wide is horizontal. Old layouts with vertical sliders keep them.
- Fixed: the Claude limits tile ran the reset time into the percentage and cut it off.
- Fixed: the processes tile cut its last row in half; it now shows as many rows as fit and drops the memory column on narrow tiles.
- Fixed: a wide vertical mixer left half of the tile empty; columns are now centred.
- Fixed: the slider thumb stuck out past the end of the track at 100 %.
- Empty states of the Claude Code sessions tile are centred.
- The horizontal mixer shows only whole rows (no half-visible last row); with more apps than fit, those playing right now win.
- No emoji or symbol glyphs in the interface: the "Wake PC" button showed an empty box on some phones. Charging is a vector icon, close buttons use a plain ×.

PocketDeck Agent (Windows):
- "Connect a phone" window: the heading no longer overlaps the next line; the first-run greeting is shown only on the very first run.
- Fixed: Steam games showed a letter instead of a cover with newer Steam clients (new cache layout); the game's exe icon is used when there is no cover.
- Game tiles added while no cover was found (they kept an empty icon) get the cover or exe icon automatically when the agent starts.
- The tray tooltip and battery popup say "charging" in words instead of an emoji.
- The agent's own process is protected from "End process" under its new name.
- The exe reports its real version, so the update check works. v1.0.0 reported 3.0.0 and will not notice updates by itself: download v1.0.1 by hand once.

One repository: the app (`android/`) and the agent (`agent/`) now live and are released together.

## v1.0.0

First public release.

PocketDeck (Android):
- Touch panel for the PC: tiles, pages, profiles, layout editor on the phone, several PCs.
- Metrics (CPU/GPU/RAM, network and ping, processes), device and phone battery, Claude limits.
- Claude Code sessions with Allow/Deny from the phone, notifications from the PC.
- Per-app mixer, push-to-talk, dictation, PowerShell command tiles, Smart Stack.
- Lyrics (lrclib.net) for music on the phone or, with your own Spotify Client ID, on the PC.
- Automatic page rules, battery care warnings, Russian and English.

PocketDeck Agent (Windows):
- Tray battery widget: HyperX Cloud Core Wireless, Attack Shark X8 Ultimate, Bluetooth devices; device modules with auto-detection.
- Metrics (CPU/RAM/GPU, PawnIO CPU temperature), network and ping, top processes, game library.
- Claude Code sessions with Allow/Deny from the phone (hooks), notifications, POST /api/notify.
- USB (adb reverse) and Wi-Fi (private networks, QR pairing), wake the phone on USB, Wake-on-LAN.
- Russian and English, first-run pairing window, update check (notification only).
