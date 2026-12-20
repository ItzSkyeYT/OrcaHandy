# The AMS card of OrcaHandy as one Cycles render, in the app's own layout (scene units: 1360 x 990). The AMS 2 Pro is
# our own model, built below from outside measurements. blender -b --factory-startup -P scene.py -- OUT.png|OUT.exr
# Env: SPOOLS (four of: a hex colour, "bare" for a roll without filament, "absent"), EXT, LOADED (a1..a4, ext, all, none), SS, SAMPLES, DEVICE (OPTIX, CUDA,
# NONE = CPU), DENOISE, CROP (x0,y0,x1,y1 in scene units), RIMGLOW, DARK, LIGHT, GRAMS (on each
# roll, five). See README.md.
import bpy, os, sys, math
from bpy_extras.object_utils import world_to_camera_view
from mathutils import Vector
argv = sys.argv[sys.argv.index("--") + 1:]
out = argv[0]
env = os.environ.get
bpy.ops.wm.read_factory_settings(use_empty=True)
sc = bpy.context.scene
sc.render.engine = 'CYCLES'
prefs = bpy.context.preferences.addons['cycles'].preferences
DEV = env('DEVICE', 'OPTIX')
prefs.compute_device_type = DEV
prefs.get_devices()
for d in prefs.devices:
    d.use = d.type == DEV
sc.cycles.device = 'GPU'
sc.cycles.samples = int(env("SAMPLES", "128"))
sc.cycles.use_denoising = env('DENOISE', '1') == '1'
sc.cycles.denoiser = 'OPTIX' if DEV == 'OPTIX' else 'OPENIMAGEDENOISE'
sc.cycles.max_bounces = 12
sc.cycles.transmission_bounces = 12
sc.cycles.caustics_reflective = False
sc.cycles.caustics_refractive = False
sc.cycles.sample_clamp_indirect = 2.0
sc.cycles.blur_glossy = 1.0
SS = float(env("SS", "1.5"))                     # supersampling: rendered SS x the scene size, shrunk after
sc.render.resolution_x, sc.render.resolution_y = int(1360 * SS), int(990 * SS)
sc.render.film_transparent = True
sc.view_settings.view_transform = 'Standard'

def lin(h):
    c = [int(h[i:i + 2], 16) / 255 for i in (0, 2, 4)]
    return tuple(((v + 0.055) / 1.055) ** 2.4 if v > 0.04045 else v / 12.92 for v in c)

def mat(name, base, rough, metal=0.0, trans=0.0, ior=1.45):
    m = bpy.data.materials.new(name); m.use_nodes = True
    b = m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value = tuple(base) + (1,)
    b.inputs["Roughness"].default_value = rough
    b.inputs["Metallic"].default_value = metal
    b.inputs["Transmission Weight"].default_value = trans
    b.inputs["IOR"].default_value = ior
    return m

def see_through_to_light(m, tint):
    nt = m.node_tree
    glass = nt.nodes["Principled BSDF"]; outn = nt.nodes["Material Output"]
    lp = nt.nodes.new("ShaderNodeLightPath"); tr = nt.nodes.new("ShaderNodeBsdfTransparent")
    tr.inputs[0].default_value = tint + (1,)
    mix = nt.nodes.new("ShaderNodeMixShader")
    nt.links.new(lp.outputs["Is Shadow Ray"], mix.inputs[0])
    nt.links.new(glass.outputs[0], mix.inputs[1]); nt.links.new(tr.outputs[0], mix.inputs[2])
    nt.links.new(mix.outputs[0], outn.inputs[0])

