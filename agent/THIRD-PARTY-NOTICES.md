# Third-party notices

PocketDeck Agent is free software under the GNU General Public License v3.0 or later
(`GPL-3.0-or-later`, see `LICENSE`). It also contains or uses the following third-party material.

## Device protocols — studied from these projects, code written in this project

The battery requests for the two HID dongles were studied from the projects below while writing a
first probe script; the agent's code (Rust, `src/sources/`) was written in this project.

- **HyperX Cloud Core Wireless** (0951:173F) — feature report `FF 07 00 FD 04 0C F1 02 01 04 F0 0C`,
  reply `FF 12 …` with millivolts in bytes 11–12, byte 9 = charging state:
  - LennardKittner/HyperHeadset, experimental branch `cloud-core` — **MIT**, Copyright (c) 2023 Lennard Kittner —
    https://github.com/LennardKittner/HyperHeadset/tree/cloud-core
- **Attack Shark / Compx receivers** (3554:F517) — 17-byte report `08`, command `04`, checksum
  `0x55 − sum`, reply byte 6 = percent, byte 7 = charging, bytes 8–9 = millivolts:
  - maxboeer/attackshark-battery-bridge — **MIT**, Copyright (c) 2026 Maximilian Boeer —
    https://github.com/maxboeer/attackshark-battery-bridge
  - cyberphantom52/libatk-rs — **GPL-3.0** — https://github.com/cyberphantom52/libatk-rs
    (the agent is GPL-3.0-or-later, so it is compatible with this source in any case)
  - The millivolt layout (bytes 8–9, big-endian) was checked against the Linux kernel driver
    `drivers/hid/hid-kysona.c` (GPL-2.0-or-later).

HeadsetControl (https://github.com/Sapd/HeadsetControl) was only checked: it does not support this
headset, nothing from it is used.

HyperX is a trademark of HP Inc.; Attack Shark is a trademark of its owner. This project is not
affiliated with them.

## PawnIO.Modules 0.2.11 — LGPL-2.1-or-later

`res/AMDFamily17.bin` and `res/IntelMSR.bin` are the unmodified signed module builds from
PawnIO.Modules release 0.2.11, Copyright (C) 2025 namazso, licensed under the GNU Lesser General
Public License 2.1 or later (compatible with GPL-3.0-or-later). They are embedded in the exe as data
and handed to the PawnIO driver, which the user installs separately (the agent never installs or
ships the driver).

- Release: https://github.com/namazso/PawnIO.Modules/releases/tag/0.2.11
  (SHA-256 AMDFamily17.bin `dae74615761b78bdf064dfb3e136252ddcc6fc727d88f14738d0e5800d427a91`,
  IntelMSR.bin `d6ed85d65ab17a22f813ef98207d6d537155ee2ded5976a21cb48413c9b92e5f`, identical to the release zip)
- Complete corresponding source and the license text: `third_party/pawnio-modules/`
  (also https://github.com/namazso/PawnIO.Modules/tree/0.2.11)

PawnIO itself (https://pawnio.eu, GPL-2.0-or-later with an exception for programs that talk to it
only through its device IOCTL interface) is not included.

## Rust crates

Compiled in under licenses compatible with GPL-3.0 (MIT, Apache-2.0, BSD, Zlib, Unicode-3.0):
see `third_party/RUST-CRATES.md` for the full list with versions.
