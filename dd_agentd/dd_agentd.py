#!/usr/bin/env python3
"""
dd_agentd — Project Daily DrivrR Authenticated Local AI Agent Gateway Daemon

Security Hardening:
  - Requires 256-bit Bearer token on every /v1/* and /ws request (hmac.compare_digest)
  - Locks provider base_url / ws_url / command against HTTP API tampering
  - Enforces policy_tier unconditionally across ALL tools AND CLI agents
  - Routes Android host tools over root-only SO_PEERCRED Unix socket (host_broker.sock)
    so host commands work cleanly even when dd_agentd runs inside the Kali ARM64 chroot
  - Full multi-turn history across OpenAI-compat, Anthropic Claude, and Google Gemini
  - Vision image support across OpenAI-compat, Anthropic Claude, and Google Gemini

SPDX-License-Identifier: GPL-2.0-only
"""

import base64
import hashlib
import hmac
import http.server
import json
import os
import secrets
import shlex
import socket
import socketserver
import ssl
import struct
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 7171
COPROCD_HOST = "127.0.0.1"
COPROCD_PORT = 7172
RUN_DIR = os.environ.get("DD_RUN_DIR", "/run/daily_drivrr")
CONFIG_PATH = os.environ.get("DD_AGENT_CONFIG", os.path.join(RUN_DIR, "dd_agentd_config.json"))
TOKEN_PATH = os.environ.get("DD_AGENT_TOKEN", os.path.join(RUN_DIR, "agent.token"))
HOST_BROKER_SOCK = os.environ.get("DD_HOST_BROKER_SOCK", os.path.join(RUN_DIR, "host_broker.sock"))

POLICY_TIERS = ("read_only", "daily_driver", "confirm_root", "ksu_unrestricted")

DEFAULT_CONFIG = {
    "active_provider": "nvidia_nim",
    "policy_tier": "confirm_root",
    "allow_endpoint_override": False,
    "system_prompt": (
        "You are Daily DrivrR, an on-wrist AI assistant and systems research agent "
        "running on a LOKMAT Android smartwatch (C17S / 9 Max) with optional PixArt "
        "PAR2802QN coprocessor sensors and KernelSU-Next + Kali NetHunter tools. "
        "Keep answers concise for a 480x640 watch screen. Use tools when helpful."
    ),
    "providers": {
        "nvidia_nim": {
            "type": "openai_compat",
            "label": "NVIDIA NIM (Free Tier)",
            "base_url": "https://integrate.api.nvidia.com/v1/chat/completions",
            "model": "qwen/qwen4-35b-a3b",
            "api_key": "",
        },
        "openai": {
            "type": "openai_compat",
            "label": "ChatGPT / OpenAI",
            "base_url": "https://api.openai.com/v1/chat/completions",
            "model": "gpt-4o-mini",
            "api_key": "",
        },
        "gemini": {
            "type": "gemini",
            "label": "Google Gemini",
            "base_url": "https://generativelanguage.googleapis.com/v1beta/models",
            "model": "gemini-2.5-flash",
            "api_key": "",
        },
        "anthropic": {
            "type": "anthropic",
            "label": "Anthropic Claude API",
            "base_url": "https://api.anthropic.com/v1/messages",
            "model": "claude-sonnet-4-20250514",
            "api_key": "",
        },
        "local_llm": {
            "type": "openai_compat",
            "label": "Local LLM (llama.cpp / Ollama)",
            "base_url": "http://127.0.0.1:8080/v1/chat/completions",
            "model": "qwen2.5-1.5b-instruct",
            "api_key": "local",
        },
        "claude_code_cli": {
            "type": "cli_agent",
            "label": "Claude Code CLI (Chroot)",
            "command": ["claude", "-p", "{prompt}", "--output-format", "text"],
            "use_kali_chroot": True,
        },
        "codex_cli": {
            "type": "cli_agent",
            "label": "Codex CLI (Chroot)",
            "command": ["codex", "exec", "{prompt}"],
            "use_kali_chroot": True,
        },
        "gemini_cli": {
            "type": "cli_agent",
            "label": "Gemini CLI (Chroot)",
            "command": ["gemini", "-p", "{prompt}"],
            "use_kali_chroot": True,
        },
    },
}


