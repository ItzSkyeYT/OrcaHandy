package dev.skye.orcahandy.core.taste

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * What you did, made into a profile (§6.4), recomputed from the log (cheap: a few thousand sparse vectors):
 *
 * - [likes]: the decayed, weighted sum of the word vectors of everything with a positive weight, normalised, with its
 *   strength `L = tanh(total positive weight / 10)`; [dislikes] the same for negative weights with `D`.
 * - [categoryLove], [tagLove], [designerLove]: decayed sums per key, squashed with `tanh(x / 5)`.
 * - Your own interests (Settings) count as a lasting like of strength × 5 for their tag or category, and their words as
 *   strength × 3 in the likes; removed interests (§7 ×) are zero, their words taken out of the likes.
 */
internal class Profile(
    val likes: FloatArray?,
    val dislikes: FloatArray?,
    val l: Float,
    val d: Float,
    val categoryLove: Map<String, Float>,
    val tagLove: Map<String, Float>,
    val designerLove: Map<String, Float>,
    /** Models you have (downloaded, printed, liked, saved): the "already had" filter. */
    val had: Set<String>,
    /** Models liked, downloaded or printed in the last 90 days, with the strongest thing done: for Related (§6.2). */
    val recentPositive: Map<String, TasteEventKind>,
    /** Keys of your own interests (`tag:…`, `cat:…`), for "Why this?". */
    val explicitKeys: Set<String>,
) {
    val empty: Boolean get() = likes == null && categoryLove.isEmpty() && tagLove.isEmpty() && designerLove.isEmpty()

    companion object {
        private const val RECENT_MS = 90 * DAY_MS

        fun build(st: TasteState, idf: Idf, nowMs: Long): Profile {
            val s = st.settings
            var likes: FloatArray? = null
            var dislikes: FloatArray? = null
            var pos = 0.0
            var neg = 0.0
            val cat = HashMap<String, Double>()
            val tag = HashMap<String, Double>()
            val des = HashMap<String, Double>()
            val had = HashSet<String>()
            val recent = HashMap<String, TasteEventKind>()
            val vectors = HashMap<String, SparseVector>()

            fun vec(ref: ItemRef): SparseVector = vectors.getOrPut(ref.id) { idf.vector(ref.counts) }
            fun addTo(target: FloatArray, v: SparseVector, w: Double) {
                val wf = w.toFloat()
                for (k in v.slots.indices) target[v.slots[k]] += v.values[k] * wf
            }
            fun like(v: SparseVector, w: Double) {
                if (v.size == 0) return
                if (w > 0) {
                    addTo(likes ?: FloatArray(Words.SLOTS).also { likes = it }, v, w)
                    pos += w
                } else {
                    addTo(dislikes ?: FloatArray(Words.SLOTS).also { dislikes = it }, v, -w)
                    neg += -w
                }
            }
            fun MutableMap<String, Double>.bump(key: String?, w: Double) {
                if (key.isNullOrEmpty()) return
                this[key] = (this[key] ?: 0.0) + w
            }

            for (e in st.events) {
                val sw = e.kind.learn
                if (sw != null && !s.learning(sw)) continue
                val w = e.weightAt(nowMs)
                if (e.kind == TasteEventKind.INTEREST_PICKED) {
                    cat.bump(e.categoryId, w)
                    continue
                }
                val ref = e.itemId?.let { st.items[it] } ?: continue
                when (e.kind) {
                    TasteEventKind.NOT_INTERESTED -> {
                        like(vec(ref), w)
                        for (t in ref.tagKeys.take(3)) tag.bump(t, -1.5)
                        for (c in ref.categories) cat.bump(c.id, -1.5)
                        des.bump(ref.designerId, -1.5)
                    }
                    TasteEventKind.FEWER_FROM_DESIGNER -> des.bump(ref.designerId, w)
                    else -> {
                        if (e.kind.had) had += ref.id
                        if (w == 0.0) continue
                        like(vec(ref), w)
                        for (t in ref.tagKeys.take(10)) tag.bump(t, w)
                        for (c in ref.categories) cat.bump(c.id, w)
                        des.bump(ref.designerId, w)
                        if (w > 0 && !e.isOpen && e.kind != TasteEventKind.SEARCHED && nowMs - e.atMs <= RECENT_MS) {
                            val was = recent[ref.id]
                            if (was == null || e.kind.weight > was.weight) recent[ref.id] = e.kind
                        }
                    }
                }
            }

            val explicit = HashSet<String>()
            for (i in st.interests) {
                val strength = i.strength.coerceIn(-1f, 1f).toDouble()
                if (strength == 0.0 || i.key in st.removed) continue
                explicit += i.key
                if (i.categoryId != null) cat.bump(i.categoryId, 5 * strength) else tag.bump(Words.key(i.label), 5 * strength)
                like(idf.vector(Words.counts(listOf(i.label))), 3 * strength)
            }

            for (key in st.removed) {
                val id = key.substringAfter(':')
                when {
                    key.startsWith("tag:") -> {
                        tag.remove(id)
                        likes?.let { zero(it, Words.counts(listOf(id))) }
                    }
                    key.startsWith("cat:") -> {
                        cat.remove(id)
                        val name = st.categoryNames[id]
                        if (name != null) likes?.let { zero(it, Words.counts(listOf(name))) }
                    }
                    key.startsWith("designer:") -> des.remove(id)
                }
            }

            return Profile(
                likes = likes?.let(::unit),
                dislikes = dislikes?.let(::unit),
                l = tanh(pos / 10).toFloat(),
                d = tanh(neg / 10).toFloat(),
                categoryLove = squash(cat),
                tagLove = squash(tag),
                designerLove = squash(des),
                had = had,
                recentPositive = recent,
                explicitKeys = explicit,
            )
        }

        private fun zero(dense: FloatArray, v: SparseVector) {
            for (slot in v.slots) dense[slot] = 0f
        }

        /** Scaled to length 1, or null when nothing is left. */
        private fun unit(dense: FloatArray): FloatArray? {
            var s = 0.0
            for (x in dense) s += x.toDouble() * x
            if (s <= 1e-12) return null
            val n = sqrt(s).toFloat()
            for (k in dense.indices) dense[k] /= n
            return dense
        }

        private fun squash(m: Map<String, Double>): Map<String, Float> {
            val out = HashMap<String, Float>(m.size)
            for ((k, v) in m) {
                val x = tanh(v / 5).toFloat()
                if (abs(x) > 1e-6f) out[k] = x
            }
            return out
        }
    }
}
