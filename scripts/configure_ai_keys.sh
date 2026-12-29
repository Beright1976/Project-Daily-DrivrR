#!/usr/bin/env bash
# Push AI provider credentials from host PC straight to dd_agentd on the watch (no typing on 2.4" keyboard)
# Usage:
#   ./scripts/configure_ai_keys.sh nvidia_nim "nvapi-..." [meta/llama-3.3-70b-instruct]
#   ./scripts/configure_ai_keys.sh gemini     "AIza..."   [gemini-2.5-flash]
#   ./scripts/configure_ai_keys.sh openai     "sk-..."    [gpt-4o-mini]
#   ./scripts/configure_ai_keys.sh anthropic  "sk-ant-..." [claude-sonnet-4-20250514]
#   ./scripts/configure_ai_keys.sh local_llm  "local"     [qwen2.5-1.5b-instruct]
set -euo pipefail

if [ "$#" -lt 2 ]; then
    echo "Usage: $0 <nvidia_nim|gemini|openai|anthropic|local_llm> <api_key> [model]" >&2
    exit 1
fi

PROV="$1"
KEY="$2"
MODEL="${3:-}"

JSON_PAYLOAD="$(python3 - "$PROV" "$KEY" "$MODEL" <<'PY'
import json, sys
prov, key, model = sys.argv[1], sys.argv[2], sys.argv[3]
entry = {"api_key": key}
if model:
    entry["model"] = model
print(json.dumps({"active_provider": prov, "providers": {prov: entry}}))
PY
)"

adb shell "su 0 chroot /data/local/nhsystem/kalifs /usr/bin/python3 -c '
import urllib.request, sys
req = urllib.request.Request(
    \"http://127.0.0.1:7171/v1/config\",
    data=sys.argv[1].encode(),
    headers={\"Content-Type\": \"application/json\"},
    method=\"POST\",
)
print(urllib.request.urlopen(req, timeout=5).read().decode())
' '$JSON_PAYLOAD'"