body = mat("Body", (0.018, 0.019, 0.021), 0.45)
lid = mat("Lid", tuple([float(env("LIDTINT", "0.7"))] * 2 + [float(env("LIDTINT", "0.7")) + 0.03]), 0.06, trans=1.0, ior=1.49)
see_through_to_light(lid, tuple([float(env("LIDSHADOW", "0.8"))] * 3))
insert = mat("Insert", (0.035, 0.036, 0.04), 0.5)
# Our own AMS 2 Pro, drawn here from its outside measurements (mm) and Bambu's store photo; no part of anyone's
# CAD is in it.
import bmesh
def prism(name, outline, axis, a0, a1, m=None, taper=None):
    """[outline] (a closed list of 2D points) pulled along [axis] from a0 to a1: 'z' takes (x, y), 'x' takes (y, z)."""
    bm = bmesh.new()
    def at(p, a): return (p[0], p[1], a) if axis == 'z' else (a + (taper(p, a) if taper else 0.0), p[0], p[1])
    lo = [bm.verts.new(at(p, a0)) for p in outline]; hi = [bm.verts.new(at(p, a1)) for p in outline]
    n = len(outline)
    bm.faces.new(lo); bm.faces.new(hi)
    for i in range(n):
        bm.faces.new((lo[i], lo[(i + 1) % n], hi[(i + 1) % n], hi[i]))
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    me = bpy.data.meshes.new(name); bm.to_mesh(me); bm.free()
    o = bpy.data.objects.new(name, me); sc.collection.objects.link(o)
    if m: o.data.materials.append(m)
    return o
def rrect(x0, x1, y0, y1, r, n=14):
    out = []
    for cx, cy, a in ((x1 - r, y1 - r, 0), (x0 + r, y1 - r, 90), (x0 + r, y0 + r, 180), (x1 - r, y0 + r, 270)):
        out += [(cx + r * math.cos(math.radians(a + 90 * i / n)), cy + r * math.sin(math.radians(a + 90 * i / n))) for i in range(n + 1)]
    return out
def use(o):
    for q in bpy.context.selected_objects: q.select_set(False)
    o.select_set(True); bpy.context.view_layer.objects.active = o
def round_edges(o, w, segs=4, angle=50):
    b = o.modifiers.new("round", 'BEVEL'); b.width = w; b.segments = segs; b.limit_method = 'ANGLE'; b.angle_limit = math.radians(angle)
    use(o); bpy.ops.object.modifier_apply(modifier="round")
def minus(o, tool):
    b = o.modifiers.new("cut", 'BOOLEAN'); b.object = tool; b.operation = 'DIFFERENCE'; b.solver = 'EXACT'
    use(o); bpy.ops.object.modifier_apply(modifier="cut"); bpy.data.objects.remove(tool)
def smooth(o, angle=35):
    use(o); bpy.ops.object.shade_smooth_by_angle(angle=math.radians(angle))

