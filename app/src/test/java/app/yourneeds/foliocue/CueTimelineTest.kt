package app.yourneeds.foliocue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CueTimelineTest {
    @Test fun sharedPhraseAndWordStartDoesNotMaskSubsequentWords() {
        val timeline = CueTimeline(listOf(Cue("phrase", "a", 50, 950), Cue("first", "a", 50, 220),
            Cue("second", "a", 220, 430), Cue("third", "a", 550, 900)), 0)
        assertEquals(CueAdvance.CONTINUE,timeline.advance(50,false))
        assertEquals("first", timeline.cue.fragment)
        assertEquals(CueAdvance.CONTINUE,timeline.advance(260,false))
        assertEquals("second", timeline.cue.fragment)
    }
    @Test fun sameTrackGapDoesNotSeekOrInterruptTheAudio() {
        val timeline = CueTimeline(listOf(
            Cue("one", "part.mp3", 10, 190),
            Cue("two", "part.mp3", 610, 640),
            Cue("three", "part.mp3", 650, 900),
        ), 0)

        assertEquals(CueAdvance.CONTINUE, timeline.advance(200, false))
        assertEquals(1, timeline.index)
        assertEquals(CueAdvance.CONTINUE, timeline.advance(609, false))
        assertEquals(CueAdvance.CONTINUE, timeline.advance(610, false))
        assertEquals("two", timeline.cue.fragment)
        assertEquals(CueAdvance.CONTINUE, timeline.advance(650, false))
        assertEquals("three", timeline.cue.fragment)
    }

    @Test fun overlappingWordsSwitchAtTheNextOnsetWithoutSeeking() {
        val timeline = CueTimeline(listOf(
            Cue("first", "same.mp3", 100, 390),
            Cue("second", "same.mp3", 250, 300),
            Cue("third", "same.mp3", 360, 500),
        ), 0)
        assertEquals(CueAdvance.CONTINUE, timeline.advance(249, false))
        assertEquals("first", timeline.cue.fragment)
        assertEquals(CueAdvance.CONTINUE, timeline.advance(250, false))
        assertEquals("second", timeline.cue.fragment)
        assertEquals(CueAdvance.CONTINUE, timeline.advance(330, false))
        assertEquals("third", timeline.cue.fragment)
    }

    @Test fun seeksOnBackwardsClipsAndSwitchesAtTheEndOfAnAudioPart() {
        val timeline = CueTimeline(listOf(
            Cue("one", "part.mp3", 600, 800),
            Cue("two", "part.mp3", 20, 210),
            Cue("three", "next.mp3", 0, 300),
        ), 0)

        assertEquals(CueAdvance.SEEK, timeline.advance(800, false))
        assertEquals("two", timeline.cue.fragment)
        assertEquals(CueAdvance.NEXT_TRACK, timeline.advance(210, false))
        assertEquals("next.mp3", timeline.cue.audio)
        assertEquals(CueAdvance.FINISHED, timeline.advance(300, false))
    }

    @Test fun playsASeparateTracksUnmarkedTailBeforeSwitching() {
        val timeline = CueTimeline(listOf(
            Cue("first", "part.mp3", 0, 6_000),
            Cue("last", "part.mp3", 6_000, 10_000),
            Cue("next", "next.mp3", 0, 6_000),
        ), 0)
        val tail = timeline.unmarkedTrackTail(13_000)
        assertEquals(1, tail)
        assertEquals(CueAdvance.CONTINUE, timeline.advance(12_999, false, tail))
        assertEquals("part.mp3", timeline.cue.audio)
        assertEquals(CueAdvance.NEXT_TRACK, timeline.advance(13_000, true, tail))
        val finalTail = timeline.unmarkedTrackTail(8_000)
        assertEquals(CueAdvance.CONTINUE, timeline.advance(7_999, false, finalTail))
        assertEquals(CueAdvance.FINISHED, timeline.advance(8_000, true, finalTail))
    }

    @Test fun doesNotExtendAnExplicitClipWhenTheAudioIsUsedAgain() {
        val timeline = CueTimeline(listOf(
            Cue("part", "shared.m4b", 8_000, 10_000),
            Cue("middle", "other.mp3", 0, 4_000),
            Cue("return", "shared.m4b", 2_000, 4_000),
        ), 0)
        assertNull(timeline.unmarkedTrackTail(13_000))
        assertEquals(CueAdvance.NEXT_TRACK, timeline.advance(10_000, false))
        assertNull(timeline.unmarkedTrackTail(70_000))
    }
}
