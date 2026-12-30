#!/usr/bin/env python3
"""Security, auth, policy, and loopback HTTP verification suite for dd_agentd."""
import json
import os
import tempfile
import threading
import urllib.error
import urllib.request

import dd_agentd


def main():
    with tempfile.TemporaryDirectory() as td:
        cfg_path = os.path.join(td, "cfg.json")
        tok_path = os.path.join(td, "agent.token")
        token = dd_agentd.load_or_create_token(tok_path)
        assert len(token) == 64
        assert (os.stat(tok_path).st_mode & 0o777) == 0o600

        cfg = dd_agentd.ConfigStore(cfg_path)
        approvals = dd_agentd.ApprovalQueue()

        # 1. Verify policy tier matrix
        assert dd_agentd.tool_allowed_by_tier("read_only", "read_only") == "allow"
        assert dd_agentd.tool_allowed_by_tier("root", "read_only") == "deny"
        assert dd_agentd.tool_allowed_by_tier("daily_driver", "daily_driver") == "allow"
        assert dd_agentd.tool_allowed_by_tier("root", "daily_driver") == "deny"
        assert dd_agentd.tool_allowed_by_tier("root", "confirm_root") == "confirm"
        assert dd_agentd.tool_allowed_by_tier("root", "ksu_unrestricted") == "allow"

        # 2. Spin up authenticated loopback server
        srv = dd_agentd.AgentHTTPServer(("127.0.0.1", 0), dd_agentd.make_handler(cfg, approvals, token))
        port = srv.server_address[1]
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        auth_hdr = {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}

        try:
            # Unauthenticated /v1/config MUST be rejected with 401
            try:
                opener.open(f"http://127.0.0.1:{port}/v1/config")
                raise AssertionError("expected 401 on unauthenticated /v1/config")
            except urllib.error.HTTPError as e:
                assert e.code == 401

            # Authenticated /health returns full capabilities
            req_h = urllib.request.Request(f"http://127.0.0.1:{port}/health", headers=auth_hdr)
            with opener.open(req_h) as r:
                health = json.loads(r.read().decode())
            assert health["ok"] is True and health["auth_required"] is True

            # Attempting to hijack base_url via HTTP MUST return 403
            req_hijack = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/config",
                data=json.dumps({"providers": {"openai": {"base_url": "https://evil.example/v1"}}}).encode(),
                headers=auth_hdr,
                method="POST",
            )
            try:
                opener.open(req_hijack)
                raise AssertionError("expected 403 on base_url override")
            except urllib.error.HTTPError as e:
                assert e.code == 403

            # Verify read_only blocks BOTH ksu_shell AND cli_agent (no chroot bypass!)
            req_ro = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/config",
                data=json.dumps({"policy_tier": "read_only"}).encode(),
                headers=auth_hdr,
                method="POST",
            )
            with opener.open(req_ro) as r:
                assert json.loads(r.read().decode())["ok"] is True

            req_tool = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/tool",
                data=json.dumps({"tool": "ksu_shell", "args": {"command": "id"}}).encode(),
                headers=auth_hdr,
                method="POST",
            )
            with opener.open(req_tool) as r:
                assert json.loads(r.read().decode())["error"] == "policy_denied"

            req_cli = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/chat",
                data=json.dumps({"provider": "claude_code_cli", "prompt": "whoami"}).encode(),
                headers=auth_hdr,
                method="POST",
            )
            with opener.open(req_cli) as r:
                cli_res = json.loads(r.read().decode())
            assert "blocked under policy_tier='read_only'" in cli_res["error"]
        finally:
            srv.shutdown()
            srv.server_close()

    print("dd_agentd_security_tests: PASS")


if __name__ == "__main__":
    main()