def own_ams():
    # The body: a tub with round upright corners, open at the top.
    tub = prism("Base", rrect(2, 373, 1.4, 281.4, 20), 'z', 11, 121, body)
    round_edges(tub, 1.6)
    minus(tub, prism("t", rrect(9, 366, 45, 275, 14), 'z', 15, 130))
    smooth(tub)
    foot = prism("Foot", rrect(21, 354, 8, 259, 9), 'z', 2, 12, body); round_edges(foot, 1.2); smooth(foot)
    for x in (21, 308):
        pad = prism("Pad", rrect(x, x + 46, 12, 50, 4), 'z', 0, 3, body); smooth(pad)
    # What the spools stand in, and the frame the lid closes onto.
    prism("Cradle", rrect(14, 361, 47, 270, 6), 'z', 15, 50, insert)
    frame = prism("Frame", rrect(6, 369, 22, 278, 8), 'z', 117, 121.4, insert)
    minus(frame, prism("t", rrect(13, 362, 44.5, 254, 5), 'z', 110, 130))
    # The lid: half a tube lying across, its flat ends leaning in a little towards the top, round where they meet.
    def arch(r, z_low, n=72):
        zc = 226.4 - 104.0
        return [(149.5 - r, z_low)] + [(149.5 - r * math.cos(math.pi * i / n), zc + r * math.sin(math.pi * i / n)) for i in range(n + 1)] + [(149.5 + r, z_low)]
    lean = lambda p, a: (1 if a < 187 else -1) * 4.0 * max(0.0, p[1] - 118) / 108
    shell = prism("Lid", arch(104.0, 119.0), 'x', 6.5, 368.5, lid, lean)
    round_edges(shell, 5.0, 6, 60)
    hollow = prism("t", arch(101.6, 100.0), 'x', 8.9, 366.1, None, lean)
    round_edges(hollow, 3.4, 6, 60)
    minus(shell, hollow); smooth(shell, 30)
    # The lid's grip in the middle of the front, and the two hinges of its latch at the ends.
    def oval(cx, cy, rx, ry, n=64): return [(cx + rx * math.cos(2 * math.pi * i / n), cy + ry * math.sin(2 * math.pi * i / n)) for i in range(n)]
    stem = prism("GripStem", oval(187.4, 22, 13, 11), 'z', 120, 127.2, insert); smooth(stem)
    grip = prism("Grip", oval(187.4, 20.4, 15, 15), 'z', 127, 130.4, body); round_edges(grip, 0.9, 3); smooth(grip)
    for x in (10, 355):
        latch = prism("Latch", rrect(x, x + 10, 5, 35, 4.5), 'z', 120, 124.5, body); round_edges(latch, 0.9, 3); smooth(latch)

own_ams()

# The app's layout: scene x = 210 + (X - 64) * K, scene y = 632.5 - Z * K (K scene units per mm).
FEED_X0, FEED_P = 61.7, 84.17
K = 163.3 / FEED_P
SPOOL_X = [FEED_X0 + FEED_P * i for i in range(4)]
SPOOL_Y, SPOOL_Z = 149.5, float(env("SPOOLZ", "121.5"))   # the rims all but touch the lid, as in the photo
def world_x(sx): return FEED_X0 + (sx - 210.0) / K
def world_z(sy): return (632.5 - sy) / K


