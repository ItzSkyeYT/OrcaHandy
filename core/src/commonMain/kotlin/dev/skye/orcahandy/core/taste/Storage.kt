package dev.skye.orcahandy.core.taste

import dev.skye.orcahandy.core.log.OrcaLog
import dev.skye.orcahandy.core.JsonValue
import dev.skye.orcahandy.core.StrictJsonParser
import kotlin.math.roundToLong

/**
 * Taste's state as one JSON text (§3.6: the app keeps it in `noBackupFilesDir/taste/`), versioned. Reading never throws:
 * unknown fields are ignored, a damaged entry is left out, and a text that isn't Taste's JSON at all gives an empty state.
 */
internal object Storage {
    const val VERSION = 1

    // ---- writing ----

    fun encode(st: TasteState): String {
        val w = JsonOut()
        w.obj {
            field("v") { num(VERSION.toLong()) }
            field("settings") { settings(st.settings) }
            field("interests") {
                arr(st.interests) { i ->
                    obj {
                        field("label") { str(i.label) }
                        field("strength") { num(i.strength) }
                        i.categoryId?.let { c -> field("cat") { str(c) } }
                    }
                }
            }
            field("gear") { arr(st.gear) { str(it) } }
            field("removed") { arr(st.removed.toList()) { str(it) } }
            field("hidden") { arr(st.hidden.entries.toList()) { (id, t) -> obj { field("id") { str(id) }; field("t") { num(t) } } } }
            field("events") {
                arr(st.events) { e ->
                    obj {
                        field("k") { str(e.kind.wire) }
                        e.itemId?.let { field("id") { str(it) } }
                        field("t") { num(e.atMs) }
                        if (e.dwellMs != 0L) field("dw") { num(e.dwellMs) }
                        if (e.surface != Surface.OTHER) field("sf") { str(e.surface.wire) }
                        e.categoryId?.let { field("cat") { str(it) } }
                    }
                }
            }
            field("items") { arr(st.items.values.toList()) { ref(it) } }
            field("seen") {
                arr(st.seen.entries.toList()) { (id, s) ->
                    obj {
                        field("id") { str(id) }
                        field("n") { num(s.times.toLong()) }
                        field("first") { num(s.firstMs) }
                        field("last") { num(s.lastMs) }
                        field("pos") { num(s.position.toLong()) }
                        field("fy") { bool(s.inForYou) }
                        field("open") { bool(s.opened) }
                    }
                }
            }
            st.weights?.let { lw ->
                field("weights") {
                    obj {
                        for (f in TasteFeature.entries) field(f.wire) { num(lw.w[f.ordinal]) }
                        field("intercept") { num(lw.intercept) }
                        field("trained") { num(lw.trainedMs) }
                        field("samples") { num(lw.samples.toLong()) }
                    }
                }
            }
            field("rates") {
                obj {
                    for (s in Surface.entries) {
                        val shown = st.shown[s] ?: 0L
                        val opened = st.opened[s] ?: 0L
                        if (shown != 0L || opened != 0L) field(s.wire) { obj { field("shown") { num(shown) }; field("opened") { num(opened) } } }
                    }
                }
            }
            field("categories") { obj { for ((id, name) in st.categoryNames) field(id) { str(name) } } }
            field("turn") { num(st.turn.toLong()) }
            field("pool") {
                obj {
                    field("top") { num(st.pool.lastTopUpMs) }
                    field("items") {
                        arr(st.pool.entries.values.toList()) { e ->
                            obj {
                                field("first") { num(e.firstMs) }
                                field("last") { num(e.lastMs) }
                                field("item") { item(e.item) }
                            }
                        }
                    }
                }
            }
        }
        return w.toString()
    }

    private fun JsonOut.settings(s: TasteSettings) = obj {
        field("mode") { str(s.mode.wire) }
        field("learn") { obj { for (l in LearnSwitch.entries) field(l.wire) { bool(s.learns(l)) } } }
        field("things") { obj { for (t in ThingSwitch.entries) field(t.wire) { bool(s.uses(t)) } } }
        field("askLikeMine") { bool(s.askForThingsLikeMine) }
        field("mature") { bool(s.showMature) }
    }

    private fun JsonOut.categories(cs: List<TasteCategory>) = arr(cs) { c -> obj { field("id") { str(c.id) }; field("name") { str(c.name) } } }

    private fun JsonOut.ref(r: ItemRef) = obj {
        field("id") { str(r.id) }
        field("title") { str(r.title) }
        if (r.tags.isNotEmpty()) field("tags") { arr(r.tags) { str(it) } }
        if (r.categories.isNotEmpty()) field("cats") { categories(r.categories) }
        r.designerId?.let { field("did") { str(it) } }
        r.designerName?.let { field("dname") { str(it) } }
        if (r.summary.isNotEmpty()) field("summary") { str(r.summary) }
    }

