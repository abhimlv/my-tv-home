"""Private phone-camera watcher for TV development.

The phone opens an HTTPS page (via a temporary Cloudflare quick tunnel), pairs
with a single-use secret, and uploads compressed stills of the TV screen.
Frames are only ever written to a local private folder; nothing serves them
back over the network.

Inspired by victaphu/glass-home-samsung-tv tools/phonecam.py (idea only;
rewritten with pairing, sessions, freshness epochs, and cleanup).

Subcommands:
  serve            start server + tunnel, write pairing QR, run until Ctrl+C / stop
  wait [--settle S] [--timeout T]
                   bump the epoch after S seconds, then wait for a frame captured
                   after that; prints the frame path
  status           print latest frame metadata and age
  sharp on|off     ask the phone for higher-resolution frames
  stop             revoke the session, stop tunnel and server, delete frames
"""
from __future__ import annotations

import argparse
import http.server
import json
import os
import re
import secrets
import shutil
import signal
import subprocess
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
STATE = Path(os.environ.get("PHONECAM_DIR", HERE.parents[1] / "private" / "cam"))
LATEST_JPG = STATE / "latest.jpg"
LATEST_META = STATE / "latest.json"
CONTROL = STATE / "control.json"   # {"epoch": int, "sharp": bool}
PIDFILE = STATE / "server.pid"
QR_PNG = STATE / "pair-qr.png"
PORT = 8765
PAIR_TTL = 600          # seconds a pairing secret is valid
SESSION_TTL = 3 * 3600  # seconds a phone session is valid
MAX_FRAME = 2_500_000   # bytes


def read_json(p: Path, default):
    try:
        return json.loads(p.read_text())
    except Exception:
        return default


def write_json(p: Path, data) -> None:
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(data))
    os.replace(tmp, p)


class State:
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.pair_secret: str | None = secrets.token_urlsafe(24)
        self.pair_expires = time.time() + PAIR_TTL
        self.session: str | None = None
        self.session_expires = 0.0
        self.server_seq = 0
        self.last_heartbeat = 0.0
        self.phone_state = "waiting for pairing"


S = State()
PAGE = (HERE / "page.html").read_text(encoding="utf-8")


class Handler(http.server.BaseHTTPRequestHandler):
    server_version = "cam"
    sys_version = ""

    def log_message(self, fmt, *args):  # no URLs/secrets in logs
        pass

    def _send(self, code: int, body: bytes = b"", ctype: str = "application/json", extra=None):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header(
            "Content-Security-Policy",
            "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; "
            "connect-src 'self'; img-src 'self' blob: data:; media-src 'self' blob: mediastream:",
        )
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if body:
            self.wfile.write(body)

    def _session_ok(self) -> bool:
        cookie = self.headers.get("Cookie", "")
        m = re.search(r"(?:^|;\s*)sid=([A-Za-z0-9_\-]+)", cookie)
        with S.lock:
            return bool(
                m and S.session and secrets.compare_digest(m.group(1), S.session)
                and time.time() < S.session_expires
            )

    def _state_changing_ok(self) -> bool:
        # CSRF defence in addition to SameSite=Strict: require a custom header
        return self.headers.get("X-Cam") == "1"

    def _reply_control(self) -> None:
        c = read_json(CONTROL, {"epoch": 0, "sharp": False})
        self._send(200, json.dumps({"ok": True, "epoch": c["epoch"], "sharp": c["sharp"]}).encode())

    def do_GET(self):
        if self.path in ("/", "/index.html"):
            self._send(200, PAGE.encode(), "text/html; charset=utf-8")
        else:
            self._send(404)

    def do_POST(self):
        if not self._state_changing_ok():
            return self._send(403)
        n = int(self.headers.get("Content-Length", "0") or 0)
        if n > MAX_FRAME:
            return self._send(413)
        body = self.rfile.read(n) if n else b""

        if self.path == "/pair":
            try:
                token = json.loads(body)["token"]
            except Exception:
                return self._send(400)
            with S.lock:
                valid = (
                    S.pair_secret is not None and time.time() < S.pair_expires
                    and secrets.compare_digest(str(token), S.pair_secret)
                )
                if not valid:
                    return self._send(403, b'{"ok":false,"error":"pairing code invalid or expired"}')
                S.pair_secret = None  # single use
                S.session = secrets.token_urlsafe(32)
                S.session_expires = time.time() + SESSION_TTL
                S.phone_state = "paired"
                sid = S.session
            cookie = f"sid={sid}; HttpOnly; Secure; SameSite=Strict; Path=/; Max-Age={SESSION_TTL}"
            print("[phonecam] phone paired", flush=True)
            return self._send(200, b'{"ok":true}', extra={"Set-Cookie": cookie})

        if not self._session_ok():
            return self._send(401)

        if self.path == "/frame":
            if not body.startswith(b"\xff\xd8"):
                return self._send(400)
            try:
                epoch_seen = int(self.headers.get("X-Epoch-At-Capture", "-1"))
                client_seq = int(self.headers.get("X-Seq", "-1"))
                w = int(self.headers.get("X-Width", "0"))
            except ValueError:
                return self._send(400)
            with S.lock:
                S.server_seq += 1
                seq = S.server_seq
                S.last_heartbeat = time.time()
                S.phone_state = "streaming"
            tmp = LATEST_JPG.with_suffix(".tmp")
            tmp.write_bytes(body)
            os.replace(tmp, LATEST_JPG)
            write_json(LATEST_META, {
                "server_seq": seq, "client_seq": client_seq, "epoch_at_capture": epoch_seen,
                "received": time.time(), "bytes": len(body), "width": w,
            })
            return self._reply_control()

        if self.path == "/heartbeat":
            try:
                info = json.loads(body or b"{}")
            except Exception:
                info = {}
            with S.lock:
                S.last_heartbeat = time.time()
                S.phone_state = str(info.get("state", "unknown"))[:40]
            return self._reply_control()

        if self.path == "/stop":
            with S.lock:
                S.session = None
                S.phone_state = "stopped by phone"
            print("[phonecam] phone stopped camera; session revoked", flush=True)
            return self._send(200, b'{"ok":true}', extra={"Set-Cookie": "sid=; Max-Age=0; Path=/; Secure; HttpOnly"})

        self._send(404)


