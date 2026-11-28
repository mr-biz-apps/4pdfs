package uk.mr_biz.fourpdfs.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two generated attribution formats, on the host. The generators are Google's Gradle plugin
 * and cargo-about, so what is worth testing is not that they generate but that we read what they
 * write — including the shapes they write that a hand-made fixture would not think to contain: a
 * shared licence text behind several names, a bare URL instead of a text, fifty records all called
 * "MIT License", and a variant with no dependency list at all.
 */
class LicenceListTest {

    private fun blob(s: String) = s.toByteArray(Charsets.UTF_8)

    // ---- the Android half ------------------------------------------------------------------

    @Test
    fun `reads name and text from an offset and length`() {
        val licences = blob("MIT TEXT HEREAPACHE TEXT HERE")
        val entries = LicenceList.parseAndroid("0:13 Alpha\n13:16 Beta", licences)
        assertEquals(listOf("Alpha", "Beta"), entries.map { it.name })
        assertEquals("MIT TEXT HERE", entries[0].text)
        assertEquals("APACHE TEXT HERE", entries[1].text)
        assertTrue(entries.all { it.part == LicenceList.Part.Android })
    }

    /** The whole point of the index format: one text, many components pointing at it. */
    @Test
    fun `several components share one licence text`() {
        val entries = LicenceList.parseAndroid("0:11 Alpha\n0:11 Beta\n0:11 Gamma", blob("SHARED TEXT"))
        assertEquals(3, entries.size)
        assertTrue(entries.all { it.text == "SHARED TEXT" })
    }

    @Test
    fun `sorts by name ignoring case and drops exact duplicates`() {
        val entries = LicenceList.parseAndroid("0:4 beta\n0:4 Alpha\n0:4 Beta\n0:4 Alpha", blob("TEXT"))
        assertEquals(listOf("Alpha", "beta"), entries.map { it.name })
    }

    /**
     * 4PDFs declares NO permissions, so it cannot follow a link: an Apache URL in place of a text
     * attributes nothing a reader can reach, and the bundled canonical text is substituted.
     */
    @Test
    fun `substitutes the bundled text for a bare Apache-2 URL`() {
        val url = "http://www.apache.org/licenses/LICENSE-2.0.txt"
        val entries = LicenceList.parseAndroid("0:${url.length} Alpha", blob(url), apache20 = "APACHE FULL TEXT")
        assertEquals("APACHE FULL TEXT", entries[0].text)
        assertEquals(url, entries[0].url)
    }

    @Test
    fun `keeps the https spelling of the Apache URL too`() {
        val url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
        val entries = LicenceList.parseAndroid("0:${url.length} Alpha", blob(url), apache20 = "APACHE FULL TEXT")
        assertEquals("APACHE FULL TEXT", entries[0].text)
    }

    @Test
    fun `without a bundled text a bare Apache URL is still recorded`() {
        val url = "http://www.apache.org/licenses/LICENSE-2.0.txt"
        val entries = LicenceList.parseAndroid("0:${url.length} Alpha", blob(url))
        assertEquals(url, entries[0].text)
    }

    /** ML Kit's and the Android SDK's POMs give a terms link; there is no text to bundle. */
    @Test
    fun `a terms URL becomes a link with no text`() {
        val url = "https://developers.google.com/ml-kit/terms"
        val entries = LicenceList.parseAndroid("0:${url.length} Alpha", blob(url), apache20 = "APACHE")
        assertEquals("", entries[0].text)
        assertEquals(url, entries[0].url)
    }

    @Test
    fun `a multi-line text beginning with a URL stays a text`() {
        val body = "http://example.test/licence\n\nPermission is hereby granted"
        val entries = LicenceList.parseAndroid("0:${body.toByteArray().size} Alpha", blob(body))
        assertEquals(body, entries[0].text)
        assertNull(entries[0].url)
    }

    @Test
    fun `skips malformed and out-of-range lines instead of throwing`() {
        val entries = LicenceList.parseAndroid(
            """
            not a metadata line
            0:4 Alpha
            9999:4 PastTheEnd
            0:9999 TooLong
            0:0 ZeroLength
            12 NoColon
            0:4
            """.trimIndent(),
            blob("TEXT"),
        )
        assertEquals(listOf("Alpha"), entries.map { it.name })
    }

    @Test
    fun `offsets are byte offsets in UTF-8`() {
        val text = "Copyright © Zoë"
        val bytes = text.toByteArray(Charsets.UTF_8)
        assertTrue(bytes.size > text.length)
        assertEquals(text, LicenceList.parseAndroid("0:${bytes.size} Alpha", bytes)[0].text)
    }

