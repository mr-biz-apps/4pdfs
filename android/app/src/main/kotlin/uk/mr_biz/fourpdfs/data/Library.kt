package uk.mr_biz.fourpdfs.data

import org.json.JSONObject

/** What is known about one scan: the sidecar beside its PDF. */
data class ScanEntry(
    /** File stem shared by the PDF and the sidecar, e.g. `scan-1791906708`. */
    val id: String,
    /** Export file name chosen by the user (always ends in `.pdf`). */
    val name: String,
    /** Captures from the scanner (what the originals hold). */
    val captures: Int,
    /** Pages in the PDF (more than [captures] when spreads were split). */
    val pdfPages: Int,
    val words: Int,
    val preview: String,
    val createdSecs: Long,
    val pdfBytes: Int,
    /** The output settings the PDF was built with (`Settings.outputLabel`). */
    val builtWith: String,
    /** Whether the captures and OCR are kept beside the PDF, so it can be rebuilt. */
    val hasOriginals: Boolean,
    /** This scan's own page size, when it differs from Settings (a passport, a receipt). */
    val pageSize: PageSize? = null,
) {
    val pdfName get() = "$id.pdf"
    val sidecarName get() = "$id.json"

    /** The files that make up the originals, relative to the store root. */
    fun originalNames(): List<String> = (0 until captures).map { capturePath(id, it) } + "$id/ocr.json"

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("pages", captures).put("pdf_pages", pdfPages)
        .put("words", words).put("preview", preview).put("created_secs", createdSecs)
        .put("pdf_bytes", pdfBytes).put("built_with", builtWith).put("has_originals", hasOriginals)
        .put("page_size", pageSize?.name ?: JSONObject.NULL)

    companion object {
        /** Reads the sidecar; the field names are the ones the Rust library wrote. */
        fun fromJson(o: JSONObject): ScanEntry {
            val captures = o.getInt("pages")
            return ScanEntry(
                id = o.getString("id"),
                name = o.getString("name"),
                captures = captures,
                pdfPages = o.optInt("pdf_pages", 0).let { if (it == 0) captures else it },
                words = o.optInt("words"),
                preview = o.optString("preview"),
                createdSecs = o.optLong("created_secs"),
                pdfBytes = o.optInt("pdf_bytes"),
                builtWith = o.optString("built_with"),
                hasOriginals = o.optBoolean("has_originals"),
                pageSize = o.optString("page_size", null)?.let { name -> PageSize.entries.firstOrNull { it.name == name } },
            )
        }
    }
}

/**
 * [Library.addStored] stored the scan [entry] — PDF and sidecar written, the scan listed — and
 * then could not remove the captures that were not to be kept. Not a failed scan: the captures
 * are still in the scan's directory, and go with it when the scan is discarded.
 */
class CapturesNotCleared(val entry: ScanEntry, cause: Exception) :
    java.io.IOException("${entry.id}: stored, but its captures could not be removed", cause)

/** Where capture [index] of scan [id] is stored, relative to the store root. */
fun capturePath(id: String, index: Int): String = "$id/page-$index.jpg"

/** Normalise a user-typed export name: trimmed, non-empty, ending in `.pdf`. */
fun normaliseName(name: String): String {
    var n = name.trim()
    if (n.isEmpty()) n = "scan"
    if (!n.lowercase().endsWith(".pdf")) n += ".pdf"
    return n
}

/**
 * The scan library on one [Store]: every scan is a PDF plus a JSON sidecar, with its original
 * captures in a directory of its own when kept. Not thread-safe: use from one thread.
 */
class Library(val store: Store) {

    private val entriesList = ArrayList<ScanEntry>()

    val entries: List<ScanEntry> get() = entriesList

    fun get(id: String): ScanEntry? = entriesList.firstOrNull { it.id == id }

