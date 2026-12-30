#!/usr/bin/env bash
# Push AI provider credentials directly into DailyDrivrR-Launcher private storage (0600, zero chroot).
# Usage:
#   ./configure_ai_keys.sh gemini "<AIza... OR ya29... OAuth token>" [model] [policy_tier]
#   ./configure_ai_keys.sh nvidia_nim "<nvapi-...>" [model] [policy_tier]
#   ./configure_ai_keys.sh openai "<sk-...>" [model] [policy_tier]
#   ./configure_ai_keys.sh anthropic "<sk-ant-...>" [model] [policy_tier]
set -euo pipefail

if [ "$#" -lt 2 ]; then
    echo "Usage: $0 <gemini|nvidia_nim|openai|anthropic|local_llm> <api_key_or_oauth_token> [model] [policy_tier]" >&2
    exit 1
fi

PROV="$1"
KEY="$2"
MODEL="${3:-}"
TIER="${4:-confirm_root}"
PKG="org.lokmat.dailydrivrr"

PKG_UID="$(adb shell "su 0 grep '^${PKG} ' /data/system/packages.list | cut -d' ' -f2" | tr -d '\r\n')"
if [ -z "$PKG_UID" ]; then
    echo "ERROR: ${PKG} is not installed on the connected device." >&2
    exit 1
fi

TMP_JSON="$(mktemp /tmp/dd_ai_keys.XXXXXX.json)"
trap 'rm -f "$TMP_JSON"' EXIT
chmod 600 "$TMP_JSON"

python3 - "$PROV" "$KEY" "$MODEL" "$TIER" > "$TMP_JSON" <<'PY'
import json, sys
prov, key, model, tier = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4]
entry = {"api_key": key}
if model:
    entry["model"] = model
print(json.dumps({
    "active_provider": prov,
    "policy_tier": tier,
    "providers": {prov: entry}
}))
PY

adb push "$TMP_JSON" /data/local/tmp/.dd_ai_keys.json >/dev/null
adb shell "su 0 sh -c '
mkdir -p /data/data/${PKG}/files
cp /data/local/tmp/.dd_ai_keys.json /data/data/${PKG}/files/ai_keys.json
rm -f /data/local/tmp/.dd_ai_keys.json
chown ${PKG_UID}:${PKG_UID} /data/data/${PKG}/files /data/data/${PKG}/files/ai_keys.json
chmod 0700 /data/data/${PKG}/files
chmod 0600 /data/data/${PKG}/files/ai_keys.json
am force-stop ${PKG}
am start -n ${PKG}/.MainActivity >/dev/null 2>&1 || true
'"
echo "Provisioned ${PROV} credential into ${PKG} (UID ${PKG_UID}, policy=${TIER}) and restarted Launcher."