    @Test
    fun `recognises the no-dependency-list placeholder`() {
        val note = "Licenses are only provided in build variants (e.g. release) where the " +
            "Android Gradle Plugin generates an app dependency list."
        val entries = LicenceList.parseAndroid("0:${note.toByteArray().size} Debug License Info", blob(note))
        assertTrue(LicenceList.isPlaceholder(entries))
        assertEquals(1, entries.size)
    }

    @Test
    fun `a real list is not mistaken for the placeholder`() {
        assertFalse(LicenceList.isPlaceholder(LicenceList.parseAndroid("0:4 Alpha\n0:4 Beta", blob("TEXT"))))
    }

    @Test
    fun `an empty Android list yields nothing and does not throw`() {
        assertEquals(emptyList<LicenceList.Entry>(), LicenceList.parseAndroid("", blob("")))
        assertEquals(emptyList<LicenceList.Entry>(), LicenceList.parseAndroid("\n\n  \n", blob("TEXT")))
    }

    // ---- the Rust half ---------------------------------------------------------------------

    private val rustFixture = """
        4PDFs document engine — open-source licences

        Generated; do not edit by hand.

        ===4PDFS-LICENCE=== MIT License
        ===4PDFS-USED-BY=== serde 1.0.229, serde_json 1.0.154
        Permission is hereby granted, free of charge, to serde's authors.
        ===4PDFS-LICENCE=== MIT License
        ===4PDFS-USED-BY=== fax 0.3.0
        Permission is hereby granted, free of charge, to fax's author.
        ===4PDFS-LICENCE=== Apache License 2.0
        ===4PDFS-USED-BY=== moxcms 0.8.1, pxfm 0.1.30
        Licensed under the Apache License, Version 2.0.
    """.trimIndent()

    @Test
    fun `reads a licence, the crates under it, and its text`() {
        val entries = LicenceList.parseRust(rustFixture)
        assertEquals(3, entries.size)
        assertTrue(entries.all { it.part == LicenceList.Part.Rust })
        val apache = entries.single { it.name == "Apache License 2.0" }
        assertEquals(listOf("moxcms 0.8.1", "pxfm 0.1.30"), apache.usedBy)
        assertEquals("Licensed under the Apache License, Version 2.0.", apache.text)
    }

    /**
     * cargo-about emits one record per distinct TEXT, so many crates with different MIT copyright
     * lines are many records all named "MIT License". They must all survive, and be ordered by the
     * crates they cover — the name alone would not distinguish them.
     */
    @Test
    fun `keeps every record of a repeated licence name and orders by crate`() {
        val entries = LicenceList.parseRust(rustFixture)
        val mit = entries.filter { it.name == "MIT License" }
        assertEquals(2, mit.size)
        assertEquals(listOf("fax 0.3.0"), mit[0].usedBy)
        assertEquals(listOf("serde 1.0.229", "serde_json 1.0.154"), mit[1].usedBy)
        assertEquals(listOf("fax 0.3.0", "moxcms 0.8.1", "serde 1.0.229"), entries.map { it.usedBy.first() })
    }

    @Test
    fun `the preamble is everything before the first record`() {
        val preamble = LicenceList.rustPreamble(rustFixture)
        assertTrue(preamble.startsWith("4PDFs document engine"))
        assertTrue(preamble.endsWith("do not edit by hand."))
        assertFalse(preamble.contains("===4PDFS-LICENCE==="))
    }

    @Test
    fun `skips a record with no used-by line or no text`() {
        val broken = """
            ===4PDFS-LICENCE=== Good
            ===4PDFS-USED-BY=== alpha 1.0
            the text
            ===4PDFS-LICENCE=== NoUsedBy
            straight into a body with no used-by line
            ===4PDFS-LICENCE=== NoText
            ===4PDFS-USED-BY=== beta 1.0
        """.trimIndent()
        assertEquals(listOf("Good"), LicenceList.parseRust(broken).map { it.name })
    }

    @Test
    fun `a file with no records yields nothing and does not throw`() {
        assertEquals(emptyList<LicenceList.Entry>(), LicenceList.parseRust(""))
        assertEquals(emptyList<LicenceList.Entry>(), LicenceList.parseRust("just a preamble, no records"))
        assertEquals("just a preamble, no records", LicenceList.rustPreamble("just a preamble, no records"))
    }

    /** A crate list is split on commas; a single crate must not come back with stray whitespace. */
    @Test
    fun `trims the crate list`() {
        val one = """
            ===4PDFS-LICENCE=== MIT License
            ===4PDFS-USED-BY=== lonely 1.0
            text
        """.trimIndent()
        assertEquals(listOf("lonely 1.0"), LicenceList.parseRust(one)[0].usedBy)
    }
}