def start_tunnel() -> tuple[subprocess.Popen, str]:
    exe = shutil.which("cloudflared") or str(
        Path(os.environ.get("ProgramFiles(x86)", "")) / "cloudflared" / "cloudflared.exe")
    proc = subprocess.Popen(
        [exe, "tunnel", "--no-autoupdate", "--url", f"http://127.0.0.1:{PORT}"],
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
    )
    url = None
    deadline = time.time() + 60
    while time.time() < deadline:
        line = proc.stdout.readline()
        m = re.search(r"https://[a-z0-9\-]+\.trycloudflare\.com", line or "")
        if m:
            url = m.group(0)
            break
    if not url:
        proc.kill()
        sys.exit("cloudflared did not report a tunnel URL")
    threading.Thread(target=lambda: [None for _ in proc.stdout], daemon=True).start()
    return proc, url


def cleanup_files() -> None:
    for p in (LATEST_JPG, LATEST_META, QR_PNG, PIDFILE, CONTROL):
        p.unlink(missing_ok=True)


def cmd_serve(args) -> None:
    STATE.mkdir(parents=True, exist_ok=True)
    write_json(CONTROL, {"epoch": 0, "sharp": False})
    PIDFILE.write_text(str(os.getpid()))
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    tunnel, url = start_tunnel()
    pair_url = f"{url}/#p={S.pair_secret}"
    import qrcode  # local venv dependency
    qrcode.make(pair_url).save(QR_PNG)
    print(f"[phonecam] tunnel up; QR written to {QR_PNG} (valid {PAIR_TTL // 60} min, single use)", flush=True)
    if os.name == "nt" and not args.no_open:
        os.startfile(QR_PNG)  # show QR on the laptop screen

    stop = threading.Event()
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    try:
        while not stop.is_set():
            if (STATE / "stop.request").exists():
                break
            stop.wait(1)
    finally:
        with S.lock:
            S.session = None
            S.pair_secret = None
        tunnel.terminate()
        try:
            tunnel.wait(10)
        except subprocess.TimeoutExpired:
            tunnel.kill()
        httpd.shutdown()
        (STATE / "stop.request").unlink(missing_ok=True)
        cleanup_files()
        print("[phonecam] stopped: session revoked, tunnel closed, frames deleted", flush=True)


def cmd_wait(args) -> None:
    time.sleep(args.settle)
    c = read_json(CONTROL, {"epoch": 0, "sharp": False})
    c["epoch"] += 1
    write_json(CONTROL, c)
    target = c["epoch"]
    deadline = time.time() + args.timeout
    while time.time() < deadline:
        m = read_json(LATEST_META, None)
        if m and m["epoch_at_capture"] >= target:
            dst = STATE / f"frame-{m['server_seq']}.jpg"
            shutil.copyfile(LATEST_JPG, dst)
            # keep only a tiny buffer of copies
            for old in sorted(STATE.glob("frame-*.jpg"), key=lambda p: p.stat().st_mtime)[:-3]:
                old.unlink(missing_ok=True)
            print(json.dumps({"frame": str(dst), **m, "age_s": round(time.time() - m["received"], 1)}))
            return
        time.sleep(0.3)
    print(json.dumps({"error": "no fresh frame", "epoch": target, "latest": read_json(LATEST_META, None)}))
    sys.exit(2)


def cmd_status(args) -> None:
    m = read_json(LATEST_META, None)
    if not m:
        print("no frames yet")
        return
    print(json.dumps({**m, "age_s": round(time.time() - m["received"], 1), "control": read_json(CONTROL, {})}))


def cmd_sharp(args) -> None:
    c = read_json(CONTROL, {"epoch": 0, "sharp": False})
    c["sharp"] = args.mode == "on"
    write_json(CONTROL, c)
    print(f"sharp={c['sharp']}")


def cmd_stop(args) -> None:
    STATE.mkdir(parents=True, exist_ok=True)
    (STATE / "stop.request").write_text("1")
    print("stop requested")


def main() -> None:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("serve"); s.add_argument("--no-open", action="store_true"); s.set_defaults(f=cmd_serve)
    w = sub.add_parser("wait"); w.add_argument("--settle", type=float, default=2.0)
    w.add_argument("--timeout", type=float, default=30.0); w.set_defaults(f=cmd_wait)
    sub.add_parser("status").set_defaults(f=cmd_status)
    sh = sub.add_parser("sharp"); sh.add_argument("mode", choices=["on", "off"]); sh.set_defaults(f=cmd_sharp)
    sub.add_parser("stop").set_defaults(f=cmd_stop)
    a = ap.parse_args()
    a.f(a)


if __name__ == "__main__":
    main()
