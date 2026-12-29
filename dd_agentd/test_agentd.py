#!/usr/bin/env python3
"""Unit & loopback HTTP verification suite for dd_agentd."""
import json
import os
import tempfile
import threading
import urllib.request

import dd_agentd


def main():
    with tempfile.TemporaryDirectory() as td:
        cfg_path = os.path.join(td, "cfg.json")
        cfg = dd_agentd.ConfigStore(cfg_path)
        approvals = dd_agentd.ApprovalQueue()

        # 1. Verify policy tier enforcement
        assert dd_agentd.tool_allowed_by_tier("read_only", "read_only") == "allow"
        assert dd_agentd.tool_allowed_by_tier("root", "read_only") == "deny"
        assert dd_agentd.tool_allowed_by_tier("daily_driver", "daily_driver") == "allow"
        assert dd_agentd.tool_allowed_by_tier("root", "daily_driver") == "deny"
        assert dd_agentd.tool_allowed_by_tier("root", "confirm_root") == "confirm"
        assert dd_agentd.tool_allowed_by_tier("root", "ksu_unrestricted") == "allow"

        # 2. Spin up loopback server on ephemeral port and verify endpoints
        srv = dd_agentd.AgentHTTPServer(("127.0.0.1", 0), dd_agentd.make_handler(cfg, approvals))
        port = srv.server_address[1]
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()

        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        try:
            with opener.open(f"http://127.0.0.1:{port}/health") as r:
                health = json.loads(r.read().decode())
            assert health["ok"] is True
            assert health["active_provider"] == "nvidia_nim"

            # Verify read_only blocks ksu_shell via HTTP
            req = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/config",
                data=json.dumps({"policy_tier": "read_only"}).encode(),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with opener.open(req) as r:
                assert json.loads(r.read().decode())["ok"] is True

            req2 = urllib.request.Request(
                f"http://127.0.0.1:{port}/v1/tool",
                data=json.dumps({"tool": "ksu_shell", "args": {"command": "id"}}).encode(),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with opener.open(req2) as r:
                res = json.loads(r.read().decode())
            assert res["error"] == "policy_denied"
        finally:
            srv.shutdown()
            srv.server_close()

    print("dd_agentd_tests: PASS")


if __name__ == "__main__":
    main()
