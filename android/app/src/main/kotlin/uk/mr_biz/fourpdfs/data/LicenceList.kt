package uk.mr_biz.fourpdfs.data

/**
 * The open-source attribution list. 4PDFs has two dependency worlds and neither tool sees the
 * other, so both are read here and shown on one screen:
 *
 *  - **Android**, from the OSS-licences Gradle plugin (app/build.gradle.kts says why the plugin is
 *    applied but its runtime library is not). It writes `third_party_license_metadata`, one
 *    `"<offset>:<length> <name>"` line per component, and `third_party_licenses`, the texts those
 *    byte offsets point into. Several components usually share one text, which is why the format
 *    is an index rather than a list of pairs.
 *  - **Rust**, from `android/scripts/generate-rust-licences.sh` (cargo-about) into the checked-in
 *    `res/raw/rust_licences.txt`. That file is sentinel-delimited: a record opens with
 *    `===4PDFS-LICENCE=== <licence>`, then `===4PDFS-USED-BY=== <crate> <version>, ...`, then the
 *    licence text. Anything before the first sentinel is the file's own preamble.
 *
 * Pure Kotlin on purpose: no Context, no resources, no Android types, so both formats are covered
 * by LicenceListTest on the host rather than only on a device.
 */
object LicenceList {

    /** `offset:length name` — the plugin's format. */
    private val ANDROID_LINE = Regex("""^(\d+):(\d+) (.+)$""")

    private const val RUST_LICENCE = "===4PDFS-LICENCE=== "
    private const val RUST_USED_BY = "===4PDFS-USED-BY=== "

    /**
     * What the plugin writes for a variant where AGP generates no dependency list, which is every
     * variant but release. A debug build shows one row saying so; the screen says it in its own
     * words instead (see [isPlaceholder]).
     */
    private const val PLACEHOLDER_PREFIX = "Licenses are only provided in build variants"

    /**
     * Licence URLs a POM gave INSTEAD of a text. 4PDFs declares NO permissions at all, so it
     * cannot follow a link: a bare URL attributes nothing a reader can reach, and the canonical
     * text bundled in res/raw is substituted. Both spellings occur in the wild.
     */
    private val APACHE_2_0_URLS = setOf(
        "http://www.apache.org/licenses/LICENSE-2.0.txt",
        "https://www.apache.org/licenses/LICENSE-2.0.txt",
        "http://www.apache.org/licenses/LICENSE-2.0",
        "https://www.apache.org/licenses/LICENSE-2.0",
    )

    /** Which half of the app a component belongs to; the screen groups by this. */
    enum class Part { Android, Rust }

    /**
     * One attributed component.
     *
     * [name] is the component for an Android entry and the licence for a Rust one, because that is
     * what each generator records: cargo-about groups crates under a shared text, and the crates
     * are then in [usedBy].
     */
    data class Entry(
        val name: String,
        val text: String,
        val part: Part,
        /** The crates sharing this licence text (Rust entries only). */
        val usedBy: List<String> = emptyList(),
        /** The URL a POM gave in place of a text. Shown above [text]. */
        val url: String? = null,
    )

    /** True when [entries] holds nothing but the plugin's "not this variant" note. */
    fun isPlaceholder(entries: List<Entry>): Boolean =
        entries.size == 1 && entries[0].text.startsWith(PLACEHOLDER_PREFIX)

    /**
     * The Android half. A malformed or out-of-range line is skipped rather than thrown on: a
     * licences screen that refuses to open is worse than one missing a row, and
     * checkGeneratedLicences fails the build where such a fault belongs.
     */
    fun parseAndroid(metadata: String, licences: ByteArray, apache20: String? = null): List<Entry> {
        val out = ArrayList<Entry>()
        for (line in metadata.lineSequence()) {
            if (line.isBlank()) continue
            val m = ANDROID_LINE.matchEntire(line.trim()) ?: continue
            val offset = m.groupValues[1].toLongOrNull() ?: continue
            val length = m.groupValues[2].toLongOrNull() ?: continue
            val name = m.groupValues[3].trim()
            if (name.isEmpty() || offset < 0 || length <= 0 || offset + length > licences.size) continue
            val raw = String(licences, offset.toInt(), length.toInt(), Charsets.UTF_8).trim()
            if (raw.isEmpty()) continue
            out += androidEntry(name, raw, apache20)
        }
        if (isPlaceholder(out)) return out
        return out.distinctBy { it.name.lowercase() to it.text }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    private fun androidEntry(name: String, raw: String, apache20: String?): Entry {
        if (raw in APACHE_2_0_URLS) {
            return if (apache20.isNullOrBlank()) Entry(name, raw, Part.Android)
            else Entry(name, apache20.trim(), Part.Android, url = raw)
        }
        // Some POMs give a terms-of-service link (ML Kit's, the Android SDK's) rather than an
        // open-source licence. There is no text to bundle for those, so the link IS the record.
        if (raw.lineSequence().count() == 1 && (raw.startsWith("http://") || raw.startsWith("https://"))) {
            return Entry(name, "", Part.Android, url = raw)
        }
        return Entry(name, raw, Part.Android)
    }

    /** The preamble cargo-about's template writes before the first record: shown above the list. */
    fun rustPreamble(generated: String): String =
        generated.substringBefore(RUST_LICENCE).trim()

    /**
     * The Rust half. Records are split on the opening sentinel; a record whose second line is not
     * the used-by sentinel is malformed and skipped, for the same reason as above.
     */
    fun parseRust(generated: String): List<Entry> {
        val out = ArrayList<Entry>()
        for (record in generated.split(RUST_LICENCE).drop(1)) {
            val licence = record.substringBefore('\n').trim()
            if (licence.isEmpty()) continue
            val rest = record.substringAfter('\n', "")
            val usedByLine = rest.substringBefore('\n')
            if (!usedByLine.startsWith(RUST_USED_BY)) continue
            val crates = usedByLine.removePrefix(RUST_USED_BY)
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val text = rest.substringAfter('\n', "").trim()
            if (text.isEmpty()) continue
            out += Entry(name = licence, text = text, part = Part.Rust, usedBy = crates)
        }
        // cargo-about emits one record per distinct TEXT, so fifty crates with fifty different MIT
        // copyright lines are fifty records all called "MIT License". Ordering by the crates they
        // cover is what makes the list navigable; the name alone would not distinguish them.
        return out.sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { it.usedBy.firstOrNull() ?: it.name },
        )
    }
}
