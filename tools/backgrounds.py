"""Fetch freely licensed background photos from Wikimedia Commons.

  backgrounds.py discover <Category name> [n]   list candidate landscape files + license
  backgrounds.py build                          download files listed in backgrounds.json,
                                                crop to 1280x720 JPEG into app assets,
                                                write docs/BACKGROUND-CREDITS.md

Only licenses in ALLOWED are accepted; author/license/source are recorded.
"""
import html
import io
import json
import re
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
LIST = ROOT / "tools" / "backgrounds.json"
ASSETS = ROOT / "android" / "app" / "src" / "main" / "assets" / "bg"
CREDITS = ROOT / "docs" / "BACKGROUND-CREDITS.md"
API = "https://en.wikipedia.org/w/api.php"
UA = "my-tv-home-background-fetcher/0.1 (personal non-commercial project)"
ALLOWED = ("cc0", "public domain", "pd", "cc by 4.0", "cc by 3.0", "cc by 2.0",
           "cc by-sa 4.0", "cc by-sa 3.0", "cc by-sa 2.0")


def api(**params):
    params.update(format="json", formatversion="2")
    req = urllib.request.Request(API + "?" + urllib.parse.urlencode(params), headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


def strip(s: str) -> str:
    return html.unescape(re.sub(r"<[^>]+>", "", s or "")).strip()


def info(titles, width=1600):
    d = api(action="query", titles="|".join(titles), prop="imageinfo",
            iiprop="url|size|extmetadata", iiurlwidth=str(width))
    out = []
    for p in d["query"]["pages"]:
        ii = (p.get("imageinfo") or [{}])[0]
        md = ii.get("extmetadata", {})
        lic = strip(md.get("LicenseShortName", {}).get("value", ""))
        out.append({
            "title": p["title"], "w": ii.get("width"), "h": ii.get("height"),
            "thumb": ii.get("thumburl"), "page": ii.get("descriptionurl"),
            "artist": strip(md.get("Artist", {}).get("value", "")),
            "license": lic, "license_url": md.get("LicenseUrl", {}).get("value", ""),
            "desc": strip(md.get("ImageDescription", {}).get("value", ""))[:120],
        })
    return out


def ok_license(lic: str) -> bool:
    l = lic.lower()
    return any(l.startswith(a) for a in ALLOWED)


def discover(cat: str, n: int = 40):
    d = api(action="query", list="categorymembers", cmtitle="Category:" + cat,
            cmtype="file", cmlimit=str(n))
    titles = [m["title"] for m in d["query"]["categorymembers"]]
    rows = []
    for i in range(0, len(titles), 20):
        rows += info(titles[i:i + 20])
    for r in rows:
        if r["w"] and r["h"] and r["w"] / r["h"] >= 1.4 and r["w"] >= 1920 and ok_license(r["license"]):
            print(json.dumps({k: r[k] for k in ("title", "w", "h", "license", "artist", "desc")}, ensure_ascii=False))


def build():
    from PIL import Image, ImageOps
    picks = json.loads(LIST.read_text(encoding="utf-8"))
    ASSETS.mkdir(parents=True, exist_ok=True)
    for old in ASSETS.glob("*.jpg"):
        old.unlink()
    lines = ["# Background credits", "",
             "Photos from Wikimedia Commons, resized/cropped to 1280x720 for this app. "
             "Each remains under its original license; follow the source link for details.", "",
             "| File | Title | Author | License | Source |", "|---|---|---|---|---|"]
    manifest = []
    for pick in picks:
        r = info([pick["title"]])[0]
        need = max(1600, -(-720 * r["w"] // r["h"]) if pick.get("crop") != "center-wide" else 1600)
        if need > 1600:
            r = info([pick["title"]], min(need, 6000))[0]
        if not ok_license(r["license"]):
            print("SKIP (license)", r["title"], r["license"]); continue
        req = urllib.request.Request(r["thumb"], headers={"User-Agent": UA})
        with urllib.request.urlopen(req, timeout=60) as resp:
            im = Image.open(io.BytesIO(resp.read())).convert("RGB")
        im = ImageOps.fit(im, (1280, 720), Image.LANCZOS, centering=(0.5, pick.get("cy", 0.5)))
        name = pick["id"] + ".jpg"
        im.save(ASSETS / name, "JPEG", quality=84, optimize=True, progressive=False)
        manifest.append({"file": name, "name": pick["name"], "credit": f'{pick.get("author") or r["artist"]} · {r["license"]}'})
        lines.append(f'| {name} | {pick["name"]} | {pick.get("author") or r["artist"]} | [{r["license"]}]({r["license_url"]}) | [Commons]({r["page"]}) |')
        print("ok", name, r["license"], r["artist"])
        time.sleep(1)
    (ASSETS / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=1), encoding="utf-8")
    CREDITS.parent.mkdir(parents=True, exist_ok=True)
    CREDITS.write_text("\n".join(lines) + "\n", encoding="utf-8")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    if sys.argv[1] == "discover":
        discover(sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 40)
    else:
        build()