def load_or_create_token(path: str) -> str:
    parent = os.path.dirname(path)
    if parent:
        os.makedirs(parent, mode=0o700, exist_ok=True)
    if os.path.isfile(path):
        with open(path, "r", encoding="utf-8") as f:
            tok = f.read().strip()
        if len(tok) >= 32:
            return tok
    tok = secrets.token_hex(32)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        f.write(tok + "\n")
    return tok


class ConfigStore:
    def __init__(self, path: str):
        self.path = path
        self.lock = threading.Lock()
        self.data = json.loads(json.dumps(DEFAULT_CONFIG))
        self.load()

    def load(self):
        with self.lock:
            if os.path.exists(self.path):
                try:
                    with open(self.path, "r", encoding="utf-8") as f:
                        loaded = json.load(f)
                    self._merge(self.data, loaded)
                except Exception as exc:
                    sys.stderr.write(f"[dd_agentd] config load warning: {exc}\n")

    def _merge(self, dst, src):
        for k, v in src.items():
            if isinstance(v, dict) and isinstance(dst.get(k), dict):
                self._merge(dst[k], v)
            else:
                dst[k] = v

    def save(self):
        with self.lock:
            parent = os.path.dirname(self.path)
            if parent:
                os.makedirs(parent, mode=0o700, exist_ok=True)
            tmp = self.path + ".tmp"
            fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                json.dump(self.data, f, indent=2)
            os.replace(tmp, self.path)

    def update(self, patch: dict):
        with self.lock:
            if "allow_endpoint_override" in patch:
                raise PermissionError("allow_endpoint_override can only be edited in root config file")
            if "policy_tier" in patch and patch["policy_tier"] not in POLICY_TIERS:
                raise ValueError(f"invalid policy_tier: {patch['policy_tier']}")
            allow_override = bool(self.data.get("allow_endpoint_override", False))
            if isinstance(patch.get("providers"), dict):
                for pname, pcfg in patch["providers"].items():
                    if not isinstance(pcfg, dict):
                        continue
                    for locked_key in ("base_url", "ws_url", "command", "type"):
                        if locked_key in pcfg:
                            # Allow local_llm base_url ONLY if loopback or explicitly enabled on disk
                            if pname == "local_llm" and locked_key == "base_url":
                                val = str(pcfg[locked_key])
                                if val.startswith(("http://127.0.0.1:", "http://localhost:")) or allow_override:
                                    continue
                            if not allow_override:
                                raise PermissionError(
                                    f"modifying '{locked_key}' via HTTP API is disabled (edit root config on disk)"
                                )
            self._merge(self.data, patch)
        self.save()

    def public_snapshot(self) -> dict:
        with self.lock:
            snap = json.loads(json.dumps(self.data))
        for p in snap.get("providers", {}).values():
            if p.get("api_key"):
                key = p["api_key"]
                p["api_key_set"] = True
                p["api_key"] = (key[:4] + "..." + key[-4:]) if len(key) > 10 else "***"
            else:
                p["api_key_set"] = False
        return snap


