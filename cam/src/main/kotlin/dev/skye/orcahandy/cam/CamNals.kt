package dev.skye.orcahandy.cam

/** The NAL units of an H.264 Annex B buffer (start codes 00 00 01 or 00 00 00 01), without their start codes. */
internal fun annexBNals(data: ByteArray): List<ByteArray> {
    val starts = ArrayList<Pair<Int, Int>>() // where a start code begins, where its NAL begins
    var i = 0
    while (i + 2 < data.size) {
        if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
            if (data[i + 2].toInt() == 1) {
                starts += i to i + 3
                i += 3
                continue
            }
            if (i + 3 < data.size && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                starts += i to i + 4
                i += 4
                continue
            }
        }
        i++
    }
    if (starts.isEmpty()) return if (data.isEmpty()) emptyList() else listOf(data)
    return starts.mapIndexedNotNull { n, (_, from) ->
        val to = if (n + 1 < starts.size) starts[n + 1].first else data.size
        if (to > from) data.copyOfRange(from, to) else null
    }
}

internal fun nalType(nal: ByteArray): Int = if (nal.isEmpty()) -1 else nal[0].toInt() and 0x1F
