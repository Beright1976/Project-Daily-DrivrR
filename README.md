# Project Daily DrivrR — Modular Smartwatch Launcher, PixArt Coprocessor Stack & R1-Style AI Agent Platform

**Standalone, modular bolt-on package for the LOKMAT APPLLP 5 MAX (`C17S`, Android 10 / API 29) and LOKMAT APPLLP 9 MAX (Android 15 / API 35).**

Designed to run cleanly on **either**:
- **Clean AOSP Only (Daily Driver Mode):** ClockSkin watchface launcher, quick shade/notifications, app drawer, PixArt PAR2802QN health/sensor daemon, and direct BYO-API AI assistant — zero root or chroot required.
- **Clean AOSP + Project Black Boxx (Full Security Research + AI Mode):** Adds KernelSU-Next (`u:r:ksu:s0`) root tool execution, Kali ARM64 chroot tool & CLI-agent hosting (`claude`, `codex`, `gemini` inside `/data/local/nhsystem/kalifs`), and secondary BLE radio control.

---

## Repository Layout

```text
Project-Daily-DrivrR/
├── configs/
│   └── daily_driver.fragment                         # Minimal kernel Kconfig fragment (C17S_COPROC_PWR, I2C_CHARDEV, HCIUART_H4)
├── patches/
│   └── 0001-c17s-coproc-userspace-power-control.patch # Clean 3.3V ldo_vmch + I2C4/UART1 pinctrl userspace bridge (no wiite_* bloat)
├── prebuilt/
│   ├── apk/DailyDrivrR-Launcher.apk                  # Signed dual-device Home Launcher APK (API 29..35)
│   ├── bin/c17s_coproc_cli                           # ARM64 PixArt PAR2802QN probe, sensor, BLE & UART1 CLI
│   ├── bin/c17s_coprocd                              # ARM64 zero-polling epoll() PixArt daemon (127.0.0.1:7172)
│   └── rootdir/ueventd.daily_driver.rc               # Permissions for /dev/i2c-4, /dev/ttyS1, /dev/gpiochip0
├── c17s_coprocd/                                     # Clean C11 source + NDK Makefile for PAR2802QN protocol & daemon
├── dd_agentd/                                        # R1-inspired local HTTP+WebSocket AI gateway (127.0.0.1:7171)
├── launcher/                                         # Zero-bloat offline-buildable Android launcher source + build.sh
├── scripts/
│   └── deploy_daily_drivrr.sh                        # Live ADB deployment & service verification script
└── SHA256SUMS                                        # Cryptographic integrity manifest
```

---

## Launcher UX Map (`480×640` — Lokmat 5 Max & Lokmat 9 Max)

- **Center (Home):** Standard **ClockSkin (`clock_skin.xml`)** renderer + built-in **Daily DrivrR Tactical** and **R1 Signal Minimal** watchfaces.
  - Drop any standard Full-Android / WatchFace Designer ClockSkin folder or `.zip` into `/sdcard/clockskin/`.
  - Long-press the watchface to switch skins.
  - `<arraytype>100</arraytype>` ODM tap hotspots automatically remap to clean AOSP / Daily DrivrR targets.
- **Swipe Up:** **Notifications + Quick Shade + Quick Tiles** — includes a software **Volume Slider** (essential on C17S without a hardware Volume-Down button), Wi-Fi/BT/Torch/HR PPG/Tilt-to-Wake/AI-Tier tiles, and live notification cards with one-tap **ASK AI**.
- **Swipe Right:** **App Drawer** — 3-column `480×640` grid with instant **ALL / DAILY / BLACK BOXX** filter tabs and live search.
- **Swipe Left:** **Rabbit R1-Inspired AI Agent Interface** — tactile Signal-Orange Push-to-Talk voice trigger, one-tap Camera Vision capture, provider switcher (**NVIDIA NIM Free**, **ChatGPT**, **Gemini**, **Claude API**, **Local LLM**, **Claude Code CLI**, **Codex CLI**, **Gemini CLI**), and in-watch API Key & KSU Policy Tier settings (`read_only`, `daily_driver`, `confirm_root`, `ksu_unrestricted`).

---

## Kernel Power-Control Integration (For Live PixArt PAR2802QN Access)

The clean reference kernel (`android_kernel_lokmat_mt6765`) already exposes `/dev/i2c-4`, `/dev/ttyS1`, and `/dev/gpiochip0`. To give `c17s_coprocd` safe, on-demand `3.3 V` power control over `MT6357 ldo_vmch` (without altering PMIC bounds or adding proprietary `wiite_*` drivers):

1. Apply `patches/0001-c17s-coproc-userspace-power-control.patch` to your working kernel branch (standalone on `c17s-aosp10` OR right after Project Black Boxx patches).
2. Merge `configs/daily_driver.fragment` alongside your defconfig (and Black Boxx fragments if combining).
3. Rebuild `Image.gz-dtb`, `dtb.img`, `dtbo.img`, and ABI-matched signed `.ko` modules using the exact workflow documented in `Project-Black-Boxx/README.md`.
4. After flashing the updated images, verify live PixArt hardware handshake with:
   ```bash
   adb shell 'su 0 /data/local/tmp/daily_drivrr/c17s_coproc_cli probe'
   ```
   Expected result: `chip_id: "0x70"`, live `fw_version`, `ble_mac`, `steps`, and `accel_xyz`.

---

## Rebuilding Userspace From Source

```bash
# 1. Native PixArt PAR2802QN CLI & Daemon (ARM64 Android API 29+)
make -C c17s_coprocd host-test arm64

# 2. Verify dd_agentd AI Gateway & Policy Engine
python3 dd_agentd/test_agentd.py

# 3. Build & Sign Dual-Device Launcher APK
./launcher/build.sh

# 4. Deploy to Live Device over ADB
./scripts/deploy_daily_drivrr.sh
```
