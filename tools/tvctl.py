"""Small ADB helper for the TV: screenshots and remote keys.

Usage:
  tvctl.py shot [out.png]          screenshot (vendor debug text stripped)
  tvctl.py key HOME|BACK|UP|...    send one key event
  tvctl.py top                     print the resumed activity
Set TV_SERIAL (e.g. 192.168.x.x:5555) in the environment.
"""
import os
import subprocess
import sys
from pathlib import Path

SERIAL = os.environ.get("TV_SERIAL")
OUT_DIR = Path(__file__).resolve().parents[1] / "private" / "shots"


def adb(*args: str, binary: bool = False):
    if not SERIAL:
        sys.exit("set TV_SERIAL")
    r = subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, timeout=30)
    return r.stdout if binary else r.stdout.decode(errors="replace")


def shot(out: str | None = None) -> Path:
    data = adb("exec-out", "screencap", "-p", binary=True)
    i = data.find(b"\x89PNG")
    if i < 0:
        sys.exit("no PNG in screencap output")
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    p = Path(out) if out else OUT_DIR / "latest.png"
    p.write_bytes(data[i:])
    return p


def main() -> None:
    cmd = sys.argv[1]
    if cmd == "shot":
        print(shot(sys.argv[2] if len(sys.argv) > 2 else None))
    elif cmd == "key":
        for k in sys.argv[2:]:
            adb("shell", "input", "keyevent", "KEYCODE_" + k.upper())
    elif cmd == "top":
        out = adb("shell", "dumpsys activity activities | grep -m1 mResumedActivity")
        print(out.strip())
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main()
