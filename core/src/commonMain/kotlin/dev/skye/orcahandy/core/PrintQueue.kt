package dev.skye.orcahandy.core

/**
 * Issue #26: an editable print queue per printer. Prints wait in order; when one finishes, the next
 * starts only after the owner confirms the plate is clear (never by itself). Every item can be moved
 * or removed. Pure: the app keeps it ([toJson] / [fromJson]) and starts the prints.
 */
data class QueuedPrint(
    /** Unique within the queue. */
    val id: String,
    val printerId: String,
    /** The file on the printer, as its file list gives it. */
    val fileId: String,
    val fileName: String,
    val sizeBytes: Long? = null,
    val addedAtEpochMs: Long = 0,
) {
    val jobFile: JobFile get() = JobFile(fileId, fileName, sizeBytes, JobSource.PRINTER_STORAGE)
}

data class PrintQueue(val items: List<QueuedPrint> = emptyList()) {
    /** [printerId]'s queue, in order. */
    fun of(printerId: String): List<QueuedPrint> = items.filter { it.printerId == printerId }

    /** The print that would start next on [printerId], or null. */
    fun next(printerId: String): QueuedPrint? = of(printerId).firstOrNull()

    fun add(print: QueuedPrint): PrintQueue =
        if (items.any { it.id == print.id } || items.size >= MAX_ITEMS) this else copy(items = items + print)

    fun remove(id: String): PrintQueue = copy(items = items.filterNot { it.id == id })

    /** Puts [print] back where it was ([index] in the whole queue) after a [remove]: an undo. */
    fun restore(print: QueuedPrint, index: Int): PrintQueue {
        if (items.any { it.id == print.id } || items.size >= MAX_ITEMS) return this
        val at = index.coerceIn(0, items.size)
        return copy(items = items.take(at) + print + items.drop(at))
    }

    /** Moves [id] one place earlier ([by] -1) or later (+1) among its own printer's prints. */
    fun move(id: String, by: Int): PrintQueue {
        val item = items.firstOrNull { it.id == id } ?: return this
        val own = of(item.printerId)
        val from = own.indexOf(item)
        val to = (from + by).coerceIn(0, own.lastIndex)
        if (to == from) return this
        val reordered = own.toMutableList().apply { removeAt(from); add(to, item) }
        // The other printers' prints keep their places; this printer's take its slots in the new order.
        val slots = reordered.iterator()
        return copy(items = items.map { if (it.printerId == item.printerId) slots.next() else it })
    }

    /** Forgets a printer's queue (the printer was removed). */
    fun withoutPrinter(printerId: String): PrintQueue = copy(items = items.filterNot { it.printerId == printerId })

    fun toJson(): String = JsonValue.Obj(
        linkedMapOf(
            "v" to JsonValue.Num("1"),
            "items" to JsonValue.Arr(
                items.map { q ->
                    JsonValue.Obj(
                        linkedMapOf<String, JsonValue>(
                            "id" to JsonValue.Str(q.id),
                            "printer_id" to JsonValue.Str(q.printerId),
                            "file_id" to JsonValue.Str(q.fileId),
                            "file_name" to JsonValue.Str(q.fileName),
                            "added_at" to JsonValue.Num(q.addedAtEpochMs.toString()),
                        ) + (q.sizeBytes?.let { mapOf("size" to JsonValue.Num(it.toString())) } ?: emptyMap()),
                    )
                },
            ),
        ),
    ).render()

    companion object {
        const val MAX_ITEMS = 200

        /** A kept queue; an unreadable or newer one starts empty. */
        fun fromJson(json: String?): PrintQueue {
            json ?: return PrintQueue()
            val root = (runCatching { StrictJsonParser.parse(json, maxDepth = 6) }.getOrNull() as? JsonValue.Obj)?.fields ?: return PrintQueue()
            if ((root["v"] as? JsonValue.Num)?.asLongOrNull() != 1L) return PrintQueue()
            fun JsonValue?.str() = (this as? JsonValue.Str)?.value
            val items = (root["items"] as? JsonValue.Arr)?.items.orEmpty().take(MAX_ITEMS).mapNotNull { item ->
                val f = (item as? JsonValue.Obj)?.fields ?: return@mapNotNull null
                QueuedPrint(
                    id = f["id"].str() ?: return@mapNotNull null,
                    printerId = f["printer_id"].str() ?: return@mapNotNull null,
                    fileId = f["file_id"].str() ?: return@mapNotNull null,
                    fileName = f["file_name"].str() ?: return@mapNotNull null,
                    sizeBytes = (f["size"] as? JsonValue.Num)?.asLongOrNull(),
                    addedAtEpochMs = (f["added_at"] as? JsonValue.Num)?.asLongOrNull() ?: 0,
                )
            }
            return PrintQueue(items)
        }
    }
}
