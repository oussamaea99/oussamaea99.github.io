"""Download free (CC0) 360° photos from Poly Haven and pack them into the app's assets.

Runs on GitHub's build machine. Each photo becomes a 4096x2048 JPEG plus a small thumbnail;
assets/env/list.txt lists "file|thumb|label" per line. Photos that fail are skipped.
"""
import io, json, os, sys, urllib.request
from PIL import Image

OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "env")
UA = {"User-Agent": "ar-browser-app-build/1.0"}
CANDIDATES = [  # Poly Haven id, Arabic label
    ("blouberg_sunrise_2", "شروق البحر"),
    ("venice_sunset", "غروب فينيسيا"),
    ("rogland_clear_night", "ليل النجوم"),
    ("lilienstein", "جبال"),
    ("kloofendal_48d_partly_cloudy", "مرج أخضر"),
    ("symmetrical_garden", "حديقة"),
    ("hotel_room", "غرفة فندق"),
    ("cinema_hall", "صالة سينما"),
    ("theater_02", "مسرح"),
    ("the_sky_is_on_fire", "سماء نارية"),
]
MAX_PHOTOS = 8

def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=120) as r:
        return r.read()

os.makedirs(OUT, exist_ok=True)
lines = []
for pid, label in CANDIDATES:
    if len(lines) >= MAX_PHOTOS:
        break
    try:
        files = json.loads(get(f"https://api.polyhaven.com/files/{pid}"))
        url = files["tonemapped"]["url"]
        img = Image.open(io.BytesIO(get(url))).convert("RGB")
        n = len(lines)
        img.resize((4096, 2048), Image.LANCZOS).save(os.path.join(OUT, f"{n:02d}.jpg"), quality=82)
        img.resize((256, 128), Image.LANCZOS).save(os.path.join(OUT, f"{n:02d}_t.jpg"), quality=80)
        lines.append(f"{n:02d}.jpg|{n:02d}_t.jpg|{label}")
        print("ok  ", pid)
    except Exception as e:
        print("skip", pid, e)

with open(os.path.join(OUT, "list.txt"), "w", encoding="utf-8") as f:
    f.write("\n".join(lines))
print(f"{len(lines)} photos packed")
if len(lines) < 3:
    sys.exit("too few photos downloaded")
