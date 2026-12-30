#!/usr/bin/env bash
# Hardened live deployment for Project Daily DrivrR (Zero-Chroot Native Launcher AI):
#  - Installs DailyDrivrR-Launcher.apk (built-in full-access AI + ClockSkin + Shade + Drawer)
#  - Deploys c17s_coproc_cli / c17s_coprocd under 0700 root:root /data/adb/daily_drivrr/
#  - Installs boot-persistent /data/adb/service.d/99_daily_drivrr.sh
#  - Registers org.lokmat.dailydrivrr in KernelSU-Next allowlist when ksud is present
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
PKG="org.lokmat.dailydrivrr"

echo "=== Project Daily DrivrR — Hardened Live Deployment ==="
adb get-state >/dev/null

echo "[1/5] Installing DailyDrivrR-Launcher.apk..."
adb install -r "$ROOT_DIR/prebuilt/apk/DailyDrivrR-Launcher.apk"

echo "[2/5] Pushing coprocessor binaries into secure 0700 /data/adb/daily_drivrr/..."
adb push "$ROOT_DIR/prebuilt/bin/c17s_coproc_cli" /data/local/tmp/.dd_cli >/dev/null
adb push "$ROOT_DIR/prebuilt/bin/c17s_coprocd"    /data/local/tmp/.dd_coprocd >/dev/null
adb push "$ROOT_DIR/scripts/start_services.sh"    /data/local/tmp/.dd_start.sh >/dev/null

adb shell 'su 0 sh -c "
pkill -x c17s_coprocd 2>/dev/null || true
pkill -f \"[d]d_agentd.py\" 2>/dev/null || true
sleep 1
mkdir -p /data/adb/daily_drivrr/bin /data/adb/daily_drivrr/run /data/adb/daily_drivrr/logs /data/adb/service.d
chmod 0700 /data/adb/daily_drivrr /data/adb/daily_drivrr/bin /data/adb/daily_drivrr/run /data/adb/daily_drivrr/logs
mkdir -p /sdcard/clockskin 2>/dev/null || true
mv -f /data/local/tmp/.dd_cli     /data/adb/daily_drivrr/bin/c17s_coproc_cli
mv -f /data/local/tmp/.dd_coprocd /data/adb/daily_drivrr/bin/c17s_coprocd
cp -f /data/local/tmp/.dd_start.sh /data/adb/daily_drivrr/start_services.sh
mv -f /data/local/tmp/.dd_start.sh /data/adb/service.d/99_daily_drivrr.sh
chown 0:0 /data/adb/daily_drivrr/bin/c17s_coproc_cli /data/adb/daily_drivrr/bin/c17s_coprocd /data/adb/daily_drivrr/start_services.sh /data/adb/service.d/99_daily_drivrr.sh
chmod 0700 /data/adb/daily_drivrr/bin/c17s_coproc_cli /data/adb/daily_drivrr/bin/c17s_coprocd /data/adb/daily_drivrr/start_services.sh
chmod 0755 /data/adb/service.d/99_daily_drivrr.sh
"'

echo "[3/5] Registering ${PKG} in KernelSU-Next persistent allowlist (if Black Boxx ksud present)..."
PKG_UID="$(adb shell "su 0 grep '^${PKG} ' /data/system/packages.list | cut -d' ' -f2" | tr -d '\r\n')"
if [ -n "$PKG_UID" ]; then
    adb shell "su 0 sh -c 'if [ -x /data/adb/ksud ]; then /data/adb/ksud profile set - <<EOF
{
  \"key\": \"${PKG}\",
  \"uid\": ${PKG_UID},
  \"allow_su\": true,
  \"root\": {
    \"use_default\": true,
    \"uid\": 0,
    \"gid\": 0,
    \"groups\": [],
    \"capabilities\": [],
    \"selinux_domain\": \"u:r:su:s0\",
    \"namespace\": \"inherited\",
    \"flags\": []
  }
}
EOF
echo \"  KSU profile granted for ${PKG} (UID ${PKG_UID})\"; else echo \"  Standalone mode (no ksud)\"; fi'"
fi

echo "[4/5] Running PixArt protocol self-test and starting c17s_coprocd (~8s cold-boot)..."
adb shell 'su 0 /data/adb/daily_drivrr/bin/c17s_coproc_cli self-test'
adb shell 'su 0 /data/adb/daily_drivrr/start_services.sh'
sleep 9

echo "[5/5] Verifying live c17s_coprocd and restarting Launcher..."
adb shell 'su 0 sh -c "
ps -A | grep c17s_coprocd || echo WARN_COPROCD_NOT_RUNNING
cat /data/adb/daily_drivrr/logs/coprocd.log 2>/dev/null || true
am force-stop org.lokmat.dailydrivrr
am start -n org.lokmat.dailydrivrr/.MainActivity >/dev/null 2>&1 || true
"'
