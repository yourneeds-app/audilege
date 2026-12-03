package app.yourneeds.foliocue

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChapterIndexTest {
    @get:Rule val folder = TemporaryFolder()
    private val book get() = File(folder.root, "fixture.epub")

    @Test fun persistedChapterSurvivesReopeningAndRepairsATornFile() {
        val cues = listOf(Cue(null, "a", 0, 27), Cue("b", "a", 27, 35), Cue("c", "a2", 0, 100))
        fun get(build: () -> List<Cue>) = ChapterIndex(book, false).get(
            "cues", "chapter", "revision", ::readChapterCues, ::writeChapterCues, build)
        assertEquals(cues, get { cues })
        assertEquals(cues, get { error("Repeated chapter should load the disk index") })
        val stored = folder.root.listFiles()!!.single()
        val damaged = stored.readBytes()
        damaged[damaged.lastIndex] = damaged.last().inc()
        stored.writeBytes(damaged)
        var rebuilds = 0
        assertEquals(cues, get { rebuilds++; cues })
        assertEquals(1, rebuilds)
        assertEquals(cues, get { error("Rebuild should repair corrupted index") })
        ChapterIndex.remove(book)
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    private val manifest = """<package><manifest>
        <item id="c" href="c.xhtml" media-type="application/xhtml+xml" media-overlay="o"/>
        <item id="o" href="o.smil" media-type="application/smil+xml"/>
        <item id="a" href="a.mp3" media-type="audio/mpeg"/>
        </manifest><spine><itemref idref="c"/></spine></package>"""
    private val entries = mutableMapOf(
        "META-INF/container.xml" to """<container><rootfile full-path="package.opf"/></container>""",
        "package.opf" to manifest,
        "o.smil" to """<smil><par><text src="c.xhtml#one"/><audio src="a.mp3" clipEnd="1s"/></par></smil>""",
    )

    private fun zip() = ZipOutputStream(book.outputStream()).use { out ->
        for ((path, text) in entries) {
            out.putNextEntry(ZipEntry(path))
            out.write(text.toByteArray())
            out.closeEntry()
        }
    }

    @Test fun localReplacementWithIdenticalSizeAndMtimeUpdatesTimings() {
        zip()
        val mtime = book.lastModified()
        val original = Publication(book)
        assertEquals(1000, original.cues(original.spine.first()).single().end)
        entries["o.smil"] = entries.getValue("o.smil").replace("1s", "2s")
        zip()
        assertTrue(book.setLastModified(mtime))
        val replaced = Publication(book)
        assertEquals(2000, replaced.cues(replaced.spine.first()).single().end)
    }

    @Test fun streamedResourcesAreValidatedEvenWhenFileIdAndPathsAreReused() {
        fun open() = Publication("Fixture", { entries[it]?.byteInputStream() },
            chapterIndex = ChapterIndex(book, archive = false))
        fun cues() = open().let { it.cues(it.spine.single()) }
        assertEquals(1000, cues().single().end)
        entries["o.smil"] = entries.getValue("o.smil").replace("1s", "2s")
        assertEquals(2000, cues().single().end)
        entries["package.opf"] = manifest.replace("audio/mpeg", "image/png")
        assertTrue(cues().isEmpty())
        assertEquals(1, folder.root.listFiles()!!.size)
    }
}