    /** Reads every sidecar, newest first. Throws only when the store itself cannot be listed. */
    fun open(): Library {
        entriesList.clear()
        for (name in store.list()) {
            if (!name.endsWith(".json")) continue
            val id = name.removeSuffix(".json")
            val entry = try {
                ScanEntry.fromJson(JSONObject(String(store.read(name), Charsets.UTF_8)))
            } catch (e: Exception) {
                continue
            }
            if (entry.id == id && store.exists(entry.pdfName)) entriesList.add(entry)
        }
        entriesList.sortWith(compareByDescending<ScanEntry> { it.createdSecs }.thenByDescending { it.id })
        return this
    }

    /**
     * An id for a new scan made at [nowSecs], unused here: no entry, no file and no directory
     * has it (a capture directory left by a scan that never finished keeps its id taken).
     */
    fun newId(nowSecs: Long): String {
        var id = "scan-$nowSecs"
        var n = 1
        while (get(id) != null || store.exists(id) || store.exists("$id.pdf")) {
            id = "scan-$nowSecs-${n++}"
        }
        return id
    }

    /** Store a new scan: its captures, then [addStored]. */
    fun add(
        pages: List<ByteArray>,
        ocrJson: String,
        pdf: ByteArray,
        pdfPages: Int,
        words: Int,
        preview: String,
        builtWith: String,
        keepOriginals: Boolean,
        nowSecs: Long = System.currentTimeMillis() / 1000,
    ): ScanEntry {
        val id = newId(nowSecs)
        pages.forEachIndexed { i, page -> store.write(capturePath(id, i), page) }
        return addStored(id, pages.size, ocrJson, pdf, pdfPages, words, preview, builtWith, keepOriginals, nowSecs)
    }

    /**
     * Add the scan [id] whose [captures] are already stored at [capturePath], written one at
     * a time as they came from the scanner: the PDF, the OCR JSON beside the captures, then
     * the sidecar; when not [keepOriginals] the captures go last, once the scan is complete.
     */
    fun addStored(
        id: String,
        captures: Int,
        ocrJson: String,
        pdf: ByteArray,
        pdfPages: Int,
        words: Int,
        preview: String,
        builtWith: String,
        keepOriginals: Boolean,
        nowSecs: Long,
    ): ScanEntry {
        val entry = ScanEntry(
            id = id, name = "$id.pdf", captures = captures, pdfPages = pdfPages, words = words,
            preview = preview, createdSecs = nowSecs, pdfBytes = pdf.size, builtWith = builtWith,
            hasOriginals = keepOriginals,
        )
        store.write(entry.pdfName, pdf)
        if (keepOriginals) store.write("$id/ocr.json", ocrJson.toByteArray(Charsets.UTF_8))
        writeSidecar(entry)
        entriesList.add(0, entry)
        if (!keepOriginals) {
            try {
                store.remove(id)
            } catch (e: Exception) {
                // The scan is stored and listed; only this last step failed. Said as what it
                // is, so the caller does not report a scan that worked as one that did not.
                throw CapturesNotCleared(entry, e)
            }
        }
        return entry
    }

    fun pdf(id: String): ByteArray = store.read((get(id) ?: error("unknown scan")).pdfName)

    /** The original captures and OCR JSON of a scan, or null when they were not kept. */
    fun originals(id: String): Pair<List<ByteArray>, String>? {
        val entry = get(id) ?: return null
        if (!entry.hasOriginals) return null
        return try {
            val pages = (0 until entry.captures).map { store.read(capturePath(id, it)) }
            Pair(pages, String(store.read("$id/ocr.json"), Charsets.UTF_8))
        } catch (e: Exception) {
            null
        }
    }

    /** Replace a scan's PDF with one built from its originals under other output settings. */
    fun replacePdf(id: String, pdf: ByteArray, pdfPages: Int, builtWith: String): ScanEntry {
        val entry = get(id) ?: error("unknown scan")
        store.write(entry.pdfName, pdf)
        val updated = entry.copy(pdfBytes = pdf.size, pdfPages = pdfPages, builtWith = builtWith)
        update(updated)
        return updated
    }

