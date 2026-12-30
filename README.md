# Project Daily DrivrR — Modular Smartwatch Launcher, PixArt PAR2802QN Stack & Built-In Full-Access AI Platform

**Standalone, modular bolt-on package for the LOKMAT APPLLP 5 MAX (`C17S`, Clean AOSP 10 / API 29) and LOKMAT APPLLP 9 MAX (Android 15 / API 35).**

Hardware-verified live on physical **LOKMAT APPLLP 5 MAX (`C17S`, MT6762V/WB / MT6765)** silicon — **zero proprietary `wiite_*` drivers in the kernel**:
- **PixArt PAR2802QN Coprocessor (`I2C4 @ 0x60`, `chip_id=0x70`, `FW=48059`, `ble_mac=CA:77:8A:C0:16:00`):** Live **VC30F** Heart Rate PPG, Blood Oxygen SpO2, optical wear detection (`wear_status=4`), **STK8321** continuous step counter, accelerometer, and Raise/Tilt-to-Wake IRQs — driven 100% from pure userspace (`c17s_coprocd`).
- **Built-In Full-Access Launcher AI (Zero Chroot Required):** Runs natively inside `DailyDrivrR-Launcher.apk` — supports **Google Gemini** (Free API Key `AIza...` OR Google OAuth `ya29...` auto-detected), **NVIDIA NIM Free Tier** (`qwen/qwen4-35b-a3b`), **ChatGPT/OpenAI**, **Claude API**, and **Local LLM**, with live multi-step agentic tool execution (`coproc_status`, `coproc_sensor`, `android_system_info`, `launch_app`, `device_control`, and KernelSU `ksu_shell`) under 4 owner-controlled policy tiers (`read_only`, `daily_driver`, `confirm_root` with interactive Approve/Deny modal, and `ksu_unrestricted`).

Designed to run cleanly in **either** deployment mode:
- **Clean AOSP Only (Daily Driver Mode):** ClockSkin watchface launcher, quick shade/notifications, app drawer, PixArt PAR2802QN health/sensor daemon, and built-in BYO-API AI assistant — zero root or Kali chroot required.
- **Clean AOSP + Project Black Boxx (Full Security Research + AI Mode):** Layers seamlessly onto KernelSU-Next (`v3.4.2-c17s-uapi6`) + Kali NetHunter so the built-in Launcher AI has owner-authorized full root access across the device while keeping the clean base kernel untouched.

---

## Repository Layout

```text
Project-Daily-DrivrR/
├── configs/
│   └── daily_driver.fragment                         # Minimal kernel Kconfig fragment (C17S_COPROC_PWR, I2C_CHARDEV, GPIOLIB, HCIUART_H4)
├── patches/
│   └── 0001-c17s-coproc-userspace-power-control.patch # Clean 3.3V ldo_vmch + I2C4/UART1 pinctrl userspace bridge (DTBO fragment@100)
├── prebuilt/
│   ├── apk/DailyDrivrR-Launcher.apk                  # Signed dual-device Home Launcher + Built-In AI APK (API 29..35)
│   ├── bin/c17s_coproc_cli                           # ARM64 PixArt PAR2802QN probe, bus scan, sensor, BLE & UART1 CLI
│   ├── bin/c17s_coprocd                              # ARM64 zero-polling epoll() PixArt daemon (127.0.0.1:7172)
│   ├── kernel/                                       # Combined Black Boxx + Daily DrivrR verified kernel, DTBO & signed .ko bundle
│   └── rootdir/ueventd.daily_driver.rc               # Permissions for /dev/i2c-4, /dev/ttyS1, /dev/gpiochip0
├── c17s_coprocd/                                     # Clean C11 source + NDK Makefile for PAR2802QN protocol & daemon
├── dd_agentd/                                        # Optional standalone Python HTTP gateway + unit tests (not required for Launcher AI)
├── docs/
│   └── GOLD_STANDARD_CLOSURE_CHECKLIST.md            # Unified audit ledger & outside-in production hardening roadmap
├── launcher/                                         # Zero-bloat offline-buildable Android launcher + native AI agent + build.sh
├── scripts/
│   ├── build_kernel_bundle.sh                        # Reproducible combined kernel + DTBO + signed .ko builder (locks persistent key)
│   ├── stage_prebuilt_into_aosp10.sh                 # Stages kernel bundle & merges ueventd rules into android_device_lokmat_c17s
│   ├── deploy_daily_drivrr.sh                        # Live ADB deployment into 0700 /data/adb/daily_drivrr/ + KSU allowlist
│   ├── configure_ai_keys.sh                          # Pushes Gemini/NVIDIA/OpenAI/Claude credentials into 0600 Launcher storage
│   └── start_services.sh                             # Boot-persistent /data/adb/service.d/99_daily_drivrr.sh starter for c17s_coprocd
└── SHA256SUMS                                        # Cryptographic integrity manifest
```

---

## Launcher UX Map (`480×640` — Lokmat 5 Max & Lokmat 9 Max)