    private fun JsonOut.item(i: TasteItem) = obj {
        field("id") { str(i.id) }
        field("title") { str(i.title) }
        if (i.tags.isNotEmpty()) field("tags") { arr(i.tags) { str(it) } }
        i.designerId?.let { field("did") { str(it) } }
        i.designerName?.let { field("dname") { str(it) } }
        if (i.categories.isNotEmpty()) field("cats") { categories(i.categories) }
        field("likes") { num(i.likes.toLong()) }
        field("colls") { num(i.collections.toLong()) }
        field("dls") { num(i.downloads.toLong()) }
        field("prints") { num(i.prints.toLong()) }
        if (i.comments != 0) field("comments") { num(i.comments.toLong()) }
        if (i.boosts != 0) field("boosts") { num(i.boosts.toLong()) }
        if (i.staffPick) field("staff") { bool(true) }
        if (i.nsfw) field("nsfw") { bool(true) }
        i.licence?.let { field("lic") { str(it) } }
        i.createdMs?.let { field("created") { num(it) } }
        val fw = i.fetchedWith
        if (fw != FetchedWith.NONE) field("fw") {
            obj {
                if (fw.printerCodes.isNotEmpty()) field("printers") { arr(fw.printerCodes.toList()) { str(it) } }
                fw.multiColour?.let { field("multi") { bool(it) } }
                fw.maxSeconds?.let { field("maxs") { num(it) } }
                if (fw.relatedTo.isNotEmpty()) field("rel") { obj { for ((k, v) in fw.relatedTo) field(k) { num(v.toLong()) } } }
            }
        }
        i.details?.let { d ->
            field("det") {
                obj {
                    if (d.summary.isNotEmpty()) field("summary") { str(d.summary) }
                    if (d.rawFiles) field("raw") { bool(true) }
                    d.makes?.let { field("makes") { num(it.toLong()) } }
                    field("profiles") {
                        arr(d.profiles) { p ->
                            obj {
                                p.printerCode?.let { field("printer") { str(it) } }
                                if (p.otherPrinterCodes.isNotEmpty()) field("others") { arr(p.otherPrinterCodes) { str(it) } }
                                p.nozzle?.let { field("nozzle") { num(it) } }
                                if (p.needAms) field("ams") { bool(true) }
                                p.colours?.let { field("colours") { num(it.toLong()) } }
                                if (p.filamentTypes.isNotEmpty()) field("fil") { arr(p.filamentTypes) { str(it) } }
                                p.seconds?.let { field("s") { num(it) } }
                                p.grams?.let { field("g") { num(it) } }
                                if (p.ratingCount != 0) {
                                    field("rt") { num(p.ratingTotal) }
                                    field("rc") { num(p.ratingCount.toLong()) }
                                }
                                if (p.official) field("official") { bool(true) }
                            }
                        }
                    }
                }
            }
        }
    }

    // ---- reading ----

    /** The state in [text], or null when it isn't Taste's JSON (damaged, cut off, something else). */
    fun decode(text: String): TasteState? {
        val root = try {
            StrictJsonParser.parse(text, 32) as? JsonValue.Obj
        } catch (e: Exception) {
            OrcaLog.failed("OrcaTaste", "reading what For you knows (not JSON)", e)
            null
        } ?: return null
        return try {
            read(root)
        } catch (e: Exception) {
            OrcaLog.failed("OrcaTaste", "reading what For you knows (a part is wrong)", e)
            null
        }
    }

