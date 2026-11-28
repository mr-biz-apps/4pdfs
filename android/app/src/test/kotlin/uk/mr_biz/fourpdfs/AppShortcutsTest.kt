package uk.mr_biz.fourpdfs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * **THE QUESTION THIS ASKS: can a `fourpdfs://` address somebody bound a key to stop working?**
 *
 * Not "are these the five verbs" — that would only pin today's list. 4Zones stores a link's
 * address and binds a key to it, so a host name is a published identifier: renaming `open` to
 * `launch` silently breaks a key the user set, with nothing in either app to say why. Each name
 * below is therefore asserted as a name, and a new verb may be ADDED freely.
 *
 * The exclusions are the other half, and each has a reason:
 *  - another scheme, so `fourscreenshots://screen` cannot be answered by 4PDFs;
 *  - an unknown host, so a typo FIRES NO VERB. It does not keep the app shut: the manifest
 *    filter matches on the scheme alone, so `fourpdfs://setings` brings 4PDFs forward and then
 *    does nothing. [AppShortcuts.actionForHost] says why the five hosts are not named there too.
 *  - a null scheme, which is what a relative or malformed address parses to.
 */
class AppShortcutsTest {

    @Test
    fun theFiveHostNamesAreFixed() {
        assertEquals(AppShortcuts.ACTION_OPEN, AppShortcuts.actionForHost("fourpdfs", "open"))
        assertEquals(AppShortcuts.ACTION_SCAN, AppShortcuts.actionForHost("fourpdfs", "scan"))
        assertEquals(AppShortcuts.ACTION_EXPORT_LATEST, AppShortcuts.actionForHost("fourpdfs", "export-latest"))
        assertEquals(AppShortcuts.ACTION_LIBRARY, AppShortcuts.actionForHost("fourpdfs", "library"))
        assertEquals(AppShortcuts.ACTION_SETTINGS, AppShortcuts.actionForHost("fourpdfs", "settings"))
    }

    @Test
    fun caseDoesNotMatter() {
        assertEquals(AppShortcuts.ACTION_OPEN, AppShortcuts.actionForHost("FourPDFs", "OPEN"))
    }

    @Test
    fun everyVerbHasAnAddressAndEveryAddressAVerb() {
        // BOTH DIRECTIONS, and the table is enumerated rather than repeated here — a hand-written
        // copy of it is how the defect survives. A verb with no host is offered as a launcher
        // shortcut and cannot be bound in 4Zones; a host naming a verb that has gone is a row on
        // 4Zones' Links page that does nothing. Either is a dead key somebody set.
        val reachable = AppShortcuts.verbs.filter { verb ->
            AppShortcuts.hostNames.any { AppShortcuts.actionForHost("fourpdfs", it) == verb.action }
        }
        assertEquals(AppShortcuts.verbs.size, reachable.size)

        val verbActions = AppShortcuts.verbs.map { it.action }.toSet()
        val orphans = AppShortcuts.hostNames.filter { AppShortcuts.actionForHost("fourpdfs", it) !in verbActions }
        assertEquals(emptyList<String>(), orphans)
    }

    @Test
    fun aStrangerSchemeAnUnknownHostAndAMalformedAddressAllResolveToNothing() {
        assertNull(AppShortcuts.actionForHost("fourscreenshots", "screen"))
        assertNull(AppShortcuts.actionForHost("https", "open"))
        assertNull(AppShortcuts.actionForHost("fourpdfs", "opne"))
        assertNull(AppShortcuts.actionForHost("fourpdfs", null))
        assertNull(AppShortcuts.actionForHost(null, "open"))
    }
}
