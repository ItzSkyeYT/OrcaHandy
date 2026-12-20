# EXR layers -> linear numpy arrays at the scene's own size (1360 x 990), over the card's background.
import bpy, numpy as np, sys
import glob
for name in sys.argv[sys.argv.index("--") + 1:]:
    total = None
    for path in sorted(glob.glob(f"layers/{name}.exr") + glob.glob(f"layers/{name}@*.exr")):      # crops of one layer add up
        im = bpy.data.images.load(path); im.colorspace_settings.name = 'Non-Color'
        w, h = im.size; a = np.empty(w * h * 4, np.float32); im.pixels.foreach_get(a); bpy.data.images.remove(im)
        total = a if total is None else total + a
    a = total.reshape(h, w, 4)[::-1]                   # top row first; premultiplied
    f = w // 1360; a = a.reshape(990, f, 1360, f, 4).mean((1, 3))
    bg = ((0x0B / 255 + 0.055) / 1.055) ** 2.4
    rgb = a[..., :3] + (0.0 if name.startswith("R") else bg) * (1 - a[..., 3:4])
    np.save(f"layers/{name}.npy", rgb.astype(np.float32)); print("npy", name, rgb.shape, float(rgb.max()))