    private fun read(root: JsonValue.Obj): TasteState? {
        val v = root.long("v") ?: return null
        if (v < 1) return null
        val st = TasteState()
        root.obj("settings")?.let { st.settings = settings(it) }
        for (o in root.objs("interests")) {
            val label = o.str("label")?.takeIf { it.isNotBlank() } ?: continue
            st.interests += ExplicitInterest(label, (o.double("strength") ?: 1.0).toFloat().coerceIn(-1f, 1f), o.str("cat"))
        }
        st.gear += root.strs("gear").filter { it.isNotBlank() }
        st.removed += root.strs("removed")
        for (o in root.objs("hidden")) {
            val id = o.str("id") ?: continue
            st.hidden[id] = o.long("t") ?: 0L
        }
        for (o in root.objs("events")) {
            val kind = TasteEventKind.of(o.str("k")) ?: continue
            val id = o.str("id")
            val cat = o.str("cat")
            if (id == null && cat == null) continue
            st.events += TasteEvent(kind, id, o.long("t") ?: continue, o.long("dw") ?: 0L, Surface.of(o.str("sf")), cat)
        }
        for (o in root.objs("items")) {
            val r = ref(o) ?: continue
            st.items[r.id] = r
        }
        for (o in root.objs("seen")) {
            val id = o.str("id") ?: continue
            val last = o.long("last") ?: continue
            st.seen[id] = SeenEntry(
                times = (o.long("n") ?: 0L).toInt().coerceAtLeast(0), firstMs = o.long("first") ?: last, lastMs = last,
                position = (o.long("pos") ?: -1L).toInt(), inForYou = o.bool("fy") == true, opened = o.bool("open") == true,
            )
        }
        root.obj("weights")?.let { o ->
            val w = FloatArray(TasteFeature.COUNT) { k ->
                val f = TasteFeature.entries[k]
                Learner.clamp((o.double(f.wire) ?: f.handWeight.toDouble()).toFloat(), f.handWeight)
            }
            val b = o.double("intercept")?.toFloat()
            if (b != null && b.isFinite()) st.weights = LearnedWeights(w, b, o.long("trained") ?: 0L, (o.long("samples") ?: 0L).toInt())
        }
        root.obj("rates")?.let { o ->
            for (s in Surface.entries) o.obj(s.wire)?.let { r ->
                r.long("shown")?.let { st.shown[s] = it }
                r.long("opened")?.let { st.opened[s] = it }
            }
        }
        root.obj("categories")?.let { o -> for ((id, name) in o.fields) if (name is JsonValue.Str) st.categoryNames[id] = name.value }
        st.turn = (root.long("turn") ?: 0L).toInt().coerceAtLeast(0)
        root.obj("pool")?.let { p ->
            st.pool.lastTopUpMs = p.long("top") ?: 0L
            for (o in p.objs("items")) {
                val model = o.obj("item")?.let { item(it) } ?: continue
                val first = o.long("first") ?: 0L
                st.pool.entries[model.id] = PoolEntry(model, first, o.long("last") ?: first)
            }
            st.pool.rebuild()
        }
        st.pruneItems()
        return st
    }

    private fun settings(o: JsonValue.Obj): TasteSettings {
        val d = TasteSettings()
        val learn = o.obj("learn")
        val things = o.obj("things")
        return TasteSettings(
            mode = RecommendationsMode.of(o.str("mode")) ?: d.mode,
            learnFrom = LearnSwitch.entries.filter { learn?.bool(it.wire) ?: d.learns(it) }.toSet(),
            myThings = ThingSwitch.entries.filter { things?.bool(it.wire) ?: d.uses(it) }.toSet(),
            askForThingsLikeMine = o.bool("askLikeMine") ?: d.askForThingsLikeMine,
            showMature = o.bool("mature") ?: d.showMature,
        )
    }

    private fun categories(o: JsonValue.Obj, key: String): List<TasteCategory> = o.objs(key).mapNotNull { c ->
        val id = c.str("id") ?: return@mapNotNull null
        TasteCategory(id, c.str("name") ?: id)
    }

    private fun ref(o: JsonValue.Obj): ItemRef? {
        val id = o.str("id")?.takeIf { it.isNotBlank() } ?: return null
        return ItemRef(id, o.str("title") ?: "", o.strs("tags"), categories(o, "cats"), o.str("did"), o.str("dname"), o.str("summary") ?: "")
    }

    private fun item(o: JsonValue.Obj): TasteItem? {
        val id = o.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = o.str("title")?.takeIf { it.isNotBlank() } ?: return null
        val fw = o.obj("fw")?.let { f ->
            FetchedWith(
                printerCodes = f.strs("printers").toSet(),
                multiColour = f.bool("multi"),
                maxSeconds = f.long("maxs"),
                relatedTo = f.obj("rel")?.fields?.mapNotNull { (k, v) -> (v as? JsonValue.Num)?.asLongOrNull()?.let { k to it.toInt() } }?.toMap().orEmpty(),
            )
        } ?: FetchedWith.NONE
        val details = o.obj("det")?.let { d ->
            TasteDetails(
                profiles = d.objs("profiles").map { p ->
                    TastePrintProfile(
                        printerCode = p.str("printer"), otherPrinterCodes = p.strs("others"), nozzle = p.double("nozzle"),
                        needAms = p.bool("ams") == true, colours = p.long("colours")?.toInt(), filamentTypes = p.strs("fil"),
                        seconds = p.long("s"), grams = p.double("g"), ratingTotal = p.double("rt") ?: 0.0,
                        ratingCount = (p.long("rc") ?: 0L).toInt(), official = p.bool("official") == true,
                    )
                },
                summary = d.str("summary") ?: "",
                rawFiles = d.bool("raw") == true,
                makes = d.long("makes")?.toInt(),
            )
        }
        return TasteItem(
            id = id, title = title, tags = o.strs("tags"), designerId = o.str("did"), designerName = o.str("dname"),
            categories = categories(o, "cats"),
            likes = o.int("likes"), collections = o.int("colls"), downloads = o.int("dls"), prints = o.int("prints"),
            comments = o.int("comments"), boosts = o.int("boosts"), staffPick = o.bool("staff") == true, nsfw = o.bool("nsfw") == true,
            licence = o.str("lic"), createdMs = o.long("created"), fetchedWith = fw, details = details,
        )
    }

