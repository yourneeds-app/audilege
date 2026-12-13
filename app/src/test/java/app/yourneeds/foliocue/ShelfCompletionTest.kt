package app.yourneeds.foliocue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfCompletionTest {
    private val ebook = ShelfItem("ebook", "Title", "Author", { null }, {}, category = "ebook", bookId = 7)
    private val audio = ebook.copy(key = "audio", category = "audio", bookId = 9, companionId = 7)

    @Test fun coverProgressMatchesTheStartedFilterAndFinishedBadge() {
        assertEquals(.25f, ebook.copy(percent = 25.0).progressFraction)
        assertEquals(null, ebook.progressFraction)
        assertEquals(null, ebook.copy(played = true, percent = 25.0).progressFraction)
        assertEquals(null, ebook.copy(percent = 100.0).progressFraction)
        assertEquals(null, ebook.copy(percent = Double.NaN).progressFraction)
        assertEquals(.5f, groupedShelf(listOf(ebook, audio.copy(percent = 50.0)), ShelfStatus.Started).single().progressFraction)
    }

    @Test fun coverProgressUsesTheLatestSavedPositionIncludingBackwardSeeks() {
        val entry = CatalogEntry("Probe", java.net.URI("https://test.invalid/books/1"), true, readingPercent = 75.0, updated = 100L)
        assertEquals(25.0, shelfProgressPercent(25.0, 110, false, entry), 0.0)
        assertEquals(75.0, shelfProgressPercent(25.0, 95, false, entry), 0.0)
        assertEquals(25.0, shelfProgressPercent(25.0, 95, true, entry), 0.0)
        assertEquals(75.0, shelfProgressPercent(-1.0, 0, false, entry), 0.0)
        assertEquals(25.0, shelfProgressPercent(25.0, 100, false, null), 0.0)
    }

    @Test fun finishedReadAlongAppearsOnceUnderAllAndInEachPlayableCategory() {
        val aligned = ebook.copy(key = "aligned", category = "audilege", bookId = 11)
        val podcast = audio.copy(key = "podcast", category = "podcast", bookId = 13, companionId = null)
        val shelf = listOf(ebook, audio, aligned, podcast)
        fun keys(filter: String) = groupedShelf(shelf.filter { it.matchesCategory(filter) }, ShelfStatus.All).map { it.key }
        assertEquals(listOf("ebook", "aligned", "podcast"), keys(""))
        assertEquals(listOf("ebook", "aligned"), keys("ebook"))
        assertEquals(listOf("audio", "aligned"), keys("audio"))
        assertEquals(listOf("aligned"), keys("audilege"))
        assertEquals(listOf("podcast"), keys("podcast"))
        assertEquals(Mode.Read, readAlongShelfMode(aligned.category, "ebook"))
        assertEquals(Mode.Listen, readAlongShelfMode(aligned.category, "audio"))
        assertEquals(Mode.Follow, readAlongShelfMode(aligned.category, "audilege"))
        assertEquals(null, readAlongShelfMode(aligned.category, ""))
    }

    @Test fun pairedTitleShowsImportedFinishAndKeepsEditionStatesIndependent() {
        val finishedAudio = audio.copy(played = true)
        val pair = listOf(ebook, finishedAudio)
        val grouped = groupedShelf(pair, ShelfStatus.All).single()
        assertEquals("audio", grouped.key)
        assertTrue(grouped.played)
        assertEquals(grouped, groupedShelf(pair, ShelfStatus.Finished).single())
        assertFalse(groupedShelf(listOf(ebook), ShelfStatus.All).single().played)
        assertTrue(groupedShelf(listOf(ebook), ShelfStatus.Finished).isEmpty())
        assertEquals(finishedAudio, groupedShelf(listOf(finishedAudio), ShelfStatus.Finished).single())
    }

    @Test fun speakerFlowWaitsForPcmAndIgnoresAFullQueueWhenDetectingStalls() {
        assertEquals(SpeakerFlow.Waiting, speakerFlow(3000, 1000, 0, 0))
        assertEquals(SpeakerFlow.Sending, speakerFlow(5000, 1000, 4500, 0))
        assertEquals(SpeakerFlow.Sending, speakerFlow(16000, 1000, 4500, 1200))
        assertEquals(SpeakerFlow.Stalled, speakerFlow(16000, 1000, 4500, 0))
    }

    @Test fun numericVolumeOrderKeepsMissingVolumesLast() {
        val volumes = listOf("", "10", "2,5", "2")
        assertEquals(listOf("2", "2,5", "10", ""), volumes.sortedWith { a,b -> compareVolume(a,b,false) })
        assertEquals(listOf("10", "2,5", "2", ""), volumes.sortedWith { a,b -> compareVolume(a,b,true) })
    }

    @Test fun naturalFinishAndStartedStateFollowTheLinkedEditionOnly() {
        val finishedPair = listOf(ebook.copy(percent = 12.0), audio.copy(percent = 100.0))
        assertEquals("ebook", groupedShelf(finishedPair, ShelfStatus.Started).single().key)
        assertTrue(groupedShelf(finishedPair, ShelfStatus.All).single().otherFinished)
        val inverse = listOf(ebook.copy(percent = 100.0), audio.copy(percent = 23.0))
        assertEquals("audio", groupedShelf(inverse, ShelfStatus.Started).single().key)
        assertEquals(.23f, groupedShelf(inverse, ShelfStatus.All).single().progressFraction)
        assertEquals("ebook", groupedShelf(inverse, ShelfStatus.Finished).single().key)
        assertEquals(100.0, groupedShelf(finishedPair, ShelfStatus.Finished).single().percent, 0.0)
        val startedPair = listOf(ebook, audio.copy(percent = 50.0))
        assertEquals(50.0, groupedShelf(startedPair, ShelfStatus.Started).single().percent, 0.0)
        val unrelated = listOf(ebook, audio.copy(played = true, companionId = null))
        assertEquals(2, groupedShelf(unrelated, ShelfStatus.All).size)
        assertEquals("audio", groupedShelf(unrelated, ShelfStatus.Finished).single().key)
    }
}
