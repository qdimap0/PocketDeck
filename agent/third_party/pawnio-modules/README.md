# PawnIO.Modules 0.2.11 (third-party, LGPL-2.1-or-later)

`res/AMDFamily17.bin` and `res/IntelMSR.bin` in this repository are the signed module builds from
the PawnIO.Modules release 0.2.11 by namazso: https://github.com/namazso/PawnIO.Modules/releases/tag/0.2.11

This folder holds their complete corresponding source from tag 0.2.11
(https://github.com/namazso/PawnIO.Modules/tree/0.2.11): `AMDFamily17.p`, `IntelMSR.p` and the
`include/` files they use, unmodified, plus the license (`COPYING`, GNU LGPL 2.1).

The agent only passes these blobs to the PawnIO driver (which the user installs separately); you can
replace them with your own build of the same modules. The modules are a separate LGPL-2.1-or-later work shipped alongside the
GPL-3.0-or-later agent.
