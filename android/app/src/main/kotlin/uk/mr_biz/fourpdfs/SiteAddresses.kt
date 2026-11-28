package uk.mr_biz.fourpdfs

/**
 * **THE ADDRESSES OF 4PDFs' OWN PAGES, EACH WRITTEN ONCE.**
 *
 * One object, after 4Zones' `SiteAddresses` (B116), because two of these are claims rather than
 * conveniences. [PRIVACY] is the same address as the privacy-policy URL the Play listing declares
 * (repeated in `play/PRIVACY_POLICY.md`); a literal repeated in a composable is how a
 * published claim comes to exist in two copies that disagree. If one of these must change, it
 * changes here and nowhere else, and `SiteAddressesTest` reads the policy file rather than
 * trusting this comment.
 *
 * [SITE] is the root and the rest hang off it, so a move of the whole site is one edit.
 *
 * **Every one was fetched and returned 200, with no redirect, on 2026-11-01.** They are not
 * guesses at a path, and a fourth must not be invented without the page existing first: a dead row
 * in About is worse than no row, because it is the app telling the user to go somewhere that is not
 * there. The test holds the cheap half of that — that this repository really publishes the page
 * each address names — because the fetch cannot run in CI and a path typo can.
 */
object SiteAddresses {

    const val SITE = "https://mr-biz.uk/"

    /** `play/site/4pdfs/manual/index.html`, published to the site separately. */
    const val MANUAL = SITE + "4pdfs/manual/"

    /**
     * The privacy policy, **at the address the Play listing declares**.
     *
     * `play/PRIVACY_POLICY.md` records it, and of every row in About this is the one that must
     * not drift: Play sends people to the listing's address, so the listing's address is the one
     * that matters. 4PDFs has only ever had this one, and the test exists to keep it that way.
     */
    const val PRIVACY = SITE + "4pdfs/privacy/"

    /**
     * Where the keyboard question is answered: the manual's section 8, *"On DeX and with a
     * keyboard"*.
     *
     * The same page as [MANUAL] with the published section's own anchor, NOT a fourth page. It is
     * section 8 and not section 9 ("Launcher shortcuts") because section 8 is the one that says
     * 4PDFs takes no keys of its own and that 4Zones is where a key is set — which is the thing a
     * user who had Ctrl+N is looking for. The anchor is asserted against the repository's copy of
     * the page, so renaming the section cannot leave this pointing at nothing.
     */
    const val MANUAL_KEYS = MANUAL + "#dex"
}