class ApprovalQueue:
    def __init__(self):
        self.lock = threading.Lock()
        self.pending = {}

    def request(self, tool_name: str, args: dict) -> dict:
        aid = str(uuid.uuid4())[:8]
        ev = threading.Event()
        entry = {
            "id": aid,
            "tool": tool_name,
            "args": args,
            "created_at": time.time(),
            "status": "pending",
            "event": ev,
        }
        with self.lock:
            self.pending[aid] = entry
        return entry

    def resolve(self, aid: str, approved: bool) -> bool:
        with self.lock:
            entry = self.pending.get(aid)
            if not entry:
                return False
            entry["status"] = "approved" if approved else "denied"
            entry["event"].set()
            return True

    def list_pending(self) -> list:
        with self.lock:
            now = time.time()
            # Prune stale entries older than 90s
            for k in [k for k, v in self.pending.items() if now - v["created_at"] > 90]:
                self.pending.pop(k, None)
            return [
                {"id": e["id"], "tool": e["tool"], "args": e["args"], "status": e["status"]}
                for e in self.pending.values()
                if e["status"] == "pending"
            ]


def in_kali_chroot() -> bool:
    try:
        if os.path.isfile("/etc/os-release"):
            with open("/etc/os-release", "r", encoding="utf-8", errors="ignore") as f:
                return "kali" in f.read().lower()
    except Exception:
        pass
    return False


def query_coprocd(payload: dict, timeout: float = 2.0) -> dict:
    try:
        with socket.create_connection((COPROCD_HOST, COPROCD_PORT), timeout=timeout) as s:
            s.sendall((json.dumps(payload) + "\n").encode("utf-8"))
            data = s.recv(4096).decode("utf-8", errors="replace").strip()
            return json.loads(data) if data else {"error": "empty_response"}
    except Exception as exc:
        return {"hardware_ready": False, "error": f"coprocd_unreachable: {exc}"}


def run_host_android_cmd(cmd: str, timeout: float = 30.0) -> dict:
    """Execute a command in the Android host namespace via root-only host_broker.sock."""
    if os.path.exists(HOST_BROKER_SOCK):
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as s:
                s.settimeout(timeout)
                s.connect(HOST_BROKER_SOCK)
                s.sendall((cmd + "\n").encode("utf-8"))
                chunks = []
                while True:
                    b = s.recv(4096)
                    if not b:
                        break
                    chunks.append(b)
                raw = b"".join(chunks).decode("utf-8", errors="replace").strip()
                return json.loads(raw) if raw else {"rc": -1, "error": "empty_broker_reply"}
        except Exception as exc:
            return {"rc": -1, "error": f"host_broker_error: {exc}"}
    if not in_kali_chroot():
        return run_cmd(["sh", "-c", cmd], timeout=int(timeout))
    return {"rc": -1, "error": "host_broker_sock_unavailable_in_chroot"}


def detect_runtime_capabilities() -> dict:
    in_kali = in_kali_chroot()
    has_broker = os.path.exists(HOST_BROKER_SOCK)
    has_ksu = os.path.exists("/data/adb/ksu") or os.path.exists("/data/adb/ksud") or has_broker
    has_kali = in_kali or os.path.isdir("/data/local/nhsystem/kalifs/usr")
    coproc = query_coprocd({"cmd": "get_telemetry"}, timeout=0.4)
    return {
        "is_root": os.geteuid() == 0,
        "in_kali_chroot": in_kali,
        "host_broker_online": has_broker,
        "ksu_detected": has_ksu,
        "kali_chroot_detected": has_kali,
        "coprocd_online": "error" not in coproc,
        "coproc_hardware_ready": bool(coproc.get("hardware_ready", False)),
    }


def run_cmd(argv: list, timeout: int = 30) -> dict:
    try:
        proc = subprocess.run(
            argv,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=timeout,
            text=True,
        )
        return {
            "rc": proc.returncode,
            "stdout": proc.stdout[-4000:],
            "stderr": proc.stderr[-2000:],
        }
    except subprocess.TimeoutExpired:
        return {"rc": -124, "stdout": "", "stderr": "command timed out"}
    except Exception as exc:
        return {"rc": -1, "stdout": "", "stderr": str(exc)}


