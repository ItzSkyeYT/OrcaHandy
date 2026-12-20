#!/usr/bin/env bash
# Asks each public MakerWorld address OrcaHandy reads once, signed out, and checks the answer still has the shape the app
# parses ("Bambu changes the site or its addresses"). Run it by hand before a release; it is not a
# crawler: about ten requests, 1.5 s apart, with the app's honest user agent. Exit code: the number of addresses that broke.
# Model 1283144 (AMS 2 Pro CAD) and designer 3614949154 are public examples; change them if they ever go away.
exec python3 -I - "$@" <<'PY'
import json, sys, time, urllib.request
B = "https://api.bambulab.com/v1"
MODEL, DESIGNER = 1283144, 3614949154
def hits(d):  # a list answer: hits with id and title
    h = d.get("hits") or d.get("list") or []
    h = [x.get("design", x) if isinstance(x, dict) else x for x in h]  # staff picks wrap each card in "design", as the app reads
    return isinstance(h, list) and len(h) > 0 and all("id" in x and "title" in x for x in h[:5]), f"{len(h)} hits"
CHECKS = [
    ("search", f"{B}/search-service/select/design2?keyword=benchy&orderBy=score&designType=0&offset=0&limit=5", hits),
    ("new", f"{B}/search-service/select/design2?orderBy=newUploads&designType=0&offset=0&limit=5", hits),
    ("trending", f"{B}/search-service/select/design/nav?navKey=Trending&offset=0&limit=5", hits),
    ("staff picks", f"{B}/design-service/design/staffpick?offset=0&limit=5", hits),
    ("model", f"{B}/design-service/design/{MODEL}", lambda d: (
        d.get("id") == MODEL and bool(d.get("title")) and isinstance(d.get("instances"), list) and len(d["instances"]) > 0,
        f"{len(d.get('instances') or [])} profiles")),
    ("related", f"{B}/search-service/design/{MODEL}/relate?offset=0&limit=5&scene=1", hits),
    ("designer", f"{B}/design-service/published/{DESIGNER}/design?offset=0&limit=5", hits),
    ("comments", f"{B}/comment-service/commentandrating?designId={MODEL}&offset=0&limit=5&type=0&sort=0",
        lambda d: (isinstance(d.get("hits"), list), f"{len(d.get('hits') or [])} comments, total {d.get('total')}")),
    ("home tabs", f"{B}/search-service/homepage/nav", lambda d: (bool(d), f"keys {sorted(d)[:6]}" if isinstance(d, dict) else f"{len(d)} items")),
    ("categories", f"{B}/design-service/design/category", lambda d: (bool(d), f"keys {sorted(d)[:6]}" if isinstance(d, dict) else f"{len(d)} items")),
]
broken = 0
for name, url, ok in CHECKS:
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "OrcaHandy (Android)", "Accept": "application/json"})
        with urllib.request.urlopen(req, timeout=20) as r:
            data = json.loads(r.read())
        good, note = ok(data)
    except Exception as e:
        good, note = False, f"{type(e).__name__}: {e}"[:160]
    print(f"{'ok  ' if good else 'BROKEN'}  {name:12} {note}")
    broken += 0 if good else 1
    time.sleep(1.5)
print(f"{len(CHECKS) - broken} of {len(CHECKS)} addresses answer as the app expects.")
sys.exit(broken)
PY
