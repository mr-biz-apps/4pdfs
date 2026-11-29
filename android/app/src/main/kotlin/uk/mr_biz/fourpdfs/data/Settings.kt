package uk.mr_biz.fourpdfs.data

import org.json.JSONObject
import java.io.File

/**
 * How scanned pixels become PDF page sizes. Sheets turn with the capture; a passport, card
 * or receipt is a page of its own size, or at true size on an A4 sheet (`placeOnA4`).
 *
 * [small] marks those three. The engine keeps the same list under the same name
 * (`PageSize::small` in `crates/scan-jni/src/lib.rs`) and never splits a small document as
 * a double page; the two lists must stay identical.
 */
enum class PageSize(val small: Boolean) {
    A3(false), A4(false), A5(false), Letter(false), Passport(true), Card(true), Receipt(true),
    /** As captured: the page follows the pixel count at 300 dpi. */
    Dpi300(false);

    /** The label the output settings are recorded under (English, stored in sidecars). */
    fun recordLabel(placeOnA4: Boolean): String {
        val base = when (this) {
            A3 -> "A3"; A4 -> "A4"; A5 -> "A5"; Letter -> "Letter"
            Passport -> "Passport"; Card -> "Card"; Receipt -> "Receipt"; Dpi300 -> "300 dpi"
        }
        return if (small && placeOnA4) "$base on A4" else base
    }
}

/** How page images are stored. */
enum class ImageMode { Gray, BlackWhite, Color }

/** Resolution cap written to the PDF; OCR always reads the full capture. */
enum class Resolution(val maxDpi: Double?) {
    Original(null), Dpi300(300.0), Dpi200(200.0), Dpi150(150.0), Dpi100(100.0), Dpi75(75.0)
}

/** What happens to the original captures kept beside each PDF. */
enum class OriginalsPolicy { Never, UntilExport, Always }

/** A folder the user picked through the system picker: its tree URI and a display name. */
data class Folder(val uri: String, val label: String)

/** Where the scan library lives. */
sealed class LibraryLocation {
    abstract val label: String

    object Internal : LibraryLocation() {
        override val label = "Internal storage"
    }

    /** The app's private folder on a removable volume; [path] is its files directory there. */
    data class Volume(val path: String, override val label: String) : LibraryLocation()

    data class Picked(val folder: Folder) : LibraryLocation() {
        override val label get() = folder.label
    }
}

/**
 * The user's settings, persisted as JSON in the app's files directory. Unknown or missing
 * fields take their defaults, so older files load.
 */
