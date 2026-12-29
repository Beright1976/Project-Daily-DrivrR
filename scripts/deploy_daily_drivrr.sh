#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

echo "=== Project Daily DrivrR — Live Device Deployment ==="
adb get-state >/dev/null

echo "[1/5] Installing DailyDrivrR-Launcher.apk..."
adb install -r "$ROOT_DIR/prebuilt/apk/DailyDrivrR-Launcher.apk"

echo "[2/5] Deploying c17s_coproc_cli, c17s_coprocd, and dd_agentd..."
adb shell 'mkdir -p /data/local/tmp/daily_drivrr && (mkdir -p /sdcard/clockskin 2>/dev/null || true)'
adb push "$ROOT_DIR/prebuilt/bin/c17s_coproc_cli" /data/local/tmp/daily_drivrr/c17s_coproc_cli
adb push "$ROOT_DIR/prebuilt/bin/c17s_coprocd" /data/local/tmp/daily_drivrr/c17s_coprocd
adb push "$ROOT_DIR/dd_agentd/dd_agentd.py" /data/local/tmp/daily_drivrr/dd_agentd.py
adb push "$ROOT_DIR/scripts/start_services.sh" /data/local/tmp/daily_drivrr/start_services.sh
adb shell 'chmod 0755 /data/local/tmp/daily_drivrr/c17s_coproc_cli /data/local/tmp/daily_drivrr/c17s_coprocd /data/local/tmp/daily_drivrr/dd_agentd.py /data/local/tmp/daily_drivrr/start_services.sh'

echo "[3/5] Running on-device PixArt protocol self-test..."
adb shell '/data/local/tmp/daily_drivrr/c17s_coproc_cli self-test'

echo "[4/5] Starting c17s_coprocd (127.0.0.1:7172) and dd_agentd (127.0.0.1:7171)..."
adb shell 'su 0 /data/local/tmp/daily_drivrr/start_services.sh'

echo "[5/5] Verifying live services..."
adb shell 'su 0 sh -c "
echo \"--- coprocd log ---\"
cat /data/local/tmp/daily_drivrr/coprocd.log 2>/dev/null || true
echo \"--- agentd health ---\"
if [ -x /data/local/nhsystem/kalifs/usr/bin/python3 ]; then
    chroot /data/local/nhsystem/kalifs /usr/bin/python3 -c \"import urllib.request; print(urllib.request.urlopen(\\\"http://127.0.0.1:7171/health\\\").read().decode())\" 2>&1 || true
fi
"'

echo ""
echo "Deployment complete. To launch Daily DrivrR now:"
echo "  adb shell am start -n org.lokmat.dailydrivrr/.MainActivity"
