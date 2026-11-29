package uk.mr_biz.fourpdfs.data

/** A scan's id exactly as [Library.newId] makes one: `scan-<secs>` or `scan-<secs>-<n>`. */
private val scanId = Regex("""scan-\d+(-\d+)?""")

/**
 * Remove the captures of scans that never finished (P5 part 3), and answer how many scans'
 * worth went.
 *
 * A scan whose OCR or build failed, or whose process died, has written its captures under
 * `<id>/` and has no sidecar: [Library.open] does not list it, so it has no card and no
 * Discard, and nothing else ever removes it. Our privacy policy says 4PDFs keeps nothing but
 * the scans the user makes. They are removed, not offered again: a product decision, taken.
 *
 * It is an extension, in a file of its own, so that `Library.kt` is not touched.
 *
 * **What makes a directory a candidate — every one of these, in this order:**
 *
 *  1. **The store is private to the app** ([Store.privateToApp]). **A folder the user picked
 *     is never swept, deliberately.** It is the user's own folder: what is in it besides our
 *     scans is theirs, another device may be writing a scan into it through a sync app, and
 *     "Save originals" and the raw-capture copy write directories named exactly like a
 *     scan's. Orphans there stay, as before. It is the same refusal `SafStore.replace` makes
 *     of a recovery sweep, for the same reason: a sweep by name in the user's own folder
 *     will sooner or later meet something that only looks like ours.
 *  2. It is a directory, and its name is a scan id as [Library.newId] makes them. Nothing
 *     else in the store is looked at.
 *  3. **No scan of that id is being written** ([beingWritten]). This is asked **before** the
 *     two checks below and that order matters: a scan that finishes between the two ends
 *     with its sidecar and PDF in place, so asking first and looking second can only see a
 *     scan that has not ended (skipped here) or one that has (and then the files say how).
 *     The other way round, a scan could finish between the look and the question and lose
 *     the originals it had just been stored with. A new scan cannot take the id meanwhile:
 *     [Library.newId] passes over an id whose directory exists.
 *  4. Neither `<id>.json` nor `<id>.pdf` is there, by [Store.exists] on each and not by the
 *     listing, which only proposes names: a listing that missed a sidecar must not cost a
 *     scan its captures.
 *
 * Everything is decided before anything is removed. **If the listing or any of those checks
 * throws, this throws, having removed nothing**: a store that cannot answer is not swept.
 * A removal that fails afterwards is not an error; that scan is simply not counted, and is
 * met again at the next sweep. A removal counts only when [Store.remove] returned and
 * [Store.exists] says the directory is gone (P7's two grounds).
 *
 * [beingWritten] must answer for the whole process, not for one `Library`: two view models,
 * each with its own library thread, can be at work at once (measured, P5), so one may be
 * sweeping while the other is half way through a scan.
 */
fun Library.sweepOrphans(beingWritten: (String) -> Boolean): Int {
    if (!store.privateToApp) return 0
    val orphans = ArrayList<String>()
    for (listed in store.list()) {
        if (!listed.endsWith("/")) continue
        val id = listed.removeSuffix("/")
        if (!scanId.matches(id)) continue
        if (beingWritten(id)) continue
        if (get(id) != null) continue
        if (store.exists("$id.json") || store.exists("$id.pdf")) continue
        orphans += id
    }
    var removed = 0
    for (id in orphans) {
        // Asked again, for nothing: it cannot have changed (see 3 above), and it is one lookup.
        if (beingWritten(id)) continue
        try {
            store.remove(id)
            if (!store.exists(id)) removed++
        } catch (e: Exception) {
            // Left where it is; the next sweep meets it again.
        }
    }
    return removed
}
