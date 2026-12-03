package app.yourneeds.foliocue

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class NarratedPageTest {
    @Test fun locationsAndOptionalSentenceGroupsSurviveReopening() {
        val page = NarratedPage(
            mapOf("eins" to "/4/2/1:2", "tür" to "/4/4", "drei" to "/4/4/2/1:0"),
            mapOf("eins" to "text:0", "drei" to "/4/4/2")
        )
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use(page::writeTo)
        assertEquals(page, DataInputStream(bytes.toByteArray().inputStream()).use(NarratedPage::readFrom))
    }

    @Test fun changingOverlayAnchorsInvalidatesLocationsEvenWhenChapterTextIsIdentical() {
        assertNotEquals(narrationAnchorSignature(listOf("wo", "rt")),
            narrationAnchorSignature(listOf("wor", "t")))
        assertEquals(narrationAnchorSignature(listOf("eins", "zwei")),
            narrationAnchorSignature(linkedSetOf("eins", "zwei")))
    }
}
