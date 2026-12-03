package app.yourneeds.foliocue

import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderDocumentTest {
    @Test fun streamsOriginalBytesAroundAppearanceAndClosesResource() {
        val head = "<?xml version='1.0'?><html><head><title>Grüße</title>"
        val rest = "</head><body>" + "Kapitel &amp; Fußnote ".repeat(1200) + "</body></html>"
        val bytes = (head + rest).toByteArray()
        var closed = false
        val resource = object : ByteArrayInputStream(bytes) {
            override fun close() { closed = true; super.close() }
        }
        readerDocument(resource, "body{color:black}").use {
            assertTrue(resource.available() > 0)
            assertEquals(head + "<style id=\"foliocue-page-style\">body{color:black}</style>" + rest,
                it.reader().readText())
        }
        assertTrue(closed)
    }

    @Test fun unfamiliarDocumentsPassThroughUnchanged() {
        val documents = listOf(
            "<html><head><!-- </head><body> --></head><body>Text".toByteArray(),
            "<html><head><script>let s='</head><body>'</script></head><body>Text".toByteArray(),
            ("<html><head><title>" + "x".repeat(9000) + "</title></head><body>Text").toByteArray(),
            "<html><head></head><body>Text".toByteArray(Charsets.UTF_16),
        )
        for (original in documents) readerDocument(original.inputStream(), "body{}").use {
            assertArrayEquals(original, it.readBytes())
        }
    }
}
