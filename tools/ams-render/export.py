# The AMS 2 Pro scene as a glTF file instead of a render: the AMS (our own model, from outside measurements and Bambu's
# store photo, no Bambu CAD in it), its four spools and the tubes, with their materials. For anyone who wants the model:
# Blender, a game engine, a web viewer.
#
# usage: DEVICE=NONE blender -b --factory-startup -noaudio -P export.py -- OUT.glb
# The same environment as scene.py (SPOOLS, GRAMS, LOADED...), see README.md. Metres, Y up, as glTF wants.
import bpy, sys, pathlib

here = pathlib.Path(__file__).resolve().parent
out = sys.argv[sys.argv.index("--") + 1]
code = (here / "scene.py").read_text().rstrip()
last = "bpy.ops.render.render(write_still=True)"
assert code.endswith(last), "scene.py no longer ends with its render: update export.py"
# The scene as scene.py builds it, everything but the render.
exec(compile(code[: -len(last)], str(here / "scene.py"), "exec"), {"__name__": "__main__", "__file__": str(here / "scene.py")})

scene = bpy.context.scene
bpy.ops.object.select_all(action="DESELECT")
curves = [o for o in scene.objects if o.type == "CURVE"]
for o in curves:
    o.select_set(True)
if curves:
    bpy.context.view_layer.objects.active = curves[0]
    bpy.ops.object.convert(target="MESH")
bpy.ops.object.select_all(action="DESELECT")
# What the render shows: the cutting tools that shape the model are hidden there and stay out.
meshes = [o for o in scene.objects if o.type == "MESH" and not o.hide_render and not o.hide_get()]
print("LEFT OUT", sorted({o.name.split(".")[0] for o in scene.objects if o.type == "MESH" and o not in meshes}), flush=True)
for o in meshes:
    o.select_set(True)

from mathutils import Vector
corners = [o.matrix_world @ Vector(c) for o in meshes for c in o.bound_box]
size = [max(c[i] for c in corners) - min(c[i] for c in corners) for i in range(3)]
print("SIZE (scene units)", [round(v, 3) for v in size], flush=True)
SCALE = float(__import__("os").environ.get("TO_METRES", "1"))
if SCALE != 1:
    bpy.ops.transform.resize(value=(SCALE, SCALE, SCALE), center_override=(0, 0, 0))
    bpy.ops.object.transform_apply(location=True, rotation=False, scale=True)
bpy.ops.export_scene.gltf(filepath=out, export_format="GLB", use_selection=True, export_apply=True)
print("EXPORTED", out, len(meshes), "meshes", flush=True)
