package dev.skye.orcahandy.core

/**
 * The wiki page for each printer message. Bambu's
 * redirect ([PrinterAlert.helpUrl]) only knows the X1's pages and sends every other code to the wiki's HMS
 * home. Bambu keeps the real list per model, the one the wiki's own HMS page searches
 * (e.bambulab.com/wikijs/GetHmsWikiList.php: each code, Bambu's words, its page in each language): the P2S
 * has 1,327 codes there (13 Dec 2026). For a code a model's list hasn't got, the wiki's own search (its
 * GraphQL API) finds the page about that code, if any. Only the message's code and the model's number go out.
 */
object HmsWiki {
    /** The models in the wiki's list, by the number its HMS page uses (wiki.bambulab.com/en/hms/home, 13 Dec 2026). */
    private val MODEL_IDS = listOf(
        "X1 Carbon" to 1, "X1C" to 1, "X1" to 2, "P1P" to 3, "P1S" to 4, "A1 mini" to 5, "A1" to 6, "X1E" to 7,
        "H2S" to 8, "H2D" to 9, "H2C" to 10, "X2D" to 11, "P2S" to 12, "H2D Pro" to 13, "A2L" to 14, "H3C" to 15,
    )

    /** "Bambu Lab P2S" (a printer's own product name) to "P2S" (the serial table's), anything else trimmed. */
    fun plainModel(model: String?): String? =
        model?.trim()?.removePrefix("Bambu Lab")?.trim()?.takeIf { it.isNotEmpty() }

    /** The list's number for a model name ("P2S", or a printer's own "Bambu Lab P2S"), or null. */
    fun modelId(model: String?): Int? {
        val name = plainModel(model) ?: return null
        return MODEL_IDS.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
    }

    /** "0700_0100_0001_0001" to "0700010000010001", as the list and the redirect write codes. */
    private fun digits(alert: PrinterAlert) = alert.code.replace("_", "")

    /** The model's list, filtered to [alert]'s code. */
    fun listUrl(modelId: Int, alert: PrinterAlert): String =
        "https://e.bambulab.com/wikijs/GetHmsWikiList.php?size=5&lang=en&id=$modelId&hms=${digits(alert)}"

    /** The English page for [alert] in the list's answer, or null (not in this model's list, or unreadable). */
    fun pageInList(json: String, alert: PrinterAlert): String? {
        val root = runCatching { StrictJsonParser.parse(json, maxDepth = 8) }.getOrNull() as? JsonValue.Obj ?: return null
        if ((root.fields["result"] as? JsonValue.Num)?.asLongOrNull() != 0L) return null
        val records = ((root.fields["data"] as? JsonValue.Obj)?.fields?.get("records") as? JsonValue.Arr)?.items.orEmpty()
        val record = records.mapNotNull { (it as? JsonValue.Obj)?.fields }
            .firstOrNull { (it["ecode"] as? JsonValue.Str)?.value.equals(digits(alert), ignoreCase = true) } ?: return null
        return listOf("wiki_en", "wiki").firstNotNullOfOrNull { key -> (record[key] as? JsonValue.Str)?.value?.let(::wikiPage) }
    }

    /** The wiki's search. */
    const val SEARCH_URL = "https://wiki.bambulab.com/graphql"

    /** The search for [alert]'s code, written with spaces: its search finds "0700 0100 0001 0001", not the underscores. */
    fun searchBody(alert: PrinterAlert): String {
        val words = alert.code.replace("_", " ")
        return "{\"query\":\"{ pages { search(query: \\\"$words\\\", locale: \\\"en\\\") { results { title path } } } }\"}"
    }

    /**
     * The page about [alert] in the search's answer: one whose path ends with the code
     * ("x1/troubleshooting/hmscode/0700_0100_0001_0001", "h2/…"), the X1's first as the redirect's own;
     * pages that only mention the code don't count.
     */
    fun pageInSearch(json: String, alert: PrinterAlert): String? {
        val root = runCatching { StrictJsonParser.parse(json, maxDepth = 10) }.getOrNull() as? JsonValue.Obj ?: return null
        val results = (((((root.fields["data"] as? JsonValue.Obj)?.fields?.get("pages") as? JsonValue.Obj)
            ?.fields?.get("search") as? JsonValue.Obj)?.fields?.get("results")) as? JsonValue.Arr)?.items.orEmpty()
        val paths = results.mapNotNull { ((it as? JsonValue.Obj)?.fields?.get("path") as? JsonValue.Str)?.value?.trim('/') }
            .filter { it.endsWith("hmscode/${alert.code}", ignoreCase = true) && SAFE_PATH.matches(it) }
        val path = paths.firstOrNull { it.startsWith("x1/") } ?: paths.firstOrNull() ?: return null
        return "https://wiki.bambulab.com/en/$path"
    }

    private val SAFE_PATH = Regex("[A-Za-z0-9_/-]+")

    /** Only Bambu's wiki, over https. */
    private fun wikiPage(url: String): String? {
        val u = url.trim()
        return u.takeIf { it.startsWith("https://wiki.bambulab.com/") && !PrinterAlert.isHmsHome(it) && it.none { c -> c.isWhitespace() } }
    }
}