- **Center (Home):** Standard **ClockSkin (`clock_skin.xml`)** renderer + built-in **Daily DrivrR Tactical** and **R1 Signal Minimal** watchfaces.
  - Drop any standard Full-Android / WatchFace Designer ClockSkin folder or `.zip` into `/sdcard/clockskin/`.
  - Long-press the watchface to switch skins; tap **HR** or **SpO2** cards directly to measure; tap the orange AI pill to jump straight to the AI interface.
  - `<arraytype>100</arraytype>` ODM tap hotspots automatically remap to clean AOSP / Daily DrivrR targets.
- **Swipe Up:** **Notifications + Quick Shade + 3×4 Quick Tiles** — Wi-Fi, BT, Torch, DND, Rotate, **Recents**, **HR PPG**, **SpO2**, **Tilt-to-Wake**, **AI Mode**, **MCU RTC**, **MCU Online/Probe**, software **Volume & Brightness sliders**, and live notification cards with one-tap **ASK AI**.
- **Swipe Right (pull right page in):** **App Drawer** — 3-column `480×640` grid with **ALL / DAILY / BLACK BOXX** filters, live search, and **Recents** button.
- **Swipe Left (pull left page in):** **Built-In Full-Access AI Agent Interface** — tactile Signal-Orange Push-to-Talk trigger, Camera Vision capture, provider switcher (**Gemini**, **NVIDIA NIM**, **ChatGPT**, **Claude**, **Local LLM**), in-watch `⚙ KEYS` configuration, live status LED bar (`KEY:OK | KSU:ROOT | MCU:OK | TIER`), and interactive **Approve / Deny** modal for `confirm_root`.

---

## Verified PixArt PAR2802QN Silicon Notes (C17S)

Proven directly against stock `decompiled.c` (`wiite_corp_i2c_probe`, `wiite_corp_i2c_read`, `wiite_corp_i2c_write`), `i2c-mtk.c:978`, and live C17S hardware:
- **7-bit I2C4 Address:** `0x60` (`(0xe0 << 1) & 0xFF == 0xC0 == 0x60 << 1`).
- **Cold-Boot Timing:** `GPIO 4 = HIGH` (`5 ms`) → `ldo_vmch OFF` (`2000 ms`) → `ldo_vmch ON` at `3.3 V` with `pinctrl = gpio` (`2000 ms`) → `GPIO 10 = HIGH` (`VDD18`) + `pinctrl = af` (`3000 ms`) → probe `reg[0x03] == 0x70 ('p')`.
- **Per-Transaction Wake Timing:** Pull `GPIO 4 = LOW` and wait **`50 ms`** (`pix_delay: 50`) before the first I2C transaction; keep awake across multi-register bursts and return `GPIO 4 = HIGH` afterward to preserve multi-day standby battery life.
- **I2C Write Framing:** Reads use standard 2-message `I2C_RDWR` (`[reg]` → `read[len]`), while every I2C **write** requires the 4-byte PixArt header: `[0x00, (reg == 0x0E ? 0x02 : 0x01), reg, (uint8_t)len, payload...]`.

---

## Kernel Bundle Build, Flashing & Userspace Rebuild

> **Important AOSP 10 Note:** Bind-mount (`sudo mount --bind`) `device/lokmat/c17s` and `vendor/lokmat/c17s` into your AOSP 10 tree (do not symlink; AOSP 10's file finder skips symlinked directories). When flashing a rebuilt kernel/DTBO bundle, always flash the coherent 6-partition set together: `boot`, `dtbo`, `super`, `vbmeta`, `vbmeta_system`, `vbmeta_vendor` (leaving `recovery` and `userdata` untouched when signing keys match).

```bash
# 1. Build combined Black Boxx + Daily DrivrR kernel, DTBO (fragment@100) & signed .ko bundle
./scripts/build_kernel_bundle.sh

# 2. Rebuild native PixArt PAR2802QN CLI & Daemon (ARM64 Android API 29+)
make -C c17s_coprocd host-test arm64

# 3. Rebuild & sign DailyDrivrR-Launcher APK (zero-chroot native AI)
./launcher/build.sh

# 4. Deploy to live C17S over ADB (0700 /data/adb/daily_drivrr + KSU allowlist)
./scripts/deploy_daily_drivrr.sh

# 5. Provision Gemini (AIza... or OAuth ya29...) or NVIDIA NIM key into 0600 Launcher storage
./scripts/configure_ai_keys.sh gemini "<YOUR_KEY_OR_OAUTH_TOKEN>" "gemini-2.5-flash" "confirm_root"
# or:
./scripts/configure_ai_keys.sh nvidia_nim "<YOUR_NVAPI_KEY>" "qwen/qwen4-35b-a3b" "confirm_root"
```

### Optional Open-Source Offline Voice (F-Droid)
Clean AOSP 10 ships with no STT or TTS engine. For hands-free Push-to-Talk and spoken replies:
- **Speech-to-Text:** Install **FUTO Voice Input** or **Sayboard** from F-Droid.
- **Text-to-Speech:** Install **SherpaTTS** or **RHVoice** (or **eSpeak NG**) from F-Droid and select it in *Settings → Accessibility → Text-to-speech output*.
