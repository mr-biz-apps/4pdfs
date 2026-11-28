package uk.mr_biz.fourpdfs

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **THE QUESTION THIS ASKS: can a row in About send somebody to a page that is not there, or to a
 * privacy policy other than the one Play declares?**
 *
 * Not "are these the four addresses" — that would only pin today's strings. [SiteAddresses] exists
 * because two of its constants are published claims, and a claim goes wrong in exactly two ways
 * that a human reading the file will not catch:
 *
 *  1. **the privacy address drifting from the Play listing's.** Play sends people to the listing's
 *     URL, so that is the one that matters; the address is therefore read out of
 *     `play/PRIVACY_POLICY.md`, which records it, rather than typed here, and a change to that
 *     file without a change to the code fails. Two copies of one policy address disagreeing is
 *     normally found by somebody reading; this is the mechanism instead.
 *  2. **a path typo, which is a dead row.** [SiteAddresses] records that a dead row in About is
 *     worse than no row. The live fetch that proves a page answers cannot run in CI, and will not
 *     run on a clone; what CAN run everywhere is whether this repository publishes the page each
 *     address names, under `play/site/`, which is the tree that is copied to the
 *     site. A typo in a path fails here, offline.
 *
 * The anchor check is the same rule one level finer: [SiteAddresses.MANUAL_KEYS] points into the
 * manual's section 8, and renaming that section would leave About's "How to set a key" landing at
 * the top of a long page with the keyboard answer nowhere in sight.
 */
class SiteAddressesTest {

    /**
     * Unit tests run with the working directory at the module, `android/app`, so the repository
     * root is found rather than counted in `..`s — a Gradle or layout change that moves the module
     * would otherwise turn every assertion below into a silent pass on a missing file.
     */
    private val repoRoot: File = run {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "play/PRIVACY_POLICY.md").isFile) dir = dir.parentFile
        requireNotNull(dir) { "could not find the repository root (no play/PRIVACY_POLICY.md above ${File("").absolutePath})" }
    }

    private fun read(path: String): String {
        val file = File(repoRoot, path)
        assertTrue("$path is missing from the repository", file.isFile)
        return file.readText()
    }

    /** Every `https://mr-biz.uk/...` address on a line that declares the privacy policy. */
    private fun declaredPrivacyAddresses(path: String): List<String> =
        read(path).lineSequence()
            .filter { it.contains("Privacy policy", ignoreCase = true) }
            // GREEDY to the token's last slash: lazily, `https://mr-biz.uk/4pdfs/privacy/` would
            // match as far as `/4pdfs/` and the test would pass on half an address.
            .mapNotNull { Regex("""https://mr-biz\.uk/\S*/""").find(it)?.value }
            .toList()

    @Test
    fun thePrivacyRowIsTheAddressThePlayListingDeclares() {
        // The policy's working copy records the address the Play listing declares. (The listing
        // drafts themselves are not part of the public repository.)
        assertEquals(listOf(SiteAddresses.PRIVACY), declaredPrivacyAddresses("play/PRIVACY_POLICY.md"))
    }

    @Test
    fun everyAddressIsAnHttpsPageUnderTheOneSiteRoot() {
        assertEquals("https://mr-biz.uk/", SiteAddresses.SITE)
        for (address in listOf(SiteAddresses.MANUAL, SiteAddresses.PRIVACY, SiteAddresses.MANUAL_KEYS)) {
            assertTrue("$address does not hang off SiteAddresses.SITE", address.startsWith(SiteAddresses.SITE))
        }
    }

    @Test
    fun everyRowNamesAPageThisRepositoryPublishes() {
        // The address minus the site root is the path under play/site/, which is the tree that
        // reaches mr-biz.uk. A fragment is not part of the path.
        for (address in listOf(SiteAddresses.SITE, SiteAddresses.MANUAL, SiteAddresses.PRIVACY)) {
            val path = address.removePrefix(SiteAddresses.SITE).substringBefore('#')
            if (path.isEmpty()) continue // the site root is not a page of this repository
            val page = File(repoRoot, "play/site/${path}index.html")
            assertTrue("About offers $address and this repository publishes no $page", page.isFile)
        }
    }

    @Test
    fun theKeyboardRowLandsOnASectionTheManualStillHas() {
        val fragment = SiteAddresses.MANUAL_KEYS.substringAfter('#')
        assertEquals("dex", fragment)
        assertTrue(
            "the manual has no id=\"$fragment\" for About's keyboard row to land on",
            read("play/site/4pdfs/manual/index.html").contains("id=\"$fragment\""),
        )
    }

    @Test
    fun theManualSaysWhatAboutSaysAboutKeys() {
        // About's sentence is the manual's sentence, copied rather than composed: the claim that
        // 4PDFs binds no keys is published, and two wordings of one claim is how they diverge.
        // If the manual's is rewritten, this fails and the string is reviewed with it.
        assertTrue(
            "the manual no longer says 4PDFs takes no keyboard shortcuts of its own",
            read("play/site/4pdfs/manual/index.html")
                .contains("4PDFs takes no keyboard shortcuts of its own"),
        )
    }
}