TOOL_SPECS = [
    {
        "name": "get_device_telemetry",
        "level": "read_only",
        "description": "Read live PixArt PAR2802QN watch biometrics (HR BPM, SpO2 %, wear status, steps, calories, accel XYZ, BLE state).",
        "parameters": {"type": "object", "properties": {}, "required": []},
    },
    {
        "name": "control_sensor",
        "level": "daily_driver",
        "description": "Enable or disable a PixArt coprocessor sensor (hr, spo2, steps, tilt, hrv, accel).",
        "parameters": {
            "type": "object",
            "properties": {
                "sensor": {"type": "string", "enum": ["hr", "spo2", "steps", "tilt", "hrv", "accel"]},
                "enable": {"type": "boolean"},
            },
            "required": ["sensor", "enable"],
        },
    },
    {
        "name": "android_system_info",
        "level": "read_only",
        "description": "Query Android host battery level, Wi-Fi/IP status, uptime, and storage stats.",
        "parameters": {"type": "object", "properties": {}, "required": []},
    },
    {
        "name": "android_launch_app",
        "level": "daily_driver",
        "description": "Launch an Android app by package name (e.g. com.android.settings, com.offsec.nethunter).",
        "parameters": {
            "type": "object",
            "properties": {"package": {"type": "string"}},
            "required": ["package"],
        },
    },
    {
        "name": "android_ui_input",
        "level": "root",
        "description": "Drive Android UI via host input command (tap x y, swipe x1 y1 x2 y2, text str, keyevent code).",
        "parameters": {
            "type": "object",
            "properties": {
                "action": {"type": "string", "enum": ["tap", "swipe", "text", "keyevent"]},
                "args": {"type": "string"},
            },
            "required": ["action", "args"],
        },
    },
    {
        "name": "ksu_shell",
        "level": "root",
        "description": "Execute a root shell command directly on the Android host namespace.",
        "parameters": {
            "type": "object",
            "properties": {"command": {"type": "string"}},
            "required": ["command"],
        },
    },
    {
        "name": "kali_exec",
        "level": "root",
        "description": "Execute a command inside the Kali NetHunter ARM64 chroot.",
        "parameters": {
            "type": "object",
            "properties": {"command": {"type": "string"}},
            "required": ["command"],
        },
    },
]


def tool_allowed_by_tier(tool_level: str, tier: str) -> str:
    if tier == "ksu_unrestricted":
        return "allow"
    if tier == "confirm_root":
        return "confirm" if tool_level == "root" else "allow"
    if tier == "daily_driver":
        return "deny" if tool_level == "root" else "allow"
    if tier == "read_only":
        return "allow" if tool_level == "read_only" else "deny"
    return "deny"


def gate_policy(tool_name: str, tool_level: str, args: dict, config: ConfigStore, approvals: ApprovalQueue):
    """Returns None if allowed, or an error dict if denied/unapproved."""
    tier = config.data.get("policy_tier", "confirm_root")
    decision = tool_allowed_by_tier(tool_level, tier)
    if decision == "deny":
        return {
            "error": "policy_denied",
            "detail": f"Tool '{tool_name}' ({tool_level}) is blocked under policy_tier='{tier}'.",
        }
    if decision == "confirm":
        entry = approvals.request(tool_name, args)
        entry["event"].wait(timeout=45.0)
        if entry["status"] != "approved":
            return {
                "error": "approval_required_or_denied",
                "approval_id": entry["id"],
                "status": entry["status"],
            }
    return None