# The front window, from the store photo: x 28..352 mm, z 19..116 mm, set 6 mm into the base's front.
glass = mat("FrontGlass", (0.80, 0.81, 0.83), 0.04, trans=1.0, ior=1.5)
see_through_to_light(glass, (0.55, 0.56, 0.58))
dark = mat("Dark", (0.012, 0.012, 0.014), 0.5)
orange = mat("Orange", lin(env("ORANGE", "C9781A")), 0.35)
smoke = mat("Smoke", (0.66, 0.60, 0.52), 0.08, trans=0.92, ior=1.5)
roller = mat("Roller", (0.20, 0.205, 0.21), 0.55)
see_through_to_light(smoke, (0.75, 0.7, 0.62))
FY = 1.4                                    # the base's front face (y)
FEED_Y = FY + 21                             # where the filament goes into a feeder
funnel = mat("Funnel", (0.42, 0.425, 0.43), 0.35)
def box(name, x0, x1, y0, y1, z0, z1, m, bevel=0.0):
    bpy.ops.mesh.primitive_cube_add(size=1, location=((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2))
    o = bpy.context.active_object; o.name = name
    o.scale = (x1 - x0, y1 - y0, z1 - z0); bpy.ops.object.transform_apply(scale=True)
    if bevel:
        b = o.modifiers.new("b", 'BEVEL'); b.width = bevel; b.segments = 4
    o.data.materials.append(m); return o
# Cut the window into the base (boolean), leaving a dark cavity.
base = [o for o in bpy.data.objects if "Base" in o.name][0]
cut = box("cut", 28, 352, FY - 5, FY + 40, 19, 116, dark)
mod = base.modifiers.new("win", 'BOOLEAN'); mod.object = cut; mod.operation = 'DIFFERENCE'; mod.solver = 'EXACT'
bpy.context.view_layer.objects.active = base; bpy.ops.object.modifier_apply(modifier="win")
bpy.data.objects.remove(cut)
box("cavity_back", 28, 352, FY + 38, FY + 40, 19, 116, dark)
box("cavity_floor", 28, 352, FY, FY + 40, 17, 19.5, dark)
box("pane", 28.5, 351.5, FY + 0.6, FY + 2.2, 19.5, 115.5, glass)
for i in range(4):
    x = SPOOL_X[i]
    box(f"feeder{i}", x - 19, x + 19, FY + 8, FY + 30, 66, 100, smoke, bevel=2.0)
    # Inside it, as on the store photo: a brass-orange roller across the top, and a little gear train under it.
    def wheel(dx, z, r, w):
        bpy.ops.mesh.primitive_cylinder_add(radius=r, depth=w, vertices=40, location=(x + dx, FY + 19, z), rotation=(0, math.radians(90), 0))
        o = bpy.context.active_object; o.data.materials.append(orange)
        round_edges(o, 0.5, 2); smooth(o)
    wheel(-2, 93.5, 2.6, 20); wheel(-13, 93.5, 1.5, 5); wheel(11, 93.5, 4.0, 4)
    wheel(-11, 75.5, 5.5, 4); wheel(-6, 75.0, 3.6, 4.5); wheel(-0.5, 77.0, 6.8, 4.5); wheel(4.5, 75.0, 3.8, 4); wheel(10, 76.0, 6.0, 5)
    # The white funnel the filament goes into, on top of the feeder, and its little tab in front (from photos).
    bpy.ops.mesh.primitive_cone_add(radius1=4.5, radius2=8.5, depth=6, vertices=64, location=(x, FEED_Y, 103.2))
    f = bpy.context.active_object; f.data.materials.append(funnel); smooth(f)
    smooth(box(f"tab{i}", x - 9, x + 9, FY + 8.5, FY + 11, 101.5, 106.8, funnel, bevel=1.2))
    bpy.ops.mesh.primitive_cylinder_add(radius=18.5, depth=46, vertices=64, location=(x, FY + 24, 42))
    r = bpy.context.active_object; r.data.materials.append(roller); bpy.ops.object.shade_smooth()
    r.scale = (1, 1, 1)
for i in range(3):
    x = (SPOOL_X[i] + SPOOL_X[i + 1]) / 2
    box(f"fin{i}", x - 3, x + 3, FY + 6, FY + 36, 19.5, 88, dark)
bpy.ops.mesh.primitive_cylinder_add(radius=6, depth=8, vertices=48, location=((SPOOL_X[1] + SPOOL_X[2]) / 2, FY + 6, 79), rotation=(math.radians(90), 0, 0))
bpy.context.active_object.data.materials.append(mat("Button", (0.08, 0.08, 0.085), 0.3))
# A light along the top of the window, inside (like the lit feeders on the store photo); unseen itself.
cl = bpy.data.lights.new("cavity", 'AREA'); cl.shape = 'RECTANGLE'; cl.size = 300; cl.size_y = 20
cl.energy = float(env("CAVITY", "10000"))
co_l = bpy.data.objects.new("cavity", cl); co_l.location = (190, FY + 4, 110); sc.collection.objects.link(co_l)
co_l.rotation_euler = (math.radians(30), 0, 0)
co_l.visible_camera = False; co_l.visible_glossy = False

def filament(name, colour):
    # Wound filament: one ridge every 1.75 mm across the spool (each turn is a circle round the axle, so from the
    # front the turns are fine lines across), a little wander so it isn't machine-perfect, the grooves a bit darker.
    m = mat(name, lin(colour), 0.42)
    nt = m.node_tree; b = nt.nodes["Principled BSDF"]
    tc = nt.nodes.new("ShaderNodeTexCoord")
    wave = nt.nodes.new("ShaderNodeTexWave"); wave.wave_type = 'BANDS'; wave.bands_direction = 'Z'
    wave.inputs["Scale"].default_value = 0.314 / float(env("WIND", "1.75"))
    wave.inputs["Distortion"].default_value = 0.6; wave.inputs["Detail Scale"].default_value = 0.4
    nt.links.new(tc.outputs["Object"], wave.inputs["Vector"])
    bump = nt.nodes.new("ShaderNodeBump"); bump.inputs["Strength"].default_value = float(env("WINDBUMP", "0.7"))
    bump.inputs["Distance"].default_value = 0.4
    nt.links.new(wave.outputs["Fac"], bump.inputs["Height"]); nt.links.new(bump.outputs["Normal"], b.inputs["Normal"])
    groove = nt.nodes.new("ShaderNodeMix"); groove.data_type = 'RGBA'; groove.blend_type = 'MULTIPLY'
    groove.inputs["Factor"].default_value = 1.0
    nt.links.new(wave.outputs["Fac"], nt.nodes.new("ShaderNodeMapRange").inputs[0])
    mr = [n for n in nt.nodes if n.bl_idname == "ShaderNodeMapRange"][0]
    mr.inputs["To Min"].default_value = 0.78; mr.inputs["To Max"].default_value = 1.0
    groove.inputs[6].default_value = lin(colour) + (1,)
    cr = nt.nodes.new("ShaderNodeCombineColor")
    for ch in ("Red", "Green", "Blue"):
        nt.links.new(mr.outputs[0], cr.inputs[ch])
    nt.links.new(cr.outputs[0], groove.inputs[7])
    nt.links.new(groove.outputs[2], b.inputs["Base Color"])
    return m

flange = mat("Flange", (0.025, 0.025, 0.028), 0.28)
# A FULL spool, off a photo of a real AMS: the filament stops about 25 mm short of the 200 mm rim.
FULL_R, CORE_R = 75.0, 40.0
rim_mat = mat("Rim", tuple([float(env("RIMGREY", "0.22"))] * 3), 0.5)
if env("RIMGLOW"):
    _b = rim_mat.node_tree.nodes["Principled BSDF"]
    _b.inputs["Emission Color"].default_value = (1, 1, 1, 1); _b.inputs["Emission Strength"].default_value = float(env("RIMGLOW"))
core = mat("Core", (0.11, 0.11, 0.115), 0.45)
def radius(grams):
    """How far this much filament reaches: what's on a roll is an area (length times thickness), not a height."""
    return math.sqrt(CORE_R ** 2 + max(0.0, min(1000.0, grams)) / 1000 * (FULL_R ** 2 - CORE_R ** 2))
GRAMS = [float(v) for v in env("GRAMS", "1000,1000,1000,1000,1000").split(",")]      # on the four slots' rolls, then the external
def spool(x, y, z, colour, name, level=1000.0):
    if colour == "absent":
        return
    for dx in (-31.75, 31.75):
        bpy.ops.mesh.primitive_cylinder_add(radius=100, depth=3.6, vertices=160, location=(x + dx, y, z), rotation=(0, math.radians(90), 0))
        o = bpy.context.active_object; o.data.materials.append(flange); o.data.materials.append(rim_mat)
        for p in o.data.polygons: p.material_index = 1 if abs(p.normal.z) < 0.5 else 0
        bv = o.modifiers.new("rim", 'BEVEL'); bv.width = 1.1; bv.segments = 3; bv.limit_method = 'ANGLE'
        bpy.ops.object.shade_smooth(); o.data.polygons.foreach_set("use_smooth", [True] * len(o.data.polygons))
    # The core: all there is between the discs of a roll without filament on it ("bare").
    bpy.ops.mesh.primitive_cylinder_add(radius=CORE_R, depth=60, vertices=96, location=(x, y, z), rotation=(0, math.radians(90), 0))
    bpy.context.active_object.data.materials.append(core); bpy.ops.object.shade_smooth()
    if colour:
        bpy.ops.mesh.primitive_cylinder_add(radius=radius(level), depth=60.4, vertices=192, location=(x, y, z), rotation=(0, math.radians(90), 0))
        o = bpy.context.active_object; o.data.materials.append(filament(name, colour)); bpy.ops.object.shade_smooth()

TURN = math.tan(math.radians(float(env("YAW", "4"))))      # how much further left the nearer thing shows, for each mm
def line(points, m, r=1.15):
    """Loose filament through [points] (mm); a little thicker than its 1.75 mm, or it's lost at this size."""
    cu = bpy.data.curves.new("strand", 'CURVE'); cu.dimensions = '3D'
    sp = cu.splines.new('POLY'); sp.points.add(len(points) - 1)
    for i, p in enumerate(points): sp.points[i].co = (*p, 1.0)
    cu.bevel_depth = r; cu.bevel_resolution = 6; cu.use_fill_caps = True
    ob = bpy.data.objects.new("strand", cu); sc.collection.objects.link(ob); ob.data.materials.append(m)
def strand(colour, grams, x_roll, x_end, y_end, z_end, drift, bow=0.035):
    """The end of a roll (from photos): over the top of the windings, off the front of them, and down to
    (x_end, y_end, z_end), straight but for a little spring in it. Returns its material."""
    m = mat("Strand", lin(colour), 0.34)
    r = radius(grams) + 1.0
    dy, dz = SPOOL_Y - y_end, SPOOL_Z - z_end
    far = math.hypot(dy, dz); up = math.atan2(dz, dy) + math.asin(r / far); free = math.sqrt(far * far - r * r)
    touch = (y_end + free * math.cos(up), z_end + free * math.sin(up))
    a0 = math.atan2(touch[1] - SPOOL_Z, touch[0] - SPOOL_Y)      # the angle it leaves the windings at, over the axle
    pts = []
    for k in range(25):                                          # on the windings, from behind the top forwards
        t = k / 24; a = a0 - math.radians(70) * (1 - t)
        pts.append((x_roll + drift * (1 - t), SPOOL_Y + r * math.cos(a), SPOOL_Z + r * math.sin(a)))
    for k in range(1, 33):
        t = k / 32; b = bow * free * math.sin(math.pi * t) * t
        pts.append((x_roll + (x_end - x_roll) * t, touch[0] + (y_end - touch[0]) * t - b * math.sin(up), touch[1] + (z_end - touch[1]) * t + b * math.cos(up)))
    line(pts, m)
    return m

cols = env("SPOOLS", "161616,2850E0,898989,161616").split(",")
for i, c in enumerate(cols):
    spool(SPOOL_X[i], SPOOL_Y, SPOOL_Z, c if c != "bare" else None, f"fil{i}", GRAMS[i])
    if c not in ("bare", "absent"):
        # Down behind the AMS's front edge, then, seen through the window, into the feeder's funnel right below.
        off, drift = ((5, -7), (-9, 6), (-3, -6), (8, 5))[i]
        m = strand(c, GRAMS[i], SPOOL_X[i] + off, SPOOL_X[i] + (FEED_Y - 50) * TURN, 50, 116, drift)
        line([(SPOOL_X[i], FEED_Y, 117.0), (SPOOL_X[i], FEED_Y, 102.0)], m)
EXT = env("EXT", "BCBCBC")
spool(world_x(1155.5), SPOOL_Y, SPOOL_Z, EXT if EXT != "bare" else None, "fil_ext", GRAMS[4])

# Tubes: out of the AMS bottom, along the bus into the coupler; the external spool's into its other side; one into the head.
R, RB = 7.0 / K, 17.5 / K
ptfe = mat("PTFE", (0.92, 0.93, 0.95), 0.15, trans=0.95, ior=1.35)
see_through_to_light(ptfe, (0.9, 0.9, 0.92))
loaded = env("LOADED", "a1")
fil_colour = "000000" if loaded == "none" else cols[0] if loaded == "all" else cols[int(loaded[1]) - 1] if loaded.startswith("a") else EXT
film = mat("FilTube", lin(fil_colour), 0.35) if loaded != "none" else None
TY = 20.0       # the tubes run just in front of the AMS's front face
def arc(cx, cy, r, a0, a1, n=32):
    return [(cx + r * math.cos(math.radians(a0 + (a1 - a0) * i / n)), cy + r * math.sin(math.radians(a0 + (a1 - a0) * i / n))) for i in range(n + 1)]
TUBE_DX = float(env('TUBEDX', '18.0')) / K
def tube(points, on, soft_start=False):
    for radius, m in ((R, ptfe), (R * 0.45, film if on else None)):
        if m is None:
            continue
        cu = bpy.data.curves.new("t", 'CURVE'); cu.dimensions = '3D'
        sp = cu.splines.new('POLY'); sp.points.add(len(points) - 1)
        for i, (sx, sy) in enumerate(points):
            sp.points[i].co = (world_x(sx) + TUBE_DX, TY, world_z(sy), 1.0)
            if soft_start and i < 4: sp.points[i].radius = (0.80, 0.91, 0.97, 1.0)[i]      # its edge rounded off
        cu.bevel_depth = radius; cu.bevel_resolution = 12; cu.use_fill_caps = True
        ob = bpy.data.objects.new("t", cu); sc.collection.objects.link(ob); ob.data.materials.append(m)
HUBX, BUS, TOOL, EXTX = 459.5, 696.0, 704.0, 1155.5
MOUTH = 602.0    # the external spool's tube starts just under the roll; its filament goes down into it from the front
if EXT != "bare":
    # Straight down on the screen (chosen over a funnel, a flared end and a tube from behind the roll).
    strand(EXT, GRAMS[4], world_x(EXTX) + TUBE_DX - 61 * TURN, world_x(EXTX) + TUBE_DX, TY, world_z(MOUTH) - 0.3, -5, bow=0.0)
CW, CH = 44.0, 30.0
tube([(HUBX, 615.0)] + arc(HUBX + 17.5, BUS - 17.5, 17.5, 180, 90) + [(TOOL - CW / 2 + 4, BUS)], loaded.startswith("a"))   # a1..a4 and "all"
tube([(EXTX, MOUTH), (EXTX, MOUTH + 0.7), (EXTX, MOUTH + 1.8), (EXTX, MOUTH + 3.5)] + arc(EXTX - 17.5, BUS - 17.5, 17.5, 0, 90) + [(TOOL + CW / 2 - 4, BUS)], loaded in ("ext", "all"), soft_start=True)
tube([(TOOL, BUS + CH / 2 - 4), (TOOL, 775.0)], loaded != "none")
block = mat("Coupler", (0.075, 0.078, 0.082), 0.38)
bpy.ops.mesh.primitive_cube_add(size=1, location=(world_x(TOOL) + TUBE_DX, TY, world_z(BUS)))
ob = bpy.context.active_object; ob.scale = (CW / K, 18 / K, CH / K); bpy.ops.object.transform_apply(scale=True)
bev = ob.modifiers.new("round", 'BEVEL'); bev.width = 0.35 / 10 * 10 / K * 3; bev.segments = 8
ob.data.materials.append(block); bpy.ops.object.shade_smooth()

# Light: big soft lights, far away, aimed at the middle of the card.
centre = Vector((world_x(680), SPOOL_Y, world_z(495)))
def area(name, loc, size, power):
    ld = bpy.data.lights.new(name, 'AREA'); ld.size = size; ld.energy = power; ld.shape = 'DISK'
    ob = bpy.data.objects.new(name, ld); ob.location = centre + Vector(loc); sc.collection.objects.link(ob)
    t = bpy.data.objects.new(name + "_t", None); t.location = centre; sc.collection.objects.link(t)
    c = ob.constraints.new('TRACK_TO'); c.target = t; c.track_axis = 'TRACK_NEGATIVE_Z'; c.up_axis = 'UP_Y'
    return ob
k = float(env("LIGHT", "1.0"))
area("key", (-2600, -700, 1500), 2200, float(env("KEY", "0.6e8")) * k)
top = area("top", (0, -1100, 2400), 2400, float(env("TOP", "1.0e8")) * k)
top.visible_glossy = False; top.visible_transmission = False
area("side", (2600, -500, 900), 1800, 4.0e7 * k)
area("face", (300, -2200, -1700), 1800, 5.0e7 * k)
rim = area("rim", (0, 1500, 2600), 3000, float(env("RIM", "7e6")) * k)
rim.data.shape = 'RECTANGLE'; rim.data.size = 3000; rim.data.size_y = float(env("RIMSIZE", "400"))
w = bpy.data.worlds.new("w"); sc.world = w; w.use_nodes = True
w.node_tree.nodes["Background"].inputs[0].default_value = (0, 0, 0, 1) if env("DARK") else (0.03, 0.03, 0.032, 1)

# Camera: straight on, a few degrees from the right and above (like the printer's screen), then shifted and scaled
# so the spools land on the app's columns and the base's front edge on its line.
cam = bpy.data.cameras.new("cam"); cam.type = 'ORTHO'; cam.clip_start = 1; cam.clip_end = 20000
co = bpy.data.objects.new("cam", cam); sc.collection.objects.link(co); sc.camera = co
yaw, pit = math.radians(float(env("YAW", "4"))), math.radians(float(env("PITCH", "3")))
dist = 3000
look = centre
co.location = look + Vector((dist * math.sin(yaw), -dist * math.cos(yaw) * math.cos(pit), dist * math.sin(pit)))
co.rotation_euler = (math.radians(90) - pit, 0, yaw)
cam.ortho_scale = 1360 / K
bpy.context.view_layer.update()
targets = [(Vector((SPOOL_X[0], SPOOL_Y, SPOOL_Z)), 210.0, None), (Vector((SPOOL_X[3], SPOOL_Y, SPOOL_Z)), 700.0, None),
           (Vector((187.0, 1.4, 0.0)), None, 632.5)]
for _ in range(4):
    bpy.context.view_layer.update()
    u0 = world_to_camera_view(sc, co, targets[0][0]); u3 = world_to_camera_view(sc, co, targets[1][0])
    sx0, sx3 = u0.x * 1360, u3.x * 1360
    cam.ortho_scale *= (sx3 - sx0) / (700.0 - 210.0)
    bpy.context.view_layer.update()
    u0 = world_to_camera_view(sc, co, targets[0][0])
    cam.shift_x += (u0.x * 1360 - 210.0) / 1360
    ub = world_to_camera_view(sc, co, targets[2][0])
    cam.shift_y += ((1 - ub.y) * 990 - 632.5) / 1360 * -1
print("CAMERA", cam.ortho_scale, cam.shift_x, cam.shift_y, flush=True)
CROP = env("CROP")
if CROP:
    x0, y0, x1, y1 = [float(v) for v in CROP.split(",")]
    sc.render.use_border = True; sc.render.use_crop_to_border = not out.endswith('.exr')
    sc.render.border_min_x, sc.render.border_max_x = x0 / 1360, x1 / 1360
    sc.render.border_min_y, sc.render.border_max_y = 1 - y1 / 990, 1 - y0 / 990
if out.endswith('.exr'):
    sc.render.image_settings.file_format = 'OPEN_EXR'; sc.render.image_settings.color_mode = 'RGBA'; sc.render.image_settings.color_depth = '32'
sc.render.filepath = out
bpy.ops.render.render(write_still=True)
