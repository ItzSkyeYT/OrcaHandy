package dev.skye.orcahandy.app.slicer

import dev.skye.orcahandy.core.slicer.scene.Mat4
import dev.skye.orcahandy.core.slicer.scene.Mesh
import java.security.MessageDigest

/**
 * Everything that makes a slice what it is, as one short text kept with it: the same again is the slice there already is,
 * also after the app was closed. Not names: those are only the file's.
 */
object SliceKey {
    class Thing(val mesh: Mesh, val transform: Mat4, val spool: Int, val overrides: Map<String, String>)

    fun of(
        /** Which engine and which presets: an update of either slices again. */
        engine: String, presets: String,
        machine: String, process: String, bed: String,
        /** The spools in use, preset and colour, in the things' numbering from 0. */
        spools: List<Pair<String?, String?>>,
        overrides: Map<String, String>, things: List<Thing>,
        tower: Any?, flushVolumes: List<*>?, flushMultiplier: Any?,
    ): String {
        val b = StringBuilder("1|")
        fun text(v: Any?) { val t = v.toString(); b.append(t.length).append(':').append(t).append('|') }
        fun all(m: Map<String, String>) { b.append(m.size).append('|'); for ((k, v) in m.toSortedMap()) { text(k); text(v) } }
        for (v in listOf(engine, presets, machine, process, bed, spools.size)) text(v)
        for ((preset, colour) in spools) { text(preset); text(colour) }
        all(overrides)
        for (t in things) {
            text(t.mesh.print)
            text(t.spool)
            for (v in t.transform.m) b.append(Math.round(v * 10_000.0)).append(',')
            all(t.overrides)
        }
        // With one spool there's no tower and nothing to flush.
        if (spools.size > 1) { text(tower); text(flushVolumes); text(flushMultiplier) }
        return MessageDigest.getInstance("SHA-256").digest(b.toString().toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