    /** Persist a changed entry (for example a new name). */
    fun update(entry: ScanEntry) {
        val i = entriesList.indexOfFirst { it.id == entry.id }
        if (i >= 0) entriesList[i] = entry
        writeSidecar(entry)
    }

    /** Delete a scan's original captures, keeping its PDF. */
    fun removeOriginals(id: String): ScanEntry {
        val entry = get(id) ?: error("unknown scan")
        store.remove(entry.id)
        val updated = entry.copy(hasOriginals = false)
        update(updated)
        return updated
    }

    /**
     * Delete the scan [id]: its captures, its PDF and its sidecar, **in that order, stopping
     * at the first that cannot be removed**. Returns the names not confirmed gone — the one
     * that failed and those not attempted — and empty when the scan is gone, which is the
     * only case in which it also leaves [entries]. An id that is not here returns empty.
     *
     * **The order is the point, and it is not to be "improved" into removing whatever can be
     * removed.** [open] shows a scan only while both its sidecar and its PDF are there, so
     * they are what makes anything left behind visible. An earlier version of this function
     * tried all three whatever happened to the others, and with only the PDF refused it
     * removed the sidecar: the scan left the library at the next start with its PDF still on
     * the store — a complete copy of a document the user had been told was discarded, which
     * on the internal library nothing in the app can reach. That is the harm our privacy
     * policy's sentence "Discard on a scan deletes it" is about (P7b, measured). Stopping at
     * the first failure leaves instead a scan that is still listed and can be discarded
     * again:
     *
     *  - the captures cannot go: everything stays, the scan is listed as before;
     *  - the PDF cannot go: the PDF and the sidecar stay, the scan is listed;
     *  - the sidecar cannot go: it alone stays. This is the one remnant left: [open] does
     *    not list a sidecar without its PDF. It holds the scan's name, date and counts and
     *    the first twelve words of its text, and it is last so that it is the least that
     *    can be left.
     *
     * Each name counts as gone only on two independent grounds: the store's [Store.remove]
     * returned, **and** [Store.exists] says it is not there. Neither alone is enough: a store
     * may return without having removed, and `exists` answers false for a store that cannot
     * look.
     */
    fun remove(id: String): List<String> {
        val entry = get(id) ?: return emptyList()
        val sequence = listOf(entry.id, entry.pdfName, entry.sidecarName)
        for ((i, name) in sequence.withIndex()) {
            val removed = try {
                store.remove(name)
                true
            } catch (e: Exception) {
                false
            }
            val stillThere = try {
                store.exists(name)
            } catch (e: Exception) {
                true
            }
            if (!removed || stillThere) return sequence.drop(i)
        }
        entriesList.remove(entry)
        return emptyList()
    }

    /**
     * Copy every scan to [target], reading each file back to check it, and only then remove
     * the copies here. Scans already in [target] with the same id are overwritten; others stay.
     * Returns the number of scans moved.
     */
    fun moveTo(target: Store): Int {
        val names = ArrayList<String>()
        for (entry in entriesList) {
            names.add(entry.pdfName)
            if (entry.hasOriginals) names.addAll(entry.originalNames())
            names.add(entry.sidecarName)
        }
        for (name in names) {
            val data = store.read(name)
            target.write(name, data)
            check(target.read(name).contentEquals(data)) { "$name: copy does not match" }
        }
        val moved = entriesList.size
        // What [remove] could not delete here is deliberately not acted on (P7): every scan is
        // at [target], read back and equal, and what a move should do about copies it could
        // not clear from the old place is a question for the order that owns this function.
        for (entry in ArrayList(entriesList)) remove(entry.id)
        return moved
    }

    private fun writeSidecar(entry: ScanEntry) {
        store.write(entry.sidecarName, entry.toJson().toString(2).toByteArray(Charsets.UTF_8))
    }
}