data class Settings(
    val pageSize: PageSize = PageSize.A4,
    /** A passport, card or receipt at true size on an A4 sheet, like a photocopy. */
    val placeOnA4: Boolean = true,
    val imageMode: ImageMode = ImageMode.Gray,
    val jpegQuality: Int = 60,
    val resolution: Resolution = Resolution.Dpi200,
    val originals: OriginalsPolicy = OriginalsPolicy.UntilExport,
    val splitSpreads: Boolean = false,
    /**
     * Read each scan's text and write the invisible text layer. Decided when the scan is
     * made: off, the recogniser does not run and the PDF carries no text layer.
     */
    val ocr: Boolean = true,
    val library: LibraryLocation = LibraryLocation.Internal,
    val rawFolder: Folder? = null,
    /** FAMILY-LOOK.md rule 1: the switch that reaches the fallback palette. */
    val useOwnColours: Boolean = false,
) {
    /**
     * A short description of the output settings, stored with each PDF so a later export
     * knows whether to rebuild it. Also the engine's view of "built with".
     */
    fun outputLabel(): String {
        val mode = when (imageMode) {
            ImageMode.Gray -> "Greyscale"
            ImageMode.BlackWhite -> "Black & white"
            ImageMode.Color -> "Colour"
        }
        val quality = if (imageMode == ImageMode.BlackWhite) "" else " q${jpegQuality.coerceIn(1, 100)}"
        val res = when (resolution) {
            Resolution.Original -> "Original"
            else -> "${resolution.maxDpi!!.toInt()} dpi"
        }
        val page = pageSize.recordLabel(placeOnA4)
        val split = if (splitSpreads) ", spreads split" else ""
        return "$mode$quality, $res, $page$split"
    }

    /** These settings with one scan's own page choice applied, when it has one. */
    fun forScan(pageOverride: PageSize?): Settings = if (pageOverride == null) this else copy(pageSize = pageOverride)

    /**
     * The engine's `BuildOptions` for these settings (see `ScanPdf`), with the document's
     * title and its creation date in PDF form (`D:YYYYMMDDHHmmSSZ`).
     */
    fun optionsJson(title: String? = null, created: String? = null): String =
        JSONObject()
            .put("page_size", pageSize.name)
            .put("place_on_a4", placeOnA4)
            .put("image_mode", imageMode.name)
            .put("jpeg_quality", jpegQuality.coerceIn(1, 100))
            .put("max_dpi", resolution.maxDpi ?: JSONObject.NULL)
            .put("split_spreads", splitSpreads)
            .put("title", title ?: JSONObject.NULL)
            .put("created", created ?: JSONObject.NULL)
            .toString()

    fun toJson(): JSONObject {
        val o = JSONObject()
            .put("page_size", pageSize.name)
            .put("place_on_a4", placeOnA4)
            .put("image_mode", imageMode.name)
            .put("jpeg_quality", jpegQuality)
            .put("resolution", resolution.name)
            .put("originals", originals.name)
            .put("split_spreads", splitSpreads)
            .put("ocr", ocr)
            .put("use_own_colours", useOwnColours)
        o.put(
            "library",
            when (val l = library) {
                LibraryLocation.Internal -> JSONObject().put("kind", "internal")
                is LibraryLocation.Volume -> JSONObject().put("kind", "volume").put("path", l.path).put("label", l.label)
                is LibraryLocation.Picked -> JSONObject().put("kind", "folder").put("uri", l.folder.uri).put("label", l.folder.label)
            },
        )
        o.put("raw_folder", rawFolder?.let { JSONObject().put("uri", it.uri).put("label", it.label) } ?: JSONObject.NULL)
        return o
    }

    fun save(file: File) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(toJson().toString(2))
        if (!tmp.renameTo(file)) {
            file.writeText(toJson().toString(2))
            tmp.delete()
        }
    }

    /**
     * What [Settings.read] found: the settings to use, and whether the file was there but
     * could not be read. The caller needs the two apart, because falling back to defaults
     * silently moves a library that is on a card or in a picked folder back to internal
     * storage.
     */
    data class Read(val settings: Settings, val unreadable: Boolean)

    companion object {
        inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
            enumValues<E>().firstOrNull { it.name == name } ?: default

        /** A time in PDF date form, UTC: `D:YYYYMMDDHHmmSSZ`. */
        fun pdfDate(epochSecs: Long): String {
            val t = java.time.Instant.ofEpochSecond(epochSecs).atZone(java.time.ZoneOffset.UTC)
            return "D:" + java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss").format(t) + "Z"
        }

        fun fromJson(o: JSONObject): Settings {
            val lib = o.optJSONObject("library")
            val library: LibraryLocation = when (lib?.optString("kind")) {
                "volume" -> LibraryLocation.Volume(lib.optString("path"), lib.optString("label"))
                "folder" -> LibraryLocation.Picked(Folder(lib.optString("uri"), lib.optString("label")))
                else -> LibraryLocation.Internal
            }
            val raw = o.optJSONObject("raw_folder")?.let { Folder(it.optString("uri"), it.optString("label")) }
            val d = Settings()
            return Settings(
                pageSize = enumOr(o.optString("page_size", null), d.pageSize),
                placeOnA4 = o.optBoolean("place_on_a4", d.placeOnA4),
                imageMode = enumOr(o.optString("image_mode", null), d.imageMode),
                jpegQuality = o.optInt("jpeg_quality", d.jpegQuality).coerceIn(1, 100),
                resolution = enumOr(o.optString("resolution", null), d.resolution),
                originals = enumOr(o.optString("originals", null), d.originals),
                splitSpreads = o.optBoolean("split_spreads", d.splitSpreads),
                ocr = o.optBoolean("ocr", d.ocr),
                library = library,
                rawFolder = raw,
                useOwnColours = o.optBoolean("use_own_colours", d.useOwnColours),
            )
        }

        /**
         * Load from [file], falling back to defaults when missing or unreadable, and saying
         * which. The fallback is kept deliberately: refusing to start is worse. Nothing here
         * rewrites a file it could not read — a corrupt file is the only evidence of what went
         * wrong, and the only writer is the view model, when the user changes a setting.
         */
        fun read(file: File): Read =
            try {
                if (file.isFile) Read(fromJson(JSONObject(file.readText())), false) else Read(Settings(), false)
            } catch (e: Exception) {
                Read(Settings(), file.isFile)
            }

        /** Load from [file], falling back to defaults when missing or unreadable. */
        fun load(file: File): Settings = read(file).settings
    }
}
