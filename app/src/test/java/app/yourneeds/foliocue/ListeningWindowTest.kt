package app.yourneeds.foliocue

import org.junit.Assert.assertEquals
import org.junit.Test

class ListeningWindowTest {
    private fun track(name: String, end: Int, start: Int = 0) = Cue(null, name, start, end)

    @Test fun fiveMinutesReachAcrossSeveralFiles() {
        val chapters = listOf(listOf(track("a", 480_000)), listOf(track("b", 60_000)),
            listOf(track("c", 240_000)), listOf(track("d", 90_000)))
        val result = listeningWindow(0, 0, 360_000, streamWindowMs(1f), chapters.size, chapters::get)
        assertEquals(listOf("a", "b", "c"), result.paths)
        assertEquals(setOf(0, 1, 2), result.chapters.keys)
        assertEquals(listOf("a", "b", "c", "d"),
            listeningWindow(0, 0, 360_000, streamWindowMs(2f), chapters.size, chapters::get).paths)
    }

    @Test fun seekDropsPastChaptersAndSharedFilesAreQueuedOnce() {
        val chapters = listOf(emptyList(), listOf(track("one", 20_000), track("one", 100_000, 20_000)),
            listOf(track("one", 250_000, 100_000)), emptyList(), listOf(track("two", 400_000)))
        val result = listeningWindow(1, 1, 50_000, streamWindowMs(1f), chapters.size, chapters::get)
        assertEquals(listOf("one", "two"), result.paths)
        assertEquals(setOf(1, 2, 3, 4), result.chapters.keys)
    }

    @Test fun longTrackDoesNotFetchNextChapterUntilNeeded() {
        val result = listeningWindow(0, 0, 10_000, streamWindowMs(1f), 400) {
            assertEquals(0, it)
            listOf(track("long", 3_600_000))
        }
        assertEquals(listOf("long"), result.paths)
    }
}
