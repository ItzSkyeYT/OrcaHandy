package dev.skye.orcahandy.app.slicer.gl

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import dev.skye.orcahandy.app.slicer.view.BedLook
import dev.skye.orcahandy.app.slicer.view.DrawObject
import dev.skye.orcahandy.app.slicer.view.Flights
import dev.skye.orcahandy.app.slicer.view.OrbitCamera
import dev.skye.orcahandy.app.slicer.view.OrcaLook
import dev.skye.orcahandy.app.slicer.view.Overlay
import dev.skye.orcahandy.app.slicer.view.OverlayBuilder
import dev.skye.orcahandy.app.slicer.view.PreviewView
import dev.skye.orcahandy.app.slicer.view.SceneFrame
import dev.skye.orcahandy.app.slicer.view.TowerLook
import dev.skye.orcahandy.core.slicer.preview.Preview
import dev.skye.orcahandy.core.slicer.preview.PreviewPaths
import dev.skye.orcahandy.core.slicer.preview.PreviewRoles
import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.Mesh
import dev.skye.orcahandy.core.slicer.scene.Shape
import dev.skye.orcahandy.core.slicer.scene.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.IdentityHashMap
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking

/**
 * Draws a [SceneFrame]: Orca's bed and plate, the objects in their spools' colours with a green outline
 * when selected, the overlays (handles, lay-flat faces, prime tower) and the layer preview's toolpaths.
 * Runs on the GL thread; the main thread only swaps [frame] and asks for a redraw.
 */
class SceneRenderer : GLSurfaceView.Renderer {
    @Volatile var frame: SceneFrame? = null

    /** Called once on the GL thread when the first frame is drawn, with any failure. */
    @Volatile var onReady: ((String?) -> Unit)? = null

    /** Called on the GL thread after the first real frame (until then the surface is black). */
    @Volatile var onFirstFrame: (() -> Unit)? = null
    private var firstFrameDone = false

    /** The selection outline's width in pixels (about 1.6 dp). */
    @Volatile var outlinePx = 2.5f

    private var lit = 0
    private var flat = 0
    private var colour = 0
    private var path = 0
    private var edge = 0
    private val mask = OutlineMask()
    private val gpuTime = GpuTime()
    private var width = 1
    private var height = 1
    private var failed: String? = null

    private class GpuMesh(val vbo: Int, val ibo: Int, val indices: Int)
    private val meshes = IdentityHashMap<Mesh, GpuMesh>()

    private var plateVbo = 0
    private var plateTris = 0
    private var plateLines = 0
    private var plateKey: Pair<BedLook, Boolean>? = null

    private var overlayVbo = 0

