"""Smoke test against the actual Windows console build of AliceIsWatching Host v2.0.
No access to any existing project or live :50100."""
import base64
import hashlib
import http.client
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.parse
import uuid
from pathlib import Path


def req_raw(port, method, path, body=None, headers=None, expected=200):
    con = http.client.HTTPConnection("127.0.0.1", port, timeout=6)
    try:
        hdrs = dict(headers or {})
        raw = None
        if body is not None:
            raw = body.encode("utf-8") if isinstance(body, str) else body
            hdrs.setdefault("Content-Type", "application/json")
        con.request(method, path, raw, hdrs)
        res = con.getresponse()
        data = res.read()
        assert res.status == expected, (method, path, res.status, expected, data.decode("utf-8", "replace"))
        return (json.loads(data) if data else None, res.headers)
    finally:
        con.close()


def read_pair_uri(p):
    uri = None
    for _ in range(120):
        line = p.stdout.readline()
        if not line:
            break
        text = line.decode("utf-8", "replace").strip()
        if text.startswith("PAIR_URI "):
            uri = text[len("PAIR_URI "):].strip()
            break
    assert uri and uri.startswith("alicewatch://pair?"), f"No PAIR_URI from host process (got {uri!r})"
    return uri


def canonical_path_and_query(path_and_query):
    parsed = urllib.parse.urlsplit(path_and_query)
    if not parsed.query:
        return parsed.path
    pairs = urllib.parse.parse_qsl(parsed.query, keep_blank_values=True)
    pairs.sort(key=lambda kv: (kv[0], kv[1]))
    return parsed.path + "?" + urllib.parse.urlencode(pairs)


def sign_v2_ed25519(priv_key, device_id, method, path_and_query, body_bytes=b""):
    ts = str(int(time.time()))
    nonce = base64.urlsafe_b64encode(os.urandom(16)).rstrip(b"=").decode("ascii")
    body_hash = hashlib.sha256(body_bytes).hexdigest()
    canon = f"alicewatch-req-v2\n{method.upper()}\n{canonical_path_and_query(path_and_query)}\n{ts}\n{nonce}\n{body_hash}"
    sig = priv_key.sign(canon.encode("utf-8"))
    return {
        "X-AW-Device-Id": device_id,
        "X-AW-Timestamp": ts,
        "X-AW-Nonce": nonce,
        "X-AW-Body-SHA256": body_hash,
        "X-AW-Signature": base64.urlsafe_b64encode(sig).rstrip(b"=").decode("ascii"),
    }


def make_ed25519_keypair():
    try:
        from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
        from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat
        priv = Ed25519PrivateKey.generate()
        pub_raw = priv.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)
        return priv, base64.urlsafe_b64encode(pub_raw).rstrip(b"=").decode("ascii")
    except ImportError:
        return None, None


