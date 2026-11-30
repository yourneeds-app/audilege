package app.yourneeds.foliocue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfCompletionTest {
    private val ebook = ShelfItem("ebook", "Title", "Author", { null }, {}, category = "ebook", bookId = 7)
    private val audio = ebook.copy(key = "audio", category = "audio", bookId = 9, companionId = 7)

    @Test fun pairedTitleShowsImportedFinishAndKeepsEditionStatesIndependent() {
        val finishedAudio = audio.copy(played = true)
        val pair = listOf(ebook, finishedAudio)
        val grouped = groupedShelf(pair, ShelfStatus.All).single()
        assertEquals("ebook", grouped.key)
        assertTrue(grouped.played)
        assertEquals(grouped, groupedShelf(pair, ShelfStatus.Finished).single())
        assertFalse(groupedShelf(listOf(ebook), ShelfStatus.All).single().played)
        assertTrue(groupedShelf(listOf(ebook), ShelfStatus.Finished).isEmpty())
        assertEquals(finishedAudio, groupedShelf(listOf(finishedAudio), ShelfStatus.Finished).single())
    }

    @Test fun naturalFinishAndStartedStateFollowTheLinkedEditionOnly() {
        val finishedPair = listOf(ebook.copy(percent = 12.0), audio.copy(percent = 100.0))
        assertTrue(groupedShelf(finishedPair, ShelfStatus.Started).isEmpty())
        assertEquals(100.0, groupedShelf(finishedPair, ShelfStatus.Finished).single().percent, 0.0)
        val startedPair = listOf(ebook, audio.copy(percent = 50.0))
        assertEquals(50.0, groupedShelf(startedPair, ShelfStatus.Started).single().percent, 0.0)
        val unrelated = listOf(ebook, audio.copy(played = true, companionId = null))
        assertEquals(2, groupedShelf(unrelated, ShelfStatus.All).size)
        assertEquals("audio", groupedShelf(unrelated, ShelfStatus.Finished).single().key)
    }
}
