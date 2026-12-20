package dev.skye.orcahandy.core.slicer.scene


/** Collects triangles, dropping degenerate and non-finite ones. */
private class TriangleSink(expected: Int = 1024) {
    private var data = FloatArray(expected * 9)
    private var size = 0
    var dropped = 0
        private set

    fun add(
        ax: Float, ay: Float, az: Float,
        bx: Float, by: Float, bz: Float,
        cx: Float, cy: Float, cz: Float,
    ) {
        if (!(ax.isFinite() && ay.isFinite() && az.isFinite() && bx.isFinite() && by.isFinite() && bz.isFinite() &&
                cx.isFinite() && cy.isFinite() && cz.isFinite())
        ) {
            dropped++
            return
        }
        // Zero area (two corners alike, or all three in a line) within rounding.
        val ux = (bx - ax).toDouble(); val uy = (by - ay).toDouble(); val uz = (bz - az).toDouble()
        val wx = (cx - ax).toDouble(); val wy = (cy - ay).toDouble(); val wz = (cz - az).toDouble()
        val nx = uy * wz - uz * wy; val ny = uz * wx - ux * wz; val nz = ux * wy - uy * wx
        val cross2 = nx * nx + ny * ny + nz * nz
        val edge2 = maxOf(ux * ux + uy * uy + uz * uz, wx * wx + wy * wy + wz * wz)
        if (cross2 <= 1e-24 * edge2 * edge2 || cross2 == 0.0) {
            dropped++
            return
        }
        if (size + 9 > data.size) data = data.copyOf(maxOf(data.size * 2, size + 9))
        data[size] = ax; data[size + 1] = ay; data[size + 2] = az
        data[size + 3] = bx; data[size + 4] = by; data[size + 5] = bz
        data[size + 6] = cx; data[size + 7] = cy; data[size + 8] = cz
        size += 9
    }

    val count: Int get() = size / 9

    fun toMesh(): Mesh = Mesh(if (size == data.size) data else data.copyOf(size))
}

/** STL files, binary or ASCII. */
object StlReader {
    /**
     * The triangles of an STL file. Binary when the size matches the triangle count in its
     * header, even if it starts with "solid" (many exporters write that); otherwise ASCII.
     * Degenerate triangles are dropped; [MeshFormatException] when nothing usable is left.
     */
    fun read(bytes: ByteArray): Mesh {
        if (bytes.isEmpty()) throw MeshFormatException("The STL file is empty")
        if (bytes.size >= 84) {
            val count = intLe(bytes, 80).toLong() and 0xffffffffL
            if (84L + count * 50L == bytes.size.toLong()) return readBinary(bytes, count.toInt())
        }
        if (looksAscii(bytes)) return readAscii(bytes)
        if (bytes.size >= 84) {
            // Binary with junk after the triangles, or a header count that's too small.
            val count = intLe(bytes, 80).toLong() and 0xffffffffL
            if (count > 0 && 84L + count * 50L <= bytes.size.toLong()) return readBinary(bytes, count.toInt())
        }
        throw MeshFormatException("This isn't an STL file")
    }

    private fun looksAscii(bytes: ByteArray): Boolean {
        var i = 0
        // Skip a UTF-8 byte order mark and leading blanks.
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) i = 3
        while (i < bytes.size && bytes[i].toInt().toChar().isWhitespace()) i++
        if (bytes.size - i < 5) return false
        return latin1(bytes, i, 5).equals("solid", ignoreCase = true)
    }

    private fun readBinary(bytes: ByteArray, count: Int): Mesh {
        if (count == 0) throw MeshFormatException("The STL file has no triangles")
                val sink = TriangleSink(count)
        var off = 84 + 12 // skip each triangle's stored normal: ours come from the corners
        for (t in 0 until count) {
            sink.add(
                floatLe(bytes, off), floatLe(bytes, off + 4), floatLe(bytes, off + 8),
                floatLe(bytes, off + 12), floatLe(bytes, off + 16), floatLe(bytes, off + 20),
                floatLe(bytes, off + 24), floatLe(bytes, off + 28), floatLe(bytes, off + 32),
            )
            off += 50
        }
        if (sink.count == 0) throw MeshFormatException("The STL file has no usable triangles")
        return sink.toMesh()
    }

    private fun readAscii(bytes: ByteArray): Mesh {
        val text = latin1(bytes, 0, bytes.size)
        val tokens = Tokens(text)
        val sink = TriangleSink()
        val facet = ArrayList<Float>(12)
        var sawFacet = false
        while (true) {
            val word = tokens.next() ?: break
            when {
                word.equals("facet", ignoreCase = true) -> { facet.clear(); sawFacet = true }
                word.equals("vertex", ignoreCase = true) -> {
                    repeat(3) {
                        val v = tokens.next()?.toFloatOrNull() ?: throw MeshFormatException("A vertex in the STL file isn't three numbers")
                        facet.add(v)
                    }
                }
                word.equals("endfacet", ignoreCase = true) -> {
                    addPolygon(facet, sink)
                    facet.clear()
                }
            }
        }
        if (!sawFacet || sink.count == 0) throw MeshFormatException("The STL file has no triangles")
        return sink.toMesh()
    }

    /** A facet's corners, fanned into triangles (a proper facet has exactly three). */
    private fun addPolygon(c: List<Float>, sink: TriangleSink) {
        val n = c.size / 3
        for (k in 1 until n - 1) {
            sink.add(c[0], c[1], c[2], c[k * 3], c[k * 3 + 1], c[k * 3 + 2], c[k * 3 + 3], c[k * 3 + 4], c[k * 3 + 5])
        }
    }
}