def run_v2_smoke(exe):
    root = Path(tempfile.mkdtemp(prefix="alice-v2-smoke-", dir=Path.cwd()))
    try:
        host_bin = root / exe.name
        shutil.copyfile(exe, host_bin)
        data_dir = root / "alice-data"
        port = 47921

        env = dict(
            os.environ,
            HOME=str(root),
            USERPROFILE=str(root),
            LOCALAPPDATA=str(root),
            CODEX_HOME=str(root / "custom-codex"),
            DSH_HOME=str(root / "custom-dsh"),
            ALICE_WATCHING_HOME=str(data_dir),
            ALICE_WATCHING_LISTEN=f"127.0.0.1:{port}",
        )

        # Create synthetic 3-agent history fixtures
        codex_log = root / ".codex/sessions/2026/12/25/rollout-v2.jsonl"
        gid = str(uuid.uuid4())
        ag_dir = root / ".gemini/antigravity/brain" / gid
        ag_log = ag_dir / ".system_generated/logs/transcript.jsonl"
        dsh_log = root / "custom-dsh/sessions/bucket/s1/session.v4.jsonl"

        def write_jsonl(path, *rows):
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("a", encoding="utf-8") as f:
                for row in rows:
                    f.write(json.dumps(row, ensure_ascii=False) + "\n")

        write_jsonl(
            codex_log,
            {"type": "session_meta", "payload": {"id": str(uuid.uuid4()), "cwd": str(root)}},
            {"type": "event_msg", "payload": {"type": "user_message", "message": "v2 自动发现 Codex"}},
            {"type": "event_msg", "payload": {"type": "agent_message", "message": "Codex 回答就绪"}},
        )
        write_jsonl(
            ag_log,
            {"source": "USER_EXPLICIT", "type": "USER_INPUT", "status": "DONE", "content": "AG 任务检查"},
            {"source": "MODEL", "type": "PLANNER_RESPONSE", "status": "DONE", "content": "AG 成果已生成"},
        )
        (ag_dir / "task.md").write_text("# Task\n- [ ] Smoke check\n", encoding="utf-8")
        write_jsonl(
            dsh_log,
            {"type": "session", "version": 4, "id": "dsh-smoke-1", "cwd": str(root)},
            {
                "type": "user/message",
                "time": 1766700001000,
                "data": {"turn": 1, "role": "user", "source": {"kind": "user"}, "content": [{"type": "text", "text": "DSH 冒烟检查"}]},
            },
        )

        # 1. --inventory must discover all 3 sessions cleanly without printing pairing secrets
        inv_out = subprocess.check_output([str(host_bin), "--inventory"], cwd=root, env=env, timeout=8).decode("utf-8")
        assert "合计 3 条" in inv_out and "PAIR_URI" not in inv_out, inv_out
        print("PASS: --inventory discovers 3 providers cleanly")

        # 2. Launch v2 Host process
        p = subprocess.Popen(
            [str(host_bin)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            cwd=root,
            env=env,
        )
        try:
            pair_uri = read_pair_uri(p)
            qs = urllib.parse.parse_qs(urllib.parse.urlsplit(pair_uri).query)
            nonce = qs["n"][0]
            fp = qs["fp"][0]
            assert qs["v"][0] == "2" and len(fp) == 64

            # Verify /v2/health is public minimal
            health, hdrs = req_raw(port, "GET", "/v2/health", expected=200)
            assert health == {"protocol": "v2", "ok": True}
            assert hdrs.get("X-AW-Server-Time-Ms")

            # Verify /v1/pair is permanently disabled (410 Gone)
            gone, _ = req_raw(port, "POST", "/v1/pair", body=json.dumps({"code": "123456789012"}), expected=410)
            assert gone["code"] == "v1_pair_disabled"
            print("PASS: /v2/health public minimal + /v1/pair returns 410 Gone")

            # Verify exclusive gateway.lock rejects second process with non-zero exit code!
            p_dup = subprocess.Popen(
                [str(host_bin)],
                stdin=subprocess.DEVNULL,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                cwd=root,
                env=env,
            )
            dup_out, _ = p_dup.communicate(timeout=6)
            assert p_dup.returncode != 0, f"duplicate gateway should exit non-zero, got {p_dup.returncode}"
            assert "gateway.lock" in dup_out.decode("utf-8", "replace"), dup_out
            print(f"PASS: exclusive LockFileEx/flock blocks duplicate gateway launch (exit={p_dup.returncode})")

            # Verify local admin IPC token file exists and works
            admin_token = (data_dir / "admin.token").read_text(encoding="utf-8").strip()
            admin_hdr = {"X-AW-Local-Admin": admin_token}
            machine, _ = req_raw(port, "GET", "/v2/admin/machine", headers=admin_hdr, expected=200)
            assert machine["machineId"] == fp

            # Wait for auto-discovery to index all 3 sessions
            home = None
            for _ in range(40):
                home, _ = req_raw(port, "GET", "/v2/home", headers=admin_hdr, expected=200)
                if len(home.get("sessions", [])) >= 3:
                    break
                time.sleep(0.1)
            assert home and len(home["sessions"]) == 3, home
            agents = {s["agent"] for s in home["sessions"]}
            assert agents == {"codex", "antigravity", "dsh"}, agents
            print("PASS: /v2/home atomic watermarked snapshot discovers all 3 agents")

            # Verify real Ed25519 device pairing + signed requests + replay protection + revoke if cryptography available
            priv, pub_b64 = make_ed25519_keypair()
            if priv is not None:
                pair_req = json.dumps({
                    "nonce": nonce,
                    "deviceName": "SmokePhone",
                    "platform": "android",
                    "keyAlg": "ed25519",
                    "pubKey": pub_b64,
                })
                pair_res, _ = req_raw(port, "POST", "/v2/pair", body=pair_req, expected=200)
                dev_id = pair_res["deviceId"]
                assert pair_res["machineId"] == fp

                # Reusing same nonce -> 409 nonce_used
                req_raw(port, "POST", "/v2/pair", body=pair_req, expected=409)

                # Signed GET /v2/home succeeds
                sig_hdrs = sign_v2_ed25519(priv, dev_id, "GET", "/v2/home")
                dev_home, _ = req_raw(port, "GET", "/v2/home", headers=sig_hdrs, expected=200)
                assert dev_home["watermark"]["machineId"] == fp

                # Replay exact same nonce -> 401 replay_detected
                rep_err, _ = req_raw(port, "GET", "/v2/home", headers=sig_hdrs, expected=401)
                assert rep_err["code"] == "replay_detected"

                # Revoke device via local admin -> immediate 401 device_revoked
                req_raw(port, "DELETE", f"/v2/admin/devices/{dev_id}", headers=admin_hdr, expected=200)
                sig_hdrs2 = sign_v2_ed25519(priv, dev_id, "GET", "/v2/home")
                rev_err, _ = req_raw(port, "GET", "/v2/home", headers=sig_hdrs2, expected=401)
                assert rev_err["code"] == "device_revoked"
                print("PASS: /v2/pair atomic nonce + Ed25519 signed auth + replay reject + revoke")
            else:
                print("INFO: Python cryptography package absent; device signature flow covered by Go tests")

            # Verify session snapshot & artifact read via server-mapped artifactId
            snap, _ = req_raw(port, "GET", f"/v2/sessions/antigravity/{gid}/snapshot", headers=admin_hdr, expected=200)
            assert len(snap["artifacts"]) == 1 and snap["artifacts"][0]["name"] == "task.md"
            art_id = snap["artifacts"][0]["artifactId"]
            art, _ = req_raw(port, "GET", f"/v2/artifacts/{art_id}", headers=admin_hdr, expected=200)
            assert "Smoke check" in art["text"]
            print("PASS: focused session snapshot + server-mapped artifactId read")
        finally:
            if p.poll() is None:
                p.stdin.write(b"q\n")
                p.stdin.flush()
            assert p.wait(timeout=8) == 0

        # 3. Restart Host: persistent identity.json keeps exact same machineId!
        p2 = subprocess.Popen(
            [str(host_bin)],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            cwd=root,
            env=env,
        )
        try:
            pair_uri2 = read_pair_uri(p2)
            fp2 = urllib.parse.parse_qs(urllib.parse.urlsplit(pair_uri2).query)["fp"][0]
            assert fp2 == fp, (fp, fp2)
            print("PASS: restart preserves persistent Ed25519 machineId")
        finally:
            if p2.poll() is None:
                p2.stdin.write(b"q\n")
                p2.stdin.flush()
            assert p2.wait(timeout=8) == 0

        # 4. Fail-closed check: corrupt identity.json -> Host refuses to start and exits non-zero!
        (data_dir / "identity.json").write_text("{corrupt", encoding="utf-8")
        p3 = subprocess.Popen(
            [str(host_bin)],
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            cwd=root,
            env=env,
        )
        out3, _ = p3.communicate(timeout=6)
        assert p3.returncode != 0, f"corrupted identity.json MUST exit non-zero, got {p3.returncode}"
        assert "Fail-Closed" in out3.decode("utf-8", "replace"), out3
        print(f"PASS: corrupted identity.json fails closed with exit={p3.returncode} without regenerating")
    finally:
        shutil.rmtree(root, ignore_errors=True)


if __name__ == "__main__":
    exe = Path(sys.argv[1]).resolve()
    run_v2_smoke(exe)
