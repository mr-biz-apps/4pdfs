package uk.mr_biz.fourpdfs.data

/** A scan's id exactly as [Library.newId] makes one: `scan-<secs>` or `scan-<secs>-<n>`. */
private val scanId = Regex("""scan-\d+(-\d+)?""")

/**
 * Everything a scan can have in the app's own store, in the order [Library.remove] takes
 * them, the sidecar last: its captures, its PDF, its sidecar, and beside each of those two
 * the `<name>.tmp` that [FileStore.write] fills before it renames it. A write that runs out
 * of space leaves that temporary behind, part written, and for the PDF that is most of the
 * document.
 */
private fun namesOf(id: String) = listOf(id, "$id.pdf", "$id.pdf.tmp", "$id.json", "$id.json.tmp")

/** The endings of [namesOf], longest first, for reading an id back out of a listed name. */
private val endings = listOf(".pdf.tmp", ".json.tmp", ".pdf", ".json", "/")

/**
 * Remove what is left of scans that the library will never show, and answer how many scans'
 * worth went.
 *
 * [Library.open] shows a scan only when both its sidecar and its PDF are there. Anything
 * else stored under a scan's id is unreachable: it has no card and no Discard. That is the
 * captures of a scan whose process died part way; a PDF whose sidecar was never written; a
 * sidecar whose PDF has gone (what Discard leaves when the sidecar's own removal is
 * refused); the part-written temporary of either, left when the storage filled. Our
 * privacy policy says 4PDFs keeps nothing but the scans the user makes, and
 * each of these is a document, or part of one, that the user was told had failed or been
 * deleted. They are removed, not offered again: a product decision, taken.
 *
 * It is an extension, in a file of its own, so that `Library.kt` is not touched.
 *
 * **It is decided per scan id, never per file.** The listing only proposes ids: every name
 * that is `<id>/`, `<id>.pdf`, `<id>.json`, `<id>.pdf.tmp` or `<id>.json.tmp` for an id as
 * [Library.newId] makes one. For each id, all of these, in this order:
 *
 *  1. **The store is private to the app** ([Store.privateToApp]). **A folder the user picked
 *     is never swept, deliberately.** It is the user's own folder: what is in it besides our
 *     scans is theirs, another device may be writing a scan into it through a sync app, and
 *     "Save originals" and the raw-capture copy write directories named exactly like a
 *     scan's. It is the same refusal `SafStore.replace` makes of a recovery sweep, for the
 *     same reason: a sweep by name in the user's own folder will sooner or later meet
 *     something that only looks like ours. (A scan that fails in a picked folder is cleaned
 *     up when it fails, by the run that made its id, which decides nothing by name.)
 *  2. **No scan of that id is being written or moved** ([beingWritten]). This is also what
 *     keeps the sweep away from a temporary that a write is still filling: the only writes
 *     under an id that is not whole in the store are a scan being stored and a library
 *     being moved, and both hold the id for as long as they last. It is asked **before**
 *     the store is, and that order matters: a scan that finishes between the two ends with
 *     its sidecar and PDF in place, so asking first and looking second can only see a scan
 *     that has not ended (skipped here) or one that has (and then the files say how). The
 *     other way round, a scan could finish between the look and the question and lose what
 *     it had just been stored with. A new scan cannot take the id meanwhile:
 *     [Library.newId] passes over an id that anything in the store has.
 *  3. **The scan is not there, asked of the store.** [Store.exists] is asked for
 *     `<id>.json` and for `<id>.pdf`, both, whatever the listing showed. If both are there
 *     the scan is whole and nothing of it is touched. The listing is never the ground for
 *     this: **a listing that missed a sidecar must not cost a scan its PDF**, nor one that
 *     missed a PDF its sidecar.
 *
 * An id that passes all three is left with nothing: its directory, its PDF, its sidecar and
 * their temporaries, whichever are there. A scan that is whole keeps everything, a stray
 * temporary beside it included; that goes when the scan is next written or is discarded
 * ([FileStore.remove]). Each id is judged once, on the store as it was before anything of it
 * went, so removing one of its files cannot make another look orphaned.
 *
 * Everything is decided before anything is removed. **If the listing or any `exists` throws,
 * this throws, having removed nothing at all**: a store that cannot answer is not swept.
 * A removal that fails afterwards is not an error; that scan is not counted, and is met
 * again at the next sweep. A scan counts only when everything of it is gone, on two grounds
 * each: [Store.remove] returned and [Store.exists] says it is not there.
 *
 * [beingWritten] must answer for the whole process, not for one `Library`: two view models,
 * each with its own library thread, can be at work at once, so one may be sweeping while
 * the other is half way through a scan.
 */
fun Library.sweepOrphans(beingWritten: (String) -> Boolean): Int {
    if (!store.privateToApp) return 0
    val proposed = LinkedHashSet<String>()
    for (listed in store.list()) {
        val ending = endings.firstOrNull { listed.endsWith(it) } ?: continue
        val id = listed.removeSuffix(ending)
        if (scanId.matches(id)) proposed += id
    }
    val orphans = ArrayList<String>()
    for (id in proposed) {
        if (beingWritten(id)) continue
        if (get(id) != null) continue
        // Both asked, always: neither answer is taken from the listing.
        val sidecar = store.exists("$id.json")
        val pdf = store.exists("$id.pdf")
        if (sidecar && pdf) continue
        orphans += id
    }
    var removed = 0
    for (id in orphans) {
        // Asked again, for nothing: it cannot have changed (see 2 above), and it is one lookup.
        if (beingWritten(id)) continue
        var gone = true
        for (name in namesOf(id)) {
            try {
                store.remove(name)
                if (store.exists(name)) gone = false
            } catch (e: Exception) {
                gone = false // left where it is; the next sweep meets it again
            }
        }
        if (gone) removed++
    }
    return removed
}