/** Wavefront OBJ: vertices and faces only (textures, normals, groups and materials are ignored). */
object ObjReader {
    /**
     * The triangles of an OBJ file: `v` lines and `f` lines, polygons fanned from their first
     * corner, 1-based and negative (relative) indices, and the v/vt/vn, v//vn and v/vt forms.
     */
    fun read(text: String): Mesh {
        val vx = ArrayList<Float>()
        val sink = TriangleSink()
        var lineNo = 0
        var faces = 0
        val corners = ArrayList<Int>()
        for (raw in text.lineSequence()) {
            lineNo++
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val parts = line.split(WHITESPACE)
            when (parts[0]) {
                "v" -> {
                    if (parts.size < 4) throw MeshFormatException("Line $lineNo: a vertex needs x, y and z")
                    for (k in 1..3) {
                        vx.add(parts[k].toFloatOrNull() ?: throw MeshFormatException("Line $lineNo: \"${parts[k]}\" isn't a number"))
                    }
                }
                "f" -> {
                    if (parts.size < 4) throw MeshFormatException("Line $lineNo: a face needs at least three corners")
                    corners.clear()
                    val vertexCount = vx.size / 3
                    for (k in 1 until parts.size) {
                        val ref = parts[k].substringBefore('/')
                        val idx = ref.toIntOrNull() ?: throw MeshFormatException("Line $lineNo: \"${parts[k]}\" isn't a vertex number")
                        val i = when {
                            idx > 0 -> idx - 1
                            idx < 0 -> vertexCount + idx
                            else -> throw MeshFormatException("Line $lineNo: vertex numbers start at 1")
                        }
                        if (i !in 0 until vertexCount) throw MeshFormatException("Line $lineNo: there is no vertex $idx")
                        corners.add(i)
                    }
                    faces++
                    for (k in 1 until corners.size - 1) {
                        val a = corners[0] * 3; val b = corners[k] * 3; val c = corners[k + 1] * 3
                        sink.add(vx[a], vx[a + 1], vx[a + 2], vx[b], vx[b + 1], vx[b + 2], vx[c], vx[c + 1], vx[c + 2])
                    }
                }
            }
        }
        if (faces == 0) throw MeshFormatException("The OBJ file has no faces")
        if (sink.count == 0) throw MeshFormatException("The OBJ file has no usable faces")
        return sink.toMesh()
    }

    private val WHITESPACE = Regex("\\s+")
}

/** Picks the reader by the file's name. */
object ModelReader {
    fun read(fileName: String, bytes: ByteArray): Mesh = when (fileName.substringAfterLast('.', "").lowercase()) {
        "obj" -> ObjReader.read(bytes.decodeToString())
        "stl" -> StlReader.read(bytes)
        else -> throw MeshFormatException("Only STL and OBJ models can be opened here")
    }
}

/** Whitespace-separated words of a text, without splitting it all at once. */
private class Tokens(private val s: String) {
    private var i = 0

    fun next(): String? {
        while (i < s.length && s[i].isWhitespace()) i++
        if (i >= s.length) return null
        val start = i
        while (i < s.length && !s[i].isWhitespace()) i++
        return s.substring(start, i)
    }
}

// Little-endian numbers and Latin-1 text by hand, as ByteBuffer and ISO_8859_1 did on the JVM (shared core, 12 Dec).
private fun intLe(b: ByteArray, at: Int): Int =
    (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
        ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

private fun floatLe(b: ByteArray, at: Int): Float = Float.fromBits(intLe(b, at))

private fun latin1(b: ByteArray, from: Int, length: Int): String =
    buildString(length) { for (i in from until from + length) append((b[i].toInt() and 0xFF).toChar()) }