    /** The packed lines and the buffers they're in: all of them, the travels, and once it's known the shell and the inside. */
    private class GpuPaths(val prep: PreviewPrep, val preview: Preview, val packed: PreviewPaths, val lines: Int, val travels: Int) {
        val buffers = mutableListOf(lines, travels)
        /** Sorted elsewhere ([PreviewPrep]); the next frame after that takes it. */
        var sorting: Deferred<PreviewPaths.Split?>? = null
        var split: PreviewPaths.Split? = null
        var shell = 0
        var inside = 0
    }
    /** Asks for one more frame, from any thread. */
    var wantFrame: () -> Unit = {}
    private var paths: GpuPaths? = null
    private val stats = FrameStats()
    private var boxVbo = 0
    private var boxIbo = 0
    private var boxIndices = 0

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new context: every buffer from the old one is gone.
        meshes.clear()
        plateKey = null
        paths = null
        try {
            lit = GlPrograms.build(GlPrograms.LIT_VS, GlPrograms.LIT_FS)
            flat = GlPrograms.build(GlPrograms.FLAT_VS, GlPrograms.FLAT_FS)
            colour = GlPrograms.build(GlPrograms.COLOR_VS, GlPrograms.COLOR_FS)
            path = GlPrograms.build(GlPrograms.PATH_VS, GlPrograms.PATH_FS)
            edge = GlPrograms.build(GlPrograms.EDGE_VS, GlPrograms.EDGE_FS)
            mask.lost()
            gpuTime.start()
            val ids = IntArray(4)
            GLES30.glGenBuffers(4, ids, 0)
            plateVbo = ids[0]; overlayVbo = ids[1]; boxVbo = ids[2]; boxIbo = ids[3]
            uploadBox()
            failed = null
        } catch (e: RuntimeException) {
            failed = e.message ?: e.toString()
            Log.e(TAG, "3D view couldn't start", e)
        }
        onReady?.invoke(failed)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = maxOf(w, 1)
        height = maxOf(h, 1)
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        stats.begin()
        turning = moving
        val f = frame?.now(width.toFloat(), height.toFloat())
        gpuTime.begin()
        drawFrame(f)
        f?.glide?.let { glide ->
            // Only with what the picture is of in it: a frame before its layers have come is a finished drawing of nothing.
            val there = !f.blank && if (glide.ofLayers) f.preview != null && linesDrawn > 0 else f.objects.isNotEmpty()
            glide.onShown?.takeIf { there }?.let { shown ->
                // And once it's really drawn, not just asked for: a big slice takes the GPU a while, and the picture would go too soon.
                val from = System.nanoTime()
                GLES30.glFinish()
                Log.i(TAG, "in its picture's place: ${if (glide.ofLayers) "$linesDrawn lines" else "a model"}, drawn after %.0f ms".format((System.nanoTime() - from) / 1e6))
                glide.onShown = null
                shown()
            }
            if (glide.seconds > 0f && !glide.arrived) wantFrame()
        }
        gpuTime.end()?.let { stats.gpu(it) }
        stats.end(f?.preview?.let { "preview, ${it.preview.moveCount} moves, $linesDrawn lines drawn" } ?: "plate, ${f?.objects?.size ?: 0} objects")
    }

    /** It's being turned, or a slider dragged: set by the view, which asks for one more frame once it's still. */
    @Volatile var moving = false
    private var turning = false
    private var linesDrawn = 0

    private fun drawFrame(f: SceneFrame?) {
        val picked = if (f == null || failed != null || f.preview != null) emptyList() else f.objects.filter { it.selected }
        if (f != null && picked.isNotEmpty()) drawMask(f, picked)
        val bg = OrcaLook.background(f?.dark ?: false)
        GLES30.glClearColor(r(bg), g(bg), b(bg), 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (f == null || failed != null) return
        if (f.blank) {
            if (!firstFrameDone) { firstFrameDone = true; onFirstFrame?.invoke() }
            return
        }

        val view = f.camera.view()
        val proj = f.camera.projection(width.toFloat() / height)
        val vp = proj * view

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        // Seen from below, as in Orca: no bed model, and the plate goes see-through over the objects,
        // so the underside of a model shows.
        val fromBelow = f.camera.eye.z < 0f
        val plate = f.glide?.plate ?: 1f
        if (!fromBelow) {
            // The bed model, 0.45 mm under the plate as Orca places it.
            f.bed.model?.let { model ->
                if (plate > 0f) drawLit(model, Mat4.translation(0f, 0f, -0.45f), view, proj, (OrcaLook.bedModel(f.dark) and 0x00FFFFFF) or ((plate * 255).toInt() shl 24))
            }
            if (plate > 0f) drawPlate(f.bed, f.dark, vp, alpha = plate)
        }

        val preview = f.preview
        if (preview == null) {
            // Solid objects first; then the see-through ones (off the plate, as in Orca;
            // or faded) without writing depth, so what is behind them still shows.
            val (solid, clear) = f.objects.partition { !it.outside && !it.faded && !it.missing }
            for (o in solid) {
                f.flights?.let { all -> all.each[o.id]?.let { one ->
                    val t = all.timeOf(one)
                    if (t < 1f || all.since == 0L) { drawFlying(o, one, t, view, proj); return@let o } else null
                } }?.let { continue }
                var c = OrcaLook.forRendering(o.argb)
                if (o.selected) c = OrcaLook.brighten(c)
                drawLit(o.mesh, o.transform, view, proj, c)
            }
            if (clear.isNotEmpty()) {
                GLES30.glDepthMask(false)
                for (o in clear) {
                    var c = if (o.outside) OrcaLook.OUTSIDE else OrcaLook.forRendering(o.argb)
                    if (o.selected) c = OrcaLook.brighten(c)
                    c = (c and 0x00FFFFFF) or ((if (o.faded) 0x60 else if (o.outside) OFF_PLATE_ALPHA else NOT_LOADED_ALPHA) shl 24)
                    drawLit(o.mesh, o.transform, view, proj, c)
                }
                GLES30.glDepthMask(true)
            }
            f.tower?.let { drawTower(it, f.camera.eye, view, proj) }
            val flights = f.flights
            if (picked.isNotEmpty()) drawOutline(picked, flights?.let { ((it.seconds - it.length + Flights.OUTLINE) / Flights.OUTLINE).coerceIn(0f, 1f) } ?: 1f)
            if (flights != null) {
                flights.onShown?.let { shown -> flights.onShown = null; shown() }
                // The next picture right after this one, for as long as they fly.
                if (flights.since != 0L && flights.seconds < flights.length) wantFrame()
            }
        } else {
            drawPaths(preview, f.camera, view, proj)
        }

        if (fromBelow) {
            GLES30.glDepthMask(false)
            drawPlate(f.bed, f.dark, vp, alpha = PLATE_FROM_BELOW)
            GLES30.glDepthMask(true)
        }
        if (!f.inScene.isEmpty) drawOverlay(f.inScene, vp, depth = true)
        if (!f.onTop.isEmpty) drawOverlay(f.onTop, vp, depth = false)
        if (!firstFrameDone) {
            firstFrameDone = true
            onFirstFrame?.invoke()
        }
    }

    /** A thing on its way: where it is now, flat and lit as in its picture at first, and its colour going over to its spool's. */
    private fun drawFlying(o: DrawObject, one: Flights.One, t: Float, view: Mat4, proj: Mat4) {
        val along = one.flight.along(t)
        val own = OrcaLook.forRendering(o.argb)
        val was = one.was
        drawLit(o.mesh, one.flight.at(t), view, proj, if (was == null) own else OrcaLook.between(was, own, along), one.flight.pressed(t), if (was == null) 0f else 1f - along)
    }

    /** One box, 1 mm a side, standing on its middle: each band of the purge tower is it, stretched. */
    private val cube: Mesh = Shape.BLOCK.mesh(1f)

    /**
     * The purge tower, see-through and lit as Orca draws it: its faces towards the eye only, the bands furthest away first,
     * without hiding what's behind it.
     */
    private fun drawTower(t: TowerLook, eye: Vec3, view: Mat4, proj: Mat4) {
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_BACK)
        val order = t.pieces.sortedByDescending { p ->
            val c = Vec3((p.min.x + p.max.x) / 2f, (p.min.y + p.max.y) / 2f, (p.min.z + p.max.z) / 2f)
            (c - eye).length()
        }
        for (p in order) {
            val model = Mat4.translation((p.min.x + p.max.x) / 2f, (p.min.y + p.max.y) / 2f, p.min.z) *
                Mat4.scale(p.max.x - p.min.x, p.max.y - p.min.y, p.max.z - p.min.z)
            drawLit(cube, model, view, proj, p.argb)
        }
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDepthMask(true)
    }

    /** [pressed]: put over [model] for where it's drawn, not for how it's lit. */
    private fun drawLit(mesh: Mesh, model: Mat4, view: Mat4, proj: Mat4, argb: Int, pressed: Mat4? = null, picture: Float = 0f) {
        val mv = view * model
        GLES30.glUseProgram(lit)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(lit, "u_mvp"), 1, false, (proj * (if (pressed == null) mv else view * pressed * model)).m, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(lit, "u_picture"), picture)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(lit, "u_mv"), 1, false, mv.m, 0)
        GLES30.glUniform4f(GLES30.glGetUniformLocation(lit, "u_color"), r(argb), g(argb), b(argb), a(argb))
        // A mirrored one's triangles run the other way round; the shader goes by which side is the outside.
        GLES30.glFrontFace(if (model.determinant3() < 0f) GLES30.GL_CW else GLES30.GL_CCW)
        drawTriangles(mesh)
    }

    private fun drawTriangles(mesh: Mesh) {
        val gpu = gpuMesh(mesh) ?: return
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gpu.vbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, gpu.ibo)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, gpu.indices, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    /** What's picked as one flat shape, at half the size of the view. */
    private fun drawMask(f: SceneFrame, picked: List<DrawObject>) {
        if (!mask.bind(width, height)) return
        val vp = f.camera.projection(width.toFloat() / height) * f.camera.view()
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glUseProgram(flat)
        GLES30.glUniform4f(GLES30.glGetUniformLocation(flat, "u_color"), 1f, 1f, 1f, 1f)
        val at = GLES30.glGetUniformLocation(flat, "u_mvp")
        for (o in picked) {
            GLES30.glUniformMatrix4fv(at, 1, false, (vp * o.transform).m, 0)
            drawTriangles(o.mesh)
        }
        mask.unbind(width, height)
    }

    /**
     * Orca's selection outline, 2 px of green round the picked shapes, traced from [drawMask]'s picture of them. Drawing
     * the models themselves nine more times instead took one picked Benchy on a test phone from 90 frames a second to 35.
     */
    private fun drawOutline(picked: List<DrawObject>, strength: Float) {
        if (!mask.ready || strength <= 0f) return
        // Bambu green, or Orca's orange highlight when the model itself is green and it would vanish.
        val c = if (picked.any { OrcaLook.isGreenish(it.argb) }) OrcaLook.GRABBER_HOVER else OrcaLook.OUTLINE
        GLES30.glUseProgram(edge)
        GLES30.glUniform4f(GLES30.glGetUniformLocation(edge, "u_color"), r(c), g(c), b(c), strength)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(edge, "u_reach"), outlinePx / width, outlinePx / height)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(edge, "u_mask"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mask.texture)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    /** The printable area: Orca's dark plate with a light 10 mm grid (stronger every 50 mm) and the excluded areas. */
    private fun drawPlate(bed: BedLook, dark: Boolean, vp: Mat4, alpha: Float) {
        val key = bed to dark
        if (plateKey != key) {
            val b = OverlayBuilder()
            val z = -0.04f
            b.quad(Vec3(0f, 0f, z), Vec3(bed.width, 0f, z), Vec3(bed.width, bed.depth, z), Vec3(0f, bed.depth, z), OrcaLook.PLATE)
            val line = OrcaLook.gridLine(dark)
            val faint = (line and 0x00FFFFFF) or (0x70 shl 24)
            val gz = 0.0f
            var x = 0f
            while (x <= bed.width + 0.01f) {
                b.line(Vec3(x, 0f, gz), Vec3(x, bed.depth, gz), if (x.toInt() % 50 == 0) line else faint); x += 10f
            }
            var y = 0f
            while (y <= bed.depth + 0.01f) {
                b.line(Vec3(0f, y, gz), Vec3(bed.width, y, gz), if (y.toInt() % 50 == 0) line else faint); y += 10f
            }
            b.line(Vec3(bed.width, 0f, gz), Vec3(bed.width, bed.depth, gz), line)
            b.line(Vec3(0f, bed.depth, gz), Vec3(bed.width, bed.depth, gz), line)
            for (area in bed.excluded) {
                if (area.size >= 3) b.polygon(area.map { Vec3(it.x, it.y, 0.02f) }, OrcaLook.EXCLUDED)
            }
            val o = b.build()
            val data = FloatArray(o.triangles.size + o.lines.size)
            o.triangles.copyInto(data)
            o.lines.copyInto(data, o.triangles.size)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, plateVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, floats(data), GLES30.GL_STATIC_DRAW)
            plateTris = o.triangles.size / 7
            plateLines = o.lines.size / 7
            plateKey = key
        }
        GLES30.glUseProgram(colour)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(colour, "u_mvp"), 1, false, vp.m, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(colour, "u_alpha"), alpha)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, plateVbo)
        bindColourAttribs()
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(1f, 1f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, plateTris)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glDrawArrays(GLES30.GL_LINES, plateTris, plateLines)
        GLES30.glDisableVertexAttribArray(2)
    }

    private fun drawOverlay(o: Overlay, vp: Mat4, depth: Boolean) {
        val data = FloatArray(o.triangles.size + o.lines.size)
        o.triangles.copyInto(data)
        o.lines.copyInto(data, o.triangles.size)
        GLES30.glUseProgram(colour)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(colour, "u_mvp"), 1, false, vp.m, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(colour, "u_alpha"), 1f)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, overlayVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, floats(data), GLES30.GL_STREAM_DRAW)
        bindColourAttribs()
        if (!depth) GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, o.triangles.size / 7)
        GLES30.glDrawArrays(GLES30.GL_LINES, o.triangles.size / 7, o.lines.size / 7)
        if (!depth) GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisableVertexAttribArray(2)
    }

    private fun bindColourAttribs() {
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 28, 0)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, 28, 12)
    }

    private fun gpuMesh(mesh: Mesh): GpuMesh? {
        meshes[mesh]?.let { return it }
        if (mesh.triangleCount == 0) return null
        val shape = mesh.welded
        val ids = IntArray(2)
        GLES30.glGenBuffers(2, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, shape.corners.size * 4, floats(shape.corners), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[1])
        val ib = ByteBuffer.allocateDirect(shape.triangles.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().put(shape.triangles).also { it.position(0) }
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, shape.triangles.size * 4, ib, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        // Drop meshes no frame uses any more (a closed model), so their memory goes back.
        val inUse = frame?.let { f -> f.objects.map { it.mesh } + listOfNotNull(f.bed.model) }.orEmpty() + cube
        val stale = meshes.keys.filter { k -> inUse.none { it === k } }
        for (k in stale) meshes.remove(k)?.let { GLES30.glDeleteBuffers(2, intArrayOf(it.vbo, it.ibo), 0) }
        return GpuMesh(ids[0], ids[1], shape.triangles.size).also { meshes[mesh] = it }
    }

    // ---- The layer preview ----

    /**
     * The two long sides of a line's box that face the eye, as 4 triangles on 6 corners; a_corner = (along 0..1, across,
     * up), where 1 is the side that's seen and -1 the one behind: the shader works out which is which for each line. The
     * box has 8 corners and 8 triangles, but half of it can never be seen.
     */
    private fun uploadBox() {
        val corners = floatArrayOf(
            0f, 1f, -1f, 1f, 1f, -1f, // the seen side's far edge
            0f, 1f, 1f, 1f, 1f, 1f, // the edge both share
            0f, -1f, 1f, 1f, -1f, 1f, // the seen face's far edge
        )
        val indices = shortArrayOf(0, 1, 2, 2, 1, 3, 2, 3, 4, 4, 3, 5)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, boxVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, corners.size * 4, floats(corners), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, boxIbo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 2, shorts(indices), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        boxIndices = indices.size
    }

    @OptIn(ExperimentalCoroutinesApi::class) // getCompleted, once it is
    private fun drawPaths(pv: PreviewView, camera: OrbitCamera, view: Mat4, proj: Mat4) {
        linesDrawn = 0
        val p = pv.preview
        var gp = paths
        if (gp == null || gp.preview !== p) {
            gp?.let { it.buffers.toIntArray().let { ids -> GLES30.glDeleteBuffers(ids.size, ids, 0) }; it.prep.cancel() }
            gp = uploadPaths(p)
            paths = gp
        }
        if (p.layers.isEmpty()) return
        gp.sorting?.takeIf { it.isCompleted }?.let { sorting ->
            gp.sorting = null
            if (sorting.isCancelled) return@let
            val done = sorting.getCompleted() ?: return@let
            gp.shell = upload(done.shell.lines)
            gp.inside = upload(done.inside.lines)
            gp.buffers += listOf(gp.shell, gp.inside)
            // Only where each layer begins is still needed here.
            gp.split = PreviewPaths.Split(PreviewPaths.ByLayer(ShortArray(0), done.shell.from), PreviewPaths.ByLayer(ShortArray(0), done.inside.from))
        }
        val mvp = proj * view
        val shown = pv.minLayer.coerceIn(0, p.layers.lastIndex)..pv.maxLayer.coerceIn(pv.minLayer.coerceIn(0, p.layers.lastIndex), p.layers.lastIndex)
        // Close up most layers are above or below the screen: those aren't sent at all.
        val inView = gp.packed.visibleLayers(mvp) ?: return
        val top = p.layers[shown.last]
        val endMove = top.firstMove + if (pv.movesInTopLayer < 0) top.moveCount else pv.movesInTopLayer.coerceIn(0, top.moveCount)

        GLES30.glUseProgram(path)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(path, "u_mvp"), 1, false, mvp.m, 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(path, "u_mv"), 1, false, view.m, 0)
        GLES30.glUniformMatrix3fv(GLES30.glGetUniformLocation(path, "u_nrm"), 1, false, view.normalMatrix3(), 0)
        val packed = gp.packed
        GLES30.glUniform3f(GLES30.glGetUniformLocation(path, "u_min"), packed.min.x, packed.min.y, packed.min.z)
        GLES30.glUniform3f(GLES30.glGetUniformLocation(path, "u_size"), packed.size.x, packed.size.y, packed.size.z)
        camera.eye.let { GLES30.glUniform3f(GLES30.glGetUniformLocation(path, "u_eye"), it.x, it.y, it.z) }
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(path, "u_palette"), 32, palette, 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(path, "u_hidden"), pv.hiddenRoles.fold(0) { acc, r -> acc or (1 shl r) })
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, boxVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, boxIbo)

        for (d in packed.plan(shown.first, shown.last, endMove, inView, gp.split.takeIf { pv.hiddenRoles.isEmpty() }, turning)) {
            drawInstances(when (d.set) { PreviewPaths.Lines.ALL -> gp.lines; PreviewPaths.Lines.SHELL -> gp.shell; PreviewPaths.Lines.INSIDE -> gp.inside }, d.from, d.to)
        }
        if (pv.showTravel) packed.travelRange(p.layers[shown.first].firstMove, endMove).let { drawInstances(gp.travels, it.first, it.last + 1) }

        for (loc in 3..4) { GLES30.glVertexAttribDivisor(loc, 0); GLES30.glDisableVertexAttribArray(loc) }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun drawInstances(vbo: Int, from: Int, to: Int) {
        val count = to - from
        if (count <= 0) return
        linesDrawn += count
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val stride = PreviewPaths.SHORTS * 2
        val base = from * stride
        GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 4, GLES30.GL_UNSIGNED_SHORT, true, stride, base)
        GLES30.glEnableVertexAttribArray(4); GLES30.glVertexAttribPointer(4, 4, GLES30.GL_UNSIGNED_SHORT, true, stride, base + 8)
        for (loc in 3..4) GLES30.glVertexAttribDivisor(loc, 1)
        GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, boxIndices, GLES30.GL_UNSIGNED_SHORT, 0, count)
    }

    private fun uploadPaths(p: Preview): GpuPaths {
        val began = System.nanoTime()
        val prep = PreviewPrep.take(p)
        val packed = runBlocking { prep.paths.await() }
        val built = System.nanoTime()
        val gp = GpuPaths(prep, p, packed, upload(packed.lines), upload(packed.travels))
        packed.handedOver()
        Log.i(TAG, "preview: ${packed.lineCount} extrusions, ${packed.travelCount} travels, ${p.layers.size} layers; waited %.0f ms, uploaded in %.0f ms"
            .format((built - began) / 1e6, (System.nanoTime() - built) / 1e6))
        gp.sorting = prep.split
        prep.split.invokeOnCompletion { wantFrame() }
        return gp
    }

    private fun upload(set: ShortArray): Int {
        val id = IntArray(1)
        GLES30.glGenBuffers(1, id, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, id[0])
        // In pieces: Android takes a direct buffer out of the app's own memory, and a big slice's is 70 MB.
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, set.size * 2, null, GLES30.GL_STATIC_DRAW)
        val piece = ByteBuffer.allocateDirect(minOf(set.size, PIECE) * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        var at = 0
        while (at < set.size) {
            val n = minOf(PIECE, set.size - at)
            piece.clear()
            piece.put(set, at, n)
            piece.position(0)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, at * 2, n * 2, piece)
            at += n
        }
        return id[0]
    }

    /** The roles' colours, and the travels' in the last place. */
    private val palette = FloatArray(32 * 3) { k ->
        val role = k / 3
        val c = if (role == PreviewPaths.TRAVEL) PreviewRoles.TRAVEL_COLOUR else PreviewRoles.colours.getOrElse(role) { PreviewRoles.colours[0] }
        when (k % 3) { 0 -> r(c); 1 -> g(c); else -> b(c) }
    }

    private fun shorts(a: ShortArray): ShortBuffer =
        ByteBuffer.allocateDirect(a.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().put(a).also { it.position(0) }

    private fun floats(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(a).also { it.position(0) }

    private fun r(c: Int) = ((c shr 16) and 0xFF) / 255f
    private fun g(c: Int) = ((c shr 8) and 0xFF) / 255f
    private fun b(c: Int) = (c and 0xFF) / 255f
    private fun a(c: Int) = ((c ushr 24) and 0xFF) / 255f

    companion object {
        private const val PIECE = 1 shl 20
        private const val TAG = "OrcaSlicer3D"
        /** How much of the plate still shows when looking up through it (Orca draws it faint from below). */
        private const val PLATE_FROM_BELOW = 0.35f
        /** An object off the plate: clearly see-through (55 % looked merely darker on the grey). */
        private const val OFF_PLATE_ALPHA = 0x66
        /** A colour that isn't loaded: a bit see-through, less so than an object off the plate. */
        private const val NOT_LOADED_ALPHA = 0xB0
        /** from xyz, to xyz, width, height, rgba, role */
    }
}
