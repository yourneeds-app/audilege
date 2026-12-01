package app.yourneeds.foliocue

import java.io.IOException
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShelfSnapshotTest {
    @get:Rule val folder = TemporaryFolder()
    private val url = URI("https://example.invalid/books")
    private val features = CatalogFeatures(true, false, true)
    private fun book(n: Int) = CatalogEntry("Fixture $n", url.resolve("/books/$n"), true,
        "Author", editionFileId = n.toLong(), category = "audio", series = "Test series", volume = "$n",
        updated = 123, played = n == 1, readingPercent = 30.0, resumeMode = Mode.Listen, resumeChapter = 2,
        coverRevision = "c1", podcastCover = PodcastCover(3, "art"), hasPodcastGuide = true)

    @Test fun restoreCompleteShelvesOnColdStartAndKeepAccountsSeparate() = runBlocking {
        val disk = folder.newFolder()
        val session = ShelfSnapshot(disk, "a")
        val second = URI("$url?page=1")
        val page = completeAccountShelf(url) {
            if (it == url) CatalogPage(listOf(book(1)), second, features)
            else CatalogPage(listOf(book(1), book(2)), null, features)
        }
        session.saveCatalog(page)
        session.saveRecent(listOf(book(2)))
        assertTrue(session.recentlyFetched())
        val reopened = ShelfSnapshot(disk, "a")
        assertEquals(CatalogPage(listOf(book(1), book(2)), null, features), reopened.restoreCatalog())
        assertEquals(listOf(book(2)), reopened.restoreRecent())
        assertNull(ShelfSnapshot(disk, "b").restoreCatalog())
        reopened.saveRecent(emptyList())
        assertEquals(emptyList<CatalogEntry>(), ShelfSnapshot(disk, "a").restoreRecent())
    }

    @Test fun secondPageFailureKeepsThePreviousCompleteCatalog() = runBlocking {
        val session = ShelfSnapshot(folder.newFolder(), "a")
        val original = CatalogPage(listOf(book(1), book(2)), null, features)
        session.saveCatalog(original)
        val result = runCatching {
            session.saveCatalog(completeAccountShelf(url) {
                if (it == url) CatalogPage(listOf(book(3)), URI("$url?page=1"), features)
                else throw IOException()
            })
        }
        assertTrue(result.isFailure)
        assertEquals(original, session.restoreCatalog())
    }
}
