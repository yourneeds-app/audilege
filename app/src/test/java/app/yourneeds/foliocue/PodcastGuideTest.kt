package app.yourneeds.foliocue

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PodcastGuideTest {
    @Test fun untimedTextRemainsSearchableAndDoesNotSeekToZero() {
        val source = JSONObject("""{"chapters":[{"start":0,"text":"Intro"}],"transcript":[{"start":null,"text":"First paragraph"},{"start":13.805,"text":"Timed line"}]}""")
        val guide = decodeEpisodeGuide(source)
        assertEquals(0, guide.chapters.single().millis)
        assertNull(guide.transcript.first().millis)
        assertEquals(13805,guide.transcript.last().millis)
    }

    @Test fun absolutePodcastTimestampResolvesToTheCorrectEmbeddedAudioChapter() {
        val data = mapOf(
            "META-INF/container.xml" to """<container><rootfile full-path="book.opf"/></container>""",
            "book.opf" to """<package><metadata><meta property="media:duration" refines="#s0">12s</meta>
                <meta property="media:duration" refines="#s1">5s</meta></metadata><manifest>
                <item id="p0" href="0.xhtml" media-type="application/xhtml+xml" media-overlay="s0"/>
                <item id="p1" href="1.xhtml" media-type="application/xhtml+xml" media-overlay="s1"/></manifest>
                <spine><itemref idref="p0"/><itemref idref="p1"/></spine></package>""",
        )
        val book = Publication("Fictional test episode",{ path -> data.getValue(path).byteInputStream() })
        assertEquals(0,podcastTarget(book,11999)?.chapter)
        assertEquals(1,podcastTarget(book,12000)?.chapter)
        assertEquals(1,podcastTarget(book,12001)?.audioMs)
        assertNull(podcastTarget(book,17000))
    }
}