    private fun JsonValue.Obj.obj(k: String) = fields[k] as? JsonValue.Obj
    private fun JsonValue.Obj.objs(k: String): List<JsonValue.Obj> = (fields[k] as? JsonValue.Arr)?.items.orEmpty().filterIsInstance<JsonValue.Obj>()
    private fun JsonValue.Obj.strs(k: String): List<String> = (fields[k] as? JsonValue.Arr)?.items.orEmpty().mapNotNull { (it as? JsonValue.Str)?.value }
    private fun JsonValue.Obj.str(k: String) = (fields[k] as? JsonValue.Str)?.value
    private fun JsonValue.Obj.bool(k: String) = (fields[k] as? JsonValue.Bool)?.value
    private fun JsonValue.Obj.long(k: String): Long? = (fields[k] as? JsonValue.Num)?.let { it.asLongOrNull() ?: it.literal.toDoubleOrNull()?.takeIf { d -> d.isFinite() }?.toLong() }
    private fun JsonValue.Obj.int(k: String): Int = long(k)?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0
    private fun JsonValue.Obj.double(k: String): Double? = (fields[k] as? JsonValue.Num)?.literal?.toDoubleOrNull()?.takeIf { it.isFinite() }
}

/** A small JSON writer: correct escaping, finite numbers only. */
internal class JsonOut {
    private val sb = StringBuilder()
    private val first = ArrayList<Boolean>()

    override fun toString(): String = sb.toString()

    private fun comma() {
        if (first.isEmpty()) return
        if (first[first.size - 1]) first[first.size - 1] = false else sb.append(',')
    }

    fun obj(body: JsonOut.() -> Unit) {
        comma()
        sb.append('{')
        first += true
        body()
        first.removeAt(first.size - 1)
        sb.append('}')
    }

    /** A key in the current object; [value] writes its value. */
    fun field(key: String, value: JsonOut.() -> Unit) {
        comma()
        quote(key)
        sb.append(':')
        first += true // the value is the only thing after the colon: no comma before it
        value()
        first.removeAt(first.size - 1)
    }

    fun <T> arr(items: List<T>, each: JsonOut.(T) -> Unit) {
        comma()
        sb.append('[')
        first += true
        for (it in items) each(it)
        first.removeAt(first.size - 1)
        sb.append(']')
    }

    fun str(s: String) {
        comma()
        quote(s)
    }

    fun num(n: Long) {
        comma()
        sb.append(n)
    }

    fun num(d: Double) {
        comma()
        if (!d.isFinite()) {
            sb.append('0')
            return
        }
        val l = d.toLong()
        if (l.toDouble() == d && kotlin.math.abs(d) < 1e15) sb.append(l) else sb.append(d.toString())
    }

    /** A float rounded to 6 decimals, so that 0.3f is written 0.3. */
    fun num(f: Float) {
        val d = f.toDouble()
        num(if (d.isFinite() && kotlin.math.abs(d) < 1e9) (d * 1e6).roundToLong() / 1e6 else d)
    }

    fun bool(b: Boolean) {
        comma()
        sb.append(if (b) "true" else "false")
    }

    private fun quote(s: String) {
        sb.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' || c == ' ' || c == ' ' -> hex(c)
                c.isHighSurrogate() -> if (i + 1 < s.length && s[i + 1].isLowSurrogate()) {
                    sb.append(c).append(s[i + 1])
                    i++
                } else hex(c)
                c.isLowSurrogate() -> hex(c)
                else -> sb.append(c)
            }
            i++
        }
        sb.append('"')
    }

    private fun hex(c: Char) {
        sb.append("\\u")
        val code = c.code
        for (shift in intArrayOf(12, 8, 4, 0)) sb.append("0123456789abcdef"[(code shr shift) and 15])
    }
}
