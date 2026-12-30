# LOKMAT APPLLP 5 MAX (`C17S`) — Gold-Standard Production Closure Checklist

**Scope:** Unified engineering closure tracker covering **Clean AOSP 10 (`aosp_c17s`)**, **Project Black Boxx** (KernelSU-Next + Kali NetHunter), and **Project Daily DrivrR** (PixArt PAR2802QN coprocessor + ClockSkin Launcher + R1-style AI Agent).  
**Security Philosophy:** Hardened from the outside in, **zero public test keys**, **SELinux Enforcing**, **authenticated control planes**, and **full owner authority** (secure ≠ locked down).  
**Governance:** No assumptions, no silent changes, no premature version numbers (Version 1.0 applies only when the complete hardware + security closure passes live on physical C17S hardware).

---

## Part 1 — Audit Findings Verification Ledger

Every finding from the independent second-agent audit has been verified directly against the repositories, certificates, and live C17S hardware:

| # | Audit Finding | Verification Status | Ground Truth & Resolution Plan |
| :-: | :--- | :--- | :--- |
| 1 | `framework-res.apk` & `otacerts.zip` signed with AOSP public `testkey` (`C8:A2:E9:BC:...`) instead of `local_keys/android_certs/` (`platform` = `09:E2:2C:94:...`, `releasekey` = `8C:80:EB:C9:...`) | **CONFIRMED (Critical)** | `BoardConfig.mk` wires AVB2 keys (`c17s_avb_*.pem`), but `PRODUCT_DEFAULT_DEV_CERTIFICATE` is not set yet. Also `DailyDrivrR-Launcher.apk` currently uses temporary `daily_drivrr_dev.jks`. **Fix:** Wire `PRODUCT_DEFAULT_DEV_CERTIFICATE` to `local_keys/android_certs/releasekey` (and sign `DailyDrivrR-Launcher.apk` with a persistent key in `local_keys/`). Requires a one-time `userdata` wipe when platform cert changes. |
| 2 | SELinux `permissive` (`BoardConfig.mk:74`), `adbd` running as root, `ro.debuggable=1`, `ro.adb.secure` unset | **CONFIRMED (Planned Final Hardening)** | Intentional during active hardware bring-up. **Fix:** Close every `avc: denied`, remove `androidboot.selinux=permissive`, set `ro.adb.secure=1` (enforces RSA USB host authorization prompt while preserving owner ADB control), and decide `user` vs hardened `userdebug` build variant. |
| 3 | `dd_agentd` (`127.0.0.1:7171`) has no auth, CLI agents bypass policy tier inside chroot, `base_url` hijackable, Launcher lacks approval UI | **CONFIRMED (High)** | Local processes can call `127.0.0.1:7171`, flip `policy_tier`, or redirect `base_url`. Inside chroot `kalifs` path check is false so `cli_agent` fell through to `run_cmd()`. **Fix:** Authenticate IPC via Unix domain socket with `SO_PEERCRED` UID pinning + per-boot 256-bit bearer token (`0600`), enforce policy tier unconditionally on `cli_agent`, lock `base_url` edits behind owner-authenticated config, and implement live Approve/Deny modal in `AiAgentView`. |
| 4 | Root tools trapped inside Kali chroot (`ksu_shell` can't reach `/system/bin/*`) & Launcher not in KSU allowlist (`NO-ROOT`) | **CONFIRMED (Critical)** | Plain `chroot` isolates `dd_agentd` from Android `/system/bin` (`input`, `am`, `pm`, `dumpsys`, `settings`). AOSP `userdebug` `/system/xbin/su` also rejects `-c` from apps and Launcher isn't registered in `/data/adb/ksu/.allowlist`. **Fix:** Split execution cleanly: Android-side root broker (`root` in host mount namespace) handles Android tools + dispatches Kali commands via `chroot /data/local/nhsystem/kalifs`; register `org.lokmat.dailydrivrr` in KSU allowlist only in Black Boxx mode (keep standalone Daily DrivrR cleanly non-root). |
| 5 | Running kernel lacks `CONFIG_C17S_COPROC_PWR` (`c17s_coproc_pwr` missing); Black Boxx image ≠ Daily DrivrR image | **RESOLVED & VERIFIED LIVE** | Combined Black Boxx + Daily DrivrR bundle built (`fragment@100` DTBO overlay + persistent `0A:3D:30:AB` module key), full AOSP 10 images flashed (`boot`, `dtbo`, `super`, `vbmeta*`) with zero data wipe. `/sys/devices/platform/c17s_coproc_pwr/` live (`vmch=3300000uV`), PAR2802QN verified live at **7-bit `0x60`** (`chip_id=0x70`, `FW=48059`, `ble_mac=CA:77:8A:C0:16:00`, `wear_status=4` / `on_wrist=true`, `config=["0x01","0x03","0x05","0x00"]`) using exact factory `2s/2s/3s` + `50 ms` `pix_delay` timing and 4-byte write framing `[0x00, type, reg, len]`. |
| 6 | `/data/local/tmp/daily_drivrr` is `0777` (root-run scripts/binaries in world-writable/traversable path) | **CONFIRMED (Critical)** | Unsafe for root-executed daemons. **Fix:** Move all bolt-on root binaries/scripts/configs to `/data/adb/daily_drivrr/` (`0700 root:root`, matching `/data/adb/ksu/`) — and ultimately `/vendor/bin/` (AVB-verified read-only partition) for full ROM integration. |
| 7a | Claude path drops chat history & vision images; Gemini path drops history | **CONFIRMED (Medium)** | Straightforward bug in `dd_agentd.py` & `AgentBridge.java`; fix before AI finalization. |
| 7b | Daemons not auto-started at boot & died after `12-28 22:39` | **CONFIRMED (High)** | Device uptime is `17h+` (no reboot), meaning Android's cgroup/session reaper killed `adb`-spawned background daemons. **Fix:** Launch via `/data/adb/service.d/` (`ksud` boot context) for modular bolt-on mode, or dedicated `init.c17s.daily_drivrr.rc` services for ROM integration. |
| 7c | `install_nethunter_userspace.sh` runs `rm -rf kali-arm64` unconditionally | **CONFIRMED (Medium)** | Re-running would wipe `kalifs/captures` or installed CLI tools. **Fix:** Preserve existing `kali-arm64` unless `--reinstall-chroot` is explicitly passed. |
| D1 | PixArt I2C address: Digital Twin README says `0x50` vs `par2802_proto.h` says `0x60` | **RESOLVED ON SILICON (`0x60`)** | Confirmed live via `c17s_coproc_cli scan 3000` (sweeping `0x03..0x77`) + `probe`: only **`0x60`** responds (`reg[0x01..0x03]=bb bb 70`, `FW=48059`). Matches `wiite_corp_i2c_probe` overwriting DT `0x50` with `0xe0` (`(0xe0 << 1) & 0xFF == 0xC0 == 0x60 << 1` in `i2c-mtk.c:978`). Also extracted exact factory `2s/2s/3s` cold-boot + `50 ms` `pix_delay` timing and 4-byte I2C write header `[0x00, type, reg, len]` from `decompiled.c`. |
| D2 | `0001-c17s-coproc-userspace-power-control.patch` diffstat says `193` lines vs `225` in hunk | **CONFIRMED (Cosmetic)** | `git apply` passes because `@@` hunks are exact; regenerate clean `git format-patch` header diffstat for release cleanliness. |
| D3 | Kernel log: `setresuid 0 to 1001` every ~5s + unused `com.sysreadout.app` in KSU allowlist | **TRACED (SIM/RIL Pending)** | Confirmed in live `dmesg`: `init` kills & restarts `vendor.ril-daemon` (UID `1001`) every ~5s while no SIM is inserted (explains elevated idle CPU reported by the Launcher AI!). Re-test once SIM card arrives and fix/gate `vendor.ril-daemon` restart loop if it persists; also prune stale `com.sysreadout.app` from `/data/adb/ksu/.allowlist`. |
| D4 | Uncommitted working changes on `c17s-nethunter` kernel branch + 2 untracked docs in `Project-Black-Boxx/docs/` | **CONFIRMED (Repo Hygiene)** | Clean up and commit/archive cleanly before tagging final release. |

---

## Part 2 — Complete Remaining To-Do Roadmap (Ordered by Dependency)

### Phase 1 — Combined Hardware Bring-Up & Physical Verification (All Hardware 100%)
- [x] **1.1 AOSP 10 Tree Bind-Mounts & Unified Staging:**
  - Replaced symlinks with bind-mounts (`sudo mount --bind`) for `/home/beright1976/aosp10/device/lokmat/c17s` and `/home/beright1976/aosp10/vendor/lokmat/c17s` (AOSP 10 finder skips symlinked directories; 618 vendor blobs verified).
  - Verified `ueventd.mt6765.rc` contains **BOTH** Project Black Boxx rules (`/dev/hidg*`, `/dev/ttyUSB*`, `/dev/ttyACM*`, `/dev/vhci`, `/dev/rfcomm*`) **AND** Project Daily DrivrR rules (`/dev/i2c-4`, `/dev/ttyS1`, `/dev/gpiochip0`).
  - Staged the combined Black Boxx + Daily DrivrR kernel bundle (`Image.gz-dtb`, `dtb.img`, `dtbo.img`, 5 signed `.ko` modules all verified `0A:3D:30:AB`) into `device/lokmat/c17s/prebuilts/kernel/`.
- [x] **1.2 Flash Combined Kernel + Matching `super`/`dtbo`/`vbmeta*` & Verify PixArt PAR2802QN Live (Core Verified — UART1 & Extended Sensor Checks Pending):**
  - [x] Flashed `boot`, `dtbo`, `super`, `vbmeta`, `vbmeta_system`, `vbmeta_vendor` cleanly with zero data wipe (`4.9.190+ #1`, all 5 MTK `.ko`s loaded).
  - [x] Verified `/sys/devices/platform/c17s_coproc_pwr/` live (`vmch=enabled 3300000uV`, `pinctrl=af`).
  - [x] Verified `c17s_coproc_cli scan 3000` & `probe` → live PAR2802QN at **7-bit `0x60`** (`chip_id=0x70`, `fw_version=48059`, `ble_mac=CA:77:8A:C0:16:00`).
  - [x] Verified 4-byte framed I2C writes (`sync-rtc`, `enable steps/tilt/gsensor/accel/hr` → `config=["0x01","0x03","0x05","0x00"]`) and live `VC30F` optical wear detection (`wear_status=4`, `on_wrist=true`), with `c17s_coprocd` online (`SyS_epoll_wait` on `127.0.0.1:7172`).
  - [x] Verified live **VC30F Heart Rate (green LED)** and **SpO2 (red/IR LED)** readings directly from the Launcher watchface & Quick Shade (`CoprocClient` dual-thread fix + mutual exclusion + 1-wake telemetry burst).
  - [x] Verified continuous **STK8321 Steps** & **Tilt-to-Wake** enabled automatically at `c17s_coprocd` startup.
  - [ ] Verify `UART1` (`/dev/ttyS1`) framed hybrid CRC-16 health history transfer and PixArt BLE companion connection events (`GPIO 6` / `0x12` bit 5).
- [ ] **1.3 Cellular 4G LTE / VoLTE / SMS Verification (Once SIM Arrives):**
  - Verify SIM detection, 4G LTE data, VoLTE voice (single-speaker/single-mic routing, no proximity screen-off), and SMS.
  - Trace and resolve the 5-second `setresuid 0 to 1001` loop in `dmesg` (verify whether it clears once SIM is inserted or needs an init/RIL fix).
- [ ] **1.4 Secondary BLE Research Radio (Optional Phase B):**
  - Keep verified backup of stock `187_187.bin` and verify OTA recovery path before experimenting with custom HCI-over-UART1 firmware (`hciattach /dev/ttyS1 any 115200`).

### Phase 2 — Daemon, Root Control Plane & AI Agent Security Hardening
- [x] **2.1 Secure Storage & Boot Persistence (Eliminate `/data/local/tmp`):**
  - Moved `c17s_coprocd`, `c17s_coproc_cli`, `dd_agentd`, and configs into `0700 root:root` `/data/adb/daily_drivrr/` and removed legacy `/data/local/tmp/daily_drivrr` (verified live on C17S).
  - Installed boot-persistent `/data/adb/service.d/99_daily_drivrr.sh` (`0755 root:root`, fixed `mksh` read-only `UID` -> `PKG_UID` bug — needs 1 reboot test to confirm automatic startup).
- [x] **2.2 Fix Host/Chroot Execution Split & KSU Allowlist:**
  - Added `SO_PEERCRED uid==0` Android host root broker (`host_broker.sock`, `0600`) inside `c17s_coprocd` bind-mounted into Kali chroot; verified `android_system_info` runs host `dumpsys battery` from inside Kali (`HOST_BROKER_RC: 0`).
  - Registered `org.lokmat.dailydrivrr` (`UID 10104`) in KernelSU-Next persistent allowlist.
- [x] **2.3 Built-In Zero-Chroot Full-Access Launcher AI (Verified Live on C17S!):**
  - Migrated full AI agent + 4-step tool-calling loop (`coproc_status`, `coproc_sensor`, `android_system_info`, `launch_app`, `device_control`, `ksu_shell`) **directly into `DailyDrivrR-Launcher.apk`** (zero Kali chroot / zero Python daemon required; `start_services.sh` now launches only `c17s_coprocd`).
  - Verified live on C17S (`● KEY:OK | KSU:ROOT | MCU:OK | CONFIRM_ROOT`) with **NVIDIA NIM (`qwen/qwen4-35b-a3b`)**: AI autonomously queried live watch stats, root access, and flagged CPU load!
  - Added auto-detect support for **Google Gemini** (both Free API Key `AIza...` and Google OAuth `ya29...` Bearer token), **ChatGPT**, **Claude API**, and **Local LLM**, plus FBE-safe `scripts/configure_ai_keys.sh`.
  - [ ] Optional: Install open-source offline STT (**FUTO Voice Input**) + TTS (**SherpaTTS** / **RHVoice**) from F-Droid for hands-free Push-to-Talk & spoken replies, and connect personal Gemini API/OAuth credentials.
- [ ] **2.4 Polish Dual-Device Launcher (`DailyDrivrR-Launcher`):**
  - Test standard `/sdcard/clockskin/` packs (both folders and `.zip`, including factory `InsideClockSkin` faces) and tune scaling on both Lokmat 5 Max (`2.4" 480×640`) and Lokmat 9 Max (`2.88" 480×640`).
  - Removed unreliable userspace Power double-tap watcher from `c17s_coprocd` cleanly (Recents works reliably via the Quick Shade Recents tile).
  - Set `DailyDrivrR-Launcher` as default Home Launcher once polished.

### Phase 3 — Full Outside-In Platform Security & Release Lock-In (Gold Standard)
- [ ] **3.1 Eliminate ALL Public Test Keys (Full Private Signing Hierarchy):**
  - Set `PRODUCT_DEFAULT_DEV_CERTIFICATE := $(C17S_KEYS)/android_certs/releasekey` (and `PRODUCT_EXTRA_RECOVERY_KEYS` / OTA certs) so `framework-res.apk`, all system/priv-app APKs, and `otacerts.zip` use your private `local_keys/android_certs/` (`09:E2:2C:94:...` / `8C:80:EB:C9:...`) — **zero** `C8:A2:E9:BC:...` `testkey` anywhere.
  - Sign `DailyDrivrR-Launcher.apk` with a persistent project release key stored in `local_keys/` (`0600`, never committed).
  - Verify coherent AVB 2.0 chain (`vbmeta`, `vbmeta_system`, `vbmeta_vendor`, `boot`, `recovery`, `dtbo`) with `avbtool verify_image`.
  - Verify all 5 `.ko` modules carry valid RSA-4096 SHA-256 CMS signatures matching the embedded kernel SPKI.
  - Plan the single clean **`userdata` wipe** when switching platform keys.
- [ ] **3.2 ADB & Attack-Surface Hardening (Secure With Full Owner Control):**
  - Set `ro.adb.secure=1` so ADB requires explicit RSA host key authorization on the watch screen (blocks unauthorized USB access while keeping full developer control for authorized hosts).
  - Audit default USB mode, exposed listening sockets (`ss -tlnp` — confirm zero `0.0.0.0` listeners!), and `install_nethunter_userspace.sh` (make Kali chroot preservation safe on re-run).
  - Prune stale KernelSU allowlist entries (e.g., unused `com.sysreadout.app`).
- [ ] **3.3 SELinux Policy Closure → Enforcing Mode (Final Hardening Gate):**
  - Collect complete runtime `avc: denied` audit logs across every subsystem: boot, display, Wi-Fi, BT, GPS, LTE/VoLTE, cameras, audio, TWRP/FBE, NetHunter USB ConfigFS gadgets, `c17s_coprocd`, `dd_agentd`, and `DailyDrivrR-Launcher`.
  - Author minimal, explicit least-privilege `.te` policies and `file_contexts` (zero permissive domains, zero inherited Wiite rules).
  - Remove `androidboot.selinux=permissive` from `BoardConfig.mk:74` and verify `getenforce == Enforcing` with `0` blocking AVC denials across all acceptance gates.
- [ ] **3.4 Repository Hygiene, Provenance & Reproducible Release Packaging:**
  - [x] Fix cosmetic diffstat header in `Project-Daily-DrivrR/patches/0001-c17s-coproc-userspace-power-control.patch` and guard `install_nethunter_userspace.sh` against wiping existing `kali-arm64`.
  - Clean up uncommitted working state on `android_kernel_lokmat_mt6765` (`c17s-nethunter` branch) and untracked docs in `Project-Black-Boxx/docs/`.
  - Verify clean standalone rebuilds for **both** deployment modes: (A) Clean AOSP 10 + Daily DrivrR only, and (B) Clean AOSP 10 + Black Boxx + Daily DrivrR.
  - Refresh cryptographic `SHA256SUMS` across all repositories and run full hardware acceptance suite before issuing the final **Version 1.0** tagged release.
