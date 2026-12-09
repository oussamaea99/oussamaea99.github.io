"""Print Poly Haven 360 photos (HDRIs) whose tags match the themes we want to try."""
import json, urllib.request
UA = {"User-Agent": "ar-browser-app-build/1.0"}
data = json.loads(urllib.request.urlopen(urllib.request.Request("https://api.polyhaven.com/assets?t=hdris", headers=UA), timeout=60).read())
themes = {
    "sea": {"sea", "ocean", "beach", "coast", "harbour", "harbor", "boat", "pier", "lake", "water", "river"},
    "desert": {"desert", "sand", "dunes", "dry", "arid", "canyon"},
    "snow": {"snow", "winter", "ice", "frozen"},
    "night": {"night", "stars", "starry", "moon", "milky way"},
    "city": {"city", "urban", "street", "skyline", "rooftop"},
    "forest": {"forest", "trees", "woods", "jungle"},
}
print(f"total HDRIs: {len(data)}")
for theme, words in themes.items():
    hits = []
    for pid, a in data.items():
        tags = {t.lower() for t in a.get("tags", [])} | {c.lower() for c in a.get("categories", [])}
        if tags & words:
            hits.append((a.get("download_count", 0), pid, a.get("name", ""), ",".join(sorted(tags & words))))
    hits.sort(reverse=True)
    print(f"\n== {theme}: {len(hits)}")
    for n, pid, name, why in hits[:15]:
        print(f"{pid} | {name} | {why} | {n}")