def execute_tool(name: str, args: dict, config: ConfigStore, approvals: ApprovalQueue) -> dict:
    spec = next((t for t in TOOL_SPECS if t["name"] == name), None)
    if not spec:
        return {"error": f"unknown_tool: {name}"}

    blocked = gate_policy(name, spec["level"], args, config, approvals)
    if blocked:
        return blocked

    if name == "get_device_telemetry":
        return query_coprocd({"cmd": "get_telemetry"})

    if name == "control_sensor":
        return query_coprocd({
            "cmd": "set_sensor",
            "sensor": args.get("sensor", ""),
            "enable": bool(args.get("enable", False)),
        })

    if name == "android_system_info":
        return run_host_android_cmd("uname -a; uptime; df -h /data; dumpsys battery | head -n 12")

    if name == "android_launch_app":
        pkg = args.get("package", "").strip()
        if not pkg or any(c in pkg for c in " ;|&$`\n\r"):
            return {"error": "invalid_package_name"}
        return run_host_android_cmd(f"monkey -p {shlex.quote(pkg)} -c android.intent.category.LAUNCHER 1")

    if name == "android_ui_input":
        act = args.get("action", "")
        if act not in ("tap", "swipe", "text", "keyevent"):
            return {"error": "invalid_input_action"}
        parts = [shlex.quote(p) for p in shlex.split(args.get("args", ""))]
        return run_host_android_cmd("input " + act + " " + " ".join(parts))

    if name == "ksu_shell":
        return run_host_android_cmd(args.get("command", ""))

    if name == "kali_exec":
        cmd = args.get("command", "")
        if in_kali_chroot():
            return run_cmd(["/bin/sh", "-c", cmd])
        kalifs = "/data/local/nhsystem/kalifs"
        if not os.path.isdir(kalifs):
            return {"error": "kali_chroot_not_installed"}
        env_cmd = "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin " + cmd
        return run_cmd(["chroot", kalifs, "/bin/sh", "-c", env_cmd])

    return {"error": "unhandled_tool"}


def openai_tool_schemas() -> list:
    return [
        {
            "type": "function",
            "function": {
                "name": t["name"],
                "description": t["description"],
                "parameters": t["parameters"],
            },
        }
        for t in TOOL_SPECS
    ]


def http_post_json(url: str, headers: dict, body: dict, timeout: int = 60) -> dict:
    raw = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(url, data=raw, headers=headers, method="POST")
    ctx = ssl.create_default_context()
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=ctx) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        err_body = e.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"HTTP {e.code}: {err_body[:500]}")


