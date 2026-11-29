package uk.mr_biz.fourpdfs.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun roundTripsAndClamps() {
        val s = Settings(
            pageSize = PageSize.Letter,
            imageMode = ImageMode.BlackWhite,
            jpegQuality = 200,
            resolution = Resolution.Dpi150,
            originals = OriginalsPolicy.Never,
            splitSpreads = true,
            ocr = false,
            library = LibraryLocation.Volume("/storage/1234-5678/Android/data/x/files", "SD card"),
            rawFolder = Folder("content://tree", "Scans"),
            useOwnColours = true,
        )
        val file = File(temp.root, "settings.json")
        s.save(file)
        val loaded = Settings.load(file)
        assertEquals(s.copy(jpegQuality = 100), loaded)
        assertEquals("SD card", loaded.library.label)
        assertTrue(loaded.outputLabel().endsWith(", spreads split"))
        assertEquals("Black & white, 150 dpi, Letter, spreads split", loaded.outputLabel())
        // Small documents record their placement; a per-scan override changes the label.
        val passport = Settings(pageSize = PageSize.Passport)
        assertEquals("Greyscale q60, 200 dpi, Passport on A4", passport.outputLabel())
        assertEquals("Greyscale q60, 200 dpi, Passport", passport.copy(placeOnA4 = false).outputLabel())
        assertEquals("Greyscale q60, 200 dpi, Receipt on A4", Settings().forScan(PageSize.Receipt).outputLabel())
        assertEquals(Settings(), Settings().forScan(null))
        assertEquals("D:19700101000000Z", Settings.pdfDate(0))
        assertEquals("D:20260101000000Z", Settings.pdfDate(1767225600))

        // Defaults, missing file, unreadable file, and a picked folder.
        assertEquals(Settings(), Settings.load(File(temp.root, "missing.json")))
        File(temp.root, "bad.json").writeText("{")
        assertEquals(Settings(), Settings.load(File(temp.root, "bad.json")))
        assertEquals("Greyscale q60, 200 dpi, A4", Settings().outputLabel())
        val picked = Settings.fromJson(JSONObject("""{"library":{"kind":"folder","uri":"content://t","label":"Docs/Scans"}}"""))
        assertEquals(LibraryLocation.Picked(Folder("content://t", "Docs/Scans")), picked.library)
        assertNull(picked.rawFolder)
        // OCR is on unless switched off, and a file from before the switch reads as on.
        assertTrue(Settings().ocr && picked.ocr)
        // It is decided when the scan is made, so it is not part of the rebuild label.
        assertEquals(Settings().outputLabel(), Settings(ocr = false).outputLabel())
    }

    /**
     * A settings file that is there but unreadable must be told apart from one that is absent
     * (P4 part 1). Both fall back to the defaults, and the defaults put the library on internal
     * storage — so a user whose scans are on a card or in a picked folder would otherwise be
     * shown an empty library with no reason given. [Settings.read] says which case it was, and
     * leaves the bad file exactly as it found it.
     */
    @Test
    fun anUnreadableFileIsToldApartFromAMissingOne() {
        val missing = File(temp.root, "missing.json")
        assertEquals(Settings.Read(Settings(), false), Settings.read(missing))

        val bad = File(temp.root, "bad.json")
        bad.writeText("{\"jpeg_quality\": 4")
        val read = Settings.read(bad)
        assertEquals(Settings(), read.settings)
        assertTrue(read.unreadable)
        assertEquals(LibraryLocation.Internal, read.settings.library)
        // The evidence of what went wrong is kept: reading never rewrites the file.
        assertEquals("{\"jpeg_quality\": 4", bad.readText())

        val good = File(temp.root, "good.json")
        Settings(jpegQuality = 42).save(good)
        val readGood = Settings.read(good)
        assertEquals(42, readGood.settings.jpegQuality)
        assertTrue(!readGood.unreadable)
    }

    @Test
    fun optionsJsonForTheEngine() {
        val o = JSONObject(Settings().optionsJson())
        assertEquals("A4", o.getString("page_size"))
        assertEquals("Gray", o.getString("image_mode"))
        assertEquals(60, o.getInt("jpeg_quality"))
        assertEquals(200.0, o.getDouble("max_dpi"), 0.0)
        assertEquals(false, o.getBoolean("split_spreads"))
        assertEquals(true, o.getBoolean("place_on_a4"))
        assertTrue(o.isNull("title") && o.isNull("created"))
        val titled = JSONObject(Settings(pageSize = PageSize.A3).optionsJson("Letter", "D:20261014090000Z"))
        assertEquals("A3", titled.getString("page_size"))
        assertEquals("Letter", titled.getString("title"))
        assertEquals("D:20261014090000Z", titled.getString("created"))
        val original = JSONObject(Settings(resolution = Resolution.Original, imageMode = ImageMode.Color).optionsJson())
        assertTrue(original.isNull("max_dpi"))
        assertEquals("Color", original.getString("image_mode"))
    }
}
