# The light layers (layers/*.npy, linear, 1360 x 990) -> the app's assets/ams/*.webp (sRGB, lossless), and the same sum
# as AmsPicture.kt in numpy, to check colours on the PC.   python3 assets.py OUT_DIR
import numpy as np, sys, os
from PIL import Image
L, T, W, H = 70, 165, 1180, 595                       # a whole layer's place in the scene (AmsPicture)
WHITE = 0.7991                                        # what the "white" filament sends back
GRAMS = (30, 100, 200, 300, 400, 500, 600, 700, 800, 900)      # the rolls part used; a full one is 1000 g
def load(n): return np.load(f"layers/{n}.npy").astype(np.float64)
def srgb(v): v = np.clip(v, 0, 1); return np.where(v <= .0031308, v * 12.92, 1.055 * v ** (1 / 2.4) - .055)
def lin(v): v = np.asarray(v, float); return np.where(v <= .04045, v / 12.92, ((v + .055) / 1.055) ** 2.4)
def q(v): return (srgb(v) * 255 + .5).astype(np.uint8)
edge = lambda i: int(210 + 163.3 * i + 77.5)
SLOT = [(124 if i == 0 else edge(i - 1), 170, 790 if i == 3 else edge(i), 426) for i in range(4)]
SLOTS, EXT = (124, 170, 790, 426), (1070, 180, 1248, 606)
AMSTUBE, TOOL, DROP, BUS = (448, 626, 682, 714), (690, 709, 720, T + H), (1146, 606, 1168, 714), (727, 676, 1146, 714)
SHEET = ((SLOTS, 0, 0, "K"), (SLOTS, 0, 256, "D"), (EXT, 666, 0, "K"), (EXT, 844, 0, "D"))      # a level's file, 1022 x 512
def S(p): return slice(p[1], p[3]), slice(p[0], p[2])
def layers():
    E, K, Wh, Kl, Wl, B, R = (load(n) for n in ("E", "K1000", "W1000", "Kl", "Wl", "B", "R"))
    light, black, tubes, glow, bare = (np.zeros_like(E) for _ in range(5))
    for p in SLOT + [EXT]: black[S(p)] = K[S(p)]; light[S(p)] = np.maximum(0, Wh[S(p)] - K[S(p)]); glow[S(p)] = np.maximum(0, R[S(p)]); bare[S(p)] = B[S(p)]
    for p in (AMSTUBE, TOOL, DROP, BUS): tubes[S(p)] = Kl[S(p)]; light[S(p)] = np.maximum(0, Wl[S(p)] - Kl[S(p)])
    glow[glow < 4e-4] = 0
    return dict(empty=E, black=black, light=light, tubes=tubes, glow=glow, bare=bare)
def level(grams):
    K = load(f"K{grams}"); src = dict(K=K, D=np.maximum(0, load(f"W{grams}") - K)); sheet = np.zeros((512, 1022, 3))
    for p, x, y, n in SHEET: sheet[y:y + p[3] - p[1], x:x + p[2] - p[0]] = src[n][S(p)]
    return sheet
def files(out):
    os.makedirs(out, exist_ok=True); total = 0
    def save(n, v):
        nonlocal total
        Image.fromarray(q(v)).save(f"{out}/{n}.webp", lossless=True, quality=100, method=6); total += os.path.getsize(f"{out}/{n}.webp")
    for n, v in layers().items(): save(n, v[T:T + H, L:L + W])
    for g in GRAMS: save(f"level-{g}", level(g))
    print("assets", total // 1024, "KB")
LIFT = 0.8
def lift(h):
    """Pale filaments brighter behind the smoky lid (white read as grey, yellow as olive); dark ones as rendered."""
    r, g, b = lin([int(h[i:i + 2], 16) / 255 for i in (0, 2, 4)]); return 1 + LIFT * (.2126 * r + .7152 * g + .0722 * b)
def nearest(grams): return None if grams is None or grams >= 950 else min(GRAMS, key=lambda g: abs(g - grams))
def mix(src, slots, ext, loaded=None, chosen=None, grams=(None,) * 5):
    """slots: four of a hex colour, "bare" or None; loaded: 'a2' or 'ext'; grams on the five rolls (None: full). What
    AmsPicture.mix makes, as a picture of the whole scene."""
    read = lambda n: lin(np.asarray(Image.open(f"{src}/{n}.webp").convert("RGB")) / 255.)
    A = {n: read(n) for n in ("empty", "black", "light", "tubes", "glow", "bare")}
    out = A["empty"].copy(); c = lambda h: lin([int(h[i:i + 2], 16) / 255 for i in (0, 2, 4)]) / WHITE
    s = lambda p: (slice(p[1] - T, p[3] - T), slice(p[0] - L, p[2] - L))
    for i, h in enumerate(list(slots) + [ext]):
        if not h: continue
        p, gain = (SLOT[i], 1 if h == "bare" else lift(h)) if i < 4 else (EXT, 1)
        shine = A["glow"][s(p)] if chosen == (i if i < 4 else "ext") else 0
        if h == "bare": out[s(p)] = A["bare"][s(p)] + shine; continue
        g = nearest(grams[i]); K, D = A["black"][s(p)], A["light"][s(p)]
        if g:
            sheet = read(f"level-{g}"); whole, x, y = (SLOTS, 0, 256) if i < 4 else (EXT, 666, 0)
            cut = lambda dx, dy: sheet[dy + p[1] - whole[1]:dy + p[3] - whole[1], dx + p[0] - whole[0]:dx + p[2] - whole[0]]
            K, D = (cut(0, 0), cut(0, 256)) if i < 4 else (cut(666, 0), cut(844, 0))
        out[s(p)] = K + gain * c(h) * D + shine
    if loaded:
        h = ext if loaded == "ext" else slots[int(loaded[1]) - 1]
        for p in ((DROP, BUS, TOOL) if loaded == "ext" else (AMSTUBE, TOOL)): out[s(p)] = A["tubes"][s(p)] + c(h) * A["light"][s(p)]
    full = np.full((990, 1360, 3), 0x0B, np.uint8); full[T:T + H, L:L + W] = q(out); return Image.fromarray(full)
if __name__ == "__main__": files(sys.argv[1])