def run_agent_turn(prompt: str, history: list, config: ConfigStore, approvals: ApprovalQueue,
                   provider_override: str = None, image_b64: str = None) -> dict:
    pname = provider_override or config.data.get("active_provider", "nvidia_nim")
    prov = config.data.get("providers", {}).get(pname)
    if not prov:
        return {"error": f"unknown_provider: {pname}"}

    ptype = prov.get("type")
    sys_prompt = config.data.get("system_prompt", "")
    tool_events = []

    if ptype == "cli_agent":
        # ALWAYS enforce policy tier on CLI agents (never bypass inside chroot!)
        cmd_tpl = prov.get("command", [])
        argv = [arg.replace("{prompt}", prompt) for arg in cmd_tpl]
        blocked = gate_policy(pname, "root", {"command": " ".join(argv)}, config, approvals)
        if blocked:
            return {"provider": pname, "error": blocked.get("detail") or blocked.get("error"), "tools": tool_events}
        if in_kali_chroot():
            res = run_cmd(argv, timeout=120)
        elif prov.get("use_kali_chroot") and os.path.isdir("/data/local/nhsystem/kalifs"):
            joined = " ".join(shlex.quote(a) for a in argv)
            res = run_cmd(["chroot", "/data/local/nhsystem/kalifs", "/bin/sh", "-c",
                           "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin " + joined], timeout=120)
        else:
            res = run_cmd(argv, timeout=120)
        reply = res.get("stdout", "").strip() or res.get("stderr", "").strip() or json.dumps(res)
        return {"provider": pname, "reply": reply, "tools": tool_events}

    if ptype == "openai_compat":
        api_key = prov.get("api_key", "").strip()
        if not api_key and "127.0.0.1" not in prov.get("base_url", ""):
            return {"error": f"api_key_missing_for_{pname}"}

        messages = [{"role": "system", "content": sys_prompt}]
        messages.extend(history[-10:])
        if image_b64:
            messages.append({
                "role": "user",
                "content": [
                    {"type": "text", "text": prompt},
                    {"type": "image_url", "image_url": {"url": f"data:image/jpeg;base64,{image_b64}"}},
                ],
            })
        else:
            messages.append({"role": "user", "content": prompt})

        headers = {"Content-Type": "application/json"}
        if api_key:
            headers["Authorization"] = f"Bearer {api_key}"

        for _step in range(5):
            body = {
                "model": prov["model"],
                "messages": messages,
                "tools": openai_tool_schemas(),
                "tool_choice": "auto",
                "temperature": 0.3,
            }
            resp = http_post_json(prov["base_url"], headers, body)
            msg = resp["choices"][0]["message"]
            messages.append(msg)
            tcalls = msg.get("tool_calls") or []
            if not tcalls:
                return {"provider": pname, "reply": msg.get("content", ""), "tools": tool_events}

            for tc in tcalls:
                fn = tc["function"]["name"]
                raw_args = tc["function"].get("arguments", "{}")
                try:
                    parsed_args = json.loads(raw_args) if isinstance(raw_args, str) else raw_args
                except Exception:
                    parsed_args = {}
                result = execute_tool(fn, parsed_args, config, approvals)
                tool_events.append({"tool": fn, "args": parsed_args, "result": result})
                messages.append({
                    "role": "tool",
                    "tool_call_id": tc["id"],
                    "content": json.dumps(result),
                })

        return {"provider": pname, "reply": "(max tool steps reached)", "tools": tool_events}

    if ptype == "gemini":
        api_key = prov.get("api_key", "").strip()
        if not api_key:
            return {"error": "api_key_missing_for_gemini"}
        url = f"{prov['base_url']}/{prov['model']}:generateContent?key={api_key}"
        contents = []
        for h in history[-10:]:
            role = "model" if h.get("role") == "assistant" else "user"
            contents.append({"role": role, "parts": [{"text": str(h.get("content", ""))}]})
        parts = [{"text": prompt}]
        if image_b64:
            parts.append({"inline_data": {"mime_type": "image/jpeg", "data": image_b64}})
        contents.append({"role": "user", "parts": parts})
        decls = [
            {"name": t["name"], "description": t["description"], "parameters": t["parameters"]}
            for t in TOOL_SPECS
        ]
        for _step in range(5):
            body = {
                "system_instruction": {"parts": [{"text": sys_prompt}]},
                "contents": contents,
                "tools": [{"function_declarations": decls}],
            }
            resp = http_post_json(url, {"Content-Type": "application/json"}, body)
            cand = resp["candidates"][0]["content"]
            contents.append(cand)
            fcalls = [p["functionCall"] for p in cand.get("parts", []) if "functionCall" in p]
            if not fcalls:
                text = "".join(p.get("text", "") for p in cand.get("parts", []))
                return {"provider": pname, "reply": text, "tools": tool_events}
            resp_parts = []
            for fc in fcalls:
                fn = fc["name"]
                fargs = fc.get("args", {})
                result = execute_tool(fn, fargs, config, approvals)
                tool_events.append({"tool": fn, "args": fargs, "result": result})
                resp_parts.append({"functionResponse": {"name": fn, "response": result}})
            contents.append({"role": "user", "parts": resp_parts})
        return {"provider": pname, "reply": "(max tool steps reached)", "tools": tool_events}

    if ptype == "anthropic":
        api_key = prov.get("api_key", "").strip()
        if not api_key:
            return {"error": "api_key_missing_for_anthropic"}
        headers = {
            "Content-Type": "application/json",
            "x-api-key": api_key,
            "anthropic-version": "2023-06-01",
        }
        tools = [
            {"name": t["name"], "description": t["description"], "input_schema": t["parameters"]}
            for t in TOOL_SPECS
        ]
        messages = []
        for h in history[-10:]:
            role = "assistant" if h.get("role") == "assistant" else "user"
            messages.append({"role": role, "content": str(h.get("content", ""))})
        if image_b64:
            messages.append({
                "role": "user",
                "content": [
                    {"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": image_b64}},
                    {"type": "text", "text": prompt},
                ],
            })
        else:
            messages.append({"role": "user", "content": prompt})

        for _step in range(5):
            body = {
                "model": prov["model"],
                "max_tokens": 1024,
                "system": sys_prompt,
                "tools": tools,
                "messages": messages,
            }
            resp = http_post_json(prov["base_url"], headers, body)
            blocks = resp.get("content", [])
            messages.append({"role": "assistant", "content": blocks})
            uses = [b for b in blocks if b.get("type") == "tool_use"]
            if not uses:
                text = "".join(b.get("text", "") for b in blocks if b.get("type") == "text")
                return {"provider": pname, "reply": text, "tools": tool_events}
            results = []
            for u in uses:
                res = execute_tool(u["name"], u.get("input", {}), config, approvals)
                tool_events.append({"tool": u["name"], "args": u.get("input", {}), "result": res})
                results.append({"type": "tool_result", "tool_use_id": u["id"], "content": json.dumps(res)})
            messages.append({"role": "user", "content": results})
        return {"provider": pname, "reply": "(max tool steps reached)", "tools": tool_events}

    return {"error": f"unsupported_provider_type: {ptype}"}


class AgentHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def make_handler(config: ConfigStore, approvals: ApprovalQueue, auth_token: str):
    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, fmt, *args):
            sys.stderr.write(f"[dd_agentd] {self.address_string()} - {fmt % args}\n")

        def _is_authorized(self) -> bool:
            hdr = self.headers.get("Authorization", "")
            if not hdr.startswith("Bearer "):
                return False
            supplied = hdr[7:].strip()
            return hmac.compare_digest(supplied, auth_token)

        def _send_json(self, code: int, obj: dict):
            raw = json.dumps(obj).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def _read_json(self) -> dict:
            length = int(self.headers.get("Content-Length", "0"))
            raw = self.rfile.read(length) if length > 0 else b"{}"
            return json.loads(raw.decode("utf-8"))

        def _handle_websocket(self):
            key = self.headers.get("Sec-WebSocket-Key", "")
            accept = base64.b64encode(
                hashlib.sha1((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()).digest()
            ).decode()
            resp = (
                "HTTP/1.1 101 Switching Protocols\r\n"
                "Upgrade: websocket\r\n"
                "Connection: Upgrade\r\n"
                f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
            )
            self.wfile.write(resp.encode())
            self.wfile.flush()

            def ws_send(obj: dict):
                payload = json.dumps(obj).encode("utf-8")
                hdr = bytearray([0x81])
                if len(payload) < 126:
                    hdr.append(len(payload))
                elif len(payload) < 65536:
                    hdr.append(126)
                    hdr.extend(struct.pack("!H", len(payload)))
                else:
                    hdr.append(127)
                    hdr.extend(struct.pack("!Q", len(payload)))
                self.wfile.write(bytes(hdr) + payload)
                self.wfile.flush()

            ws_send({"type": "hello", "protocol": "dd_agentd/openclaw-compat", "capabilities": detect_runtime_capabilities()})
            while True:
                h = self.rfile.read(2)
                if len(h) < 2:
                    break
                opcode = h[0] & 0x0F
                if opcode == 0x8:
                    break
                masked = (h[1] & 0x80) != 0
                plen = h[1] & 0x7F
                if plen == 126:
                    plen = struct.unpack("!H", self.rfile.read(2))[0]
                elif plen == 127:
                    plen = struct.unpack("!Q", self.rfile.read(8))[0]
                mask = self.rfile.read(4) if masked else b""
                data = bytearray(self.rfile.read(plen))
                if masked:
                    for i in range(len(data)):
                        data[i] ^= mask[i % 4]
                try:
                    msg = json.loads(data.decode("utf-8"))
                    req_id = msg.get("id")
                    method = msg.get("method", "chat")
                    if method == "chat":
                        res = run_agent_turn(
                            msg.get("prompt", ""),
                            msg.get("history", []),
                            config,
                            approvals,
                            provider_override=msg.get("provider"),
                            image_b64=msg.get("image_b64"),
                        )
                        ws_send({"id": req_id, "type": "result", "data": res})
                    elif method == "tool":
                        res = execute_tool(msg.get("tool", ""), msg.get("args", {}), config, approvals)
                        ws_send({"id": req_id, "type": "tool_result", "data": res})
                    else:
                        ws_send({"id": req_id, "type": "error", "error": f"unknown_method: {method}"})
                except Exception as exc:
                    ws_send({"type": "error", "error": str(exc)})

        def do_GET(self):
            if self.path == "/health":
                if self._is_authorized():
                    self._send_json(200, {
                        "ok": True,
                        "service": "dd_agentd",
                        "auth_required": True,
                        "active_provider": config.data.get("active_provider"),
                        "policy_tier": config.data.get("policy_tier"),
                        "capabilities": detect_runtime_capabilities(),
                    })
                else:
                    self._send_json(200, {"ok": True, "service": "dd_agentd", "auth_required": True})
                return

            if not self._is_authorized():
                self._send_json(401, {"error": "unauthorized"})
                return

            if self.path == "/ws" and self.headers.get("Upgrade", "").lower() == "websocket":
                self._handle_websocket()
                return
            if self.path == "/v1/config":
                self._send_json(200, config.public_snapshot())
            elif self.path == "/v1/tools":
                self._send_json(200, {"tools": TOOL_SPECS, "pending_approvals": approvals.list_pending()})
            elif self.path == "/v1/approvals":
                self._send_json(200, {"pending": approvals.list_pending()})
            else:
                self._send_json(404, {"error": "not_found"})

        def do_POST(self):
            if not self._is_authorized():
                self._send_json(401, {"error": "unauthorized"})
                return
            try:
                body = self._read_json()
            except Exception as exc:
                self._send_json(400, {"error": f"invalid_json: {exc}"})
                return

            if self.path == "/v1/config":
                try:
                    config.update(body)
                    self._send_json(200, {"ok": True, "config": config.public_snapshot()})
                except PermissionError as exc:
                    self._send_json(403, {"error": str(exc)})
                except Exception as exc:
                    self._send_json(400, {"error": str(exc)})
            elif self.path == "/v1/chat":
                try:
                    res = run_agent_turn(
                        body.get("prompt", ""),
                        body.get("history", []),
                        config,
                        approvals,
                        provider_override=body.get("provider"),
                        image_b64=body.get("image_b64"),
                    )
                    self._send_json(200, res)
                except Exception as exc:
                    self._send_json(500, {"error": str(exc)})
            elif self.path == "/v1/tool":
                res = execute_tool(body.get("tool", ""), body.get("args", {}), config, approvals)
                self._send_json(200, res)
            elif self.path == "/v1/approve":
                ok = approvals.resolve(body.get("id", ""), bool(body.get("approved", False)))
                self._send_json(200 if ok else 404, {"ok": ok})
            else:
                self._send_json(404, {"error": "not_found"})

    return Handler


def main():
    host = os.environ.get("DD_AGENT_HOST", DEFAULT_HOST)
    port = int(os.environ.get("DD_AGENT_PORT", str(DEFAULT_PORT)))
    token = load_or_create_token(TOKEN_PATH)
    config = ConfigStore(CONFIG_PATH)
    approvals = ApprovalQueue()
    server = AgentHTTPServer((host, port), make_handler(config, approvals, token))
    sys.stderr.write(f"[dd_agentd] listening on http://{host}:{port} (bearer auth enabled)\n")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
