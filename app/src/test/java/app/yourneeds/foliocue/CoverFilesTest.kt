package app.yourneeds.foliocue

import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aLuoAAAAASUVORK5CYII=")

    @Test fun largeCoverSurvivesRestartAndOnlyChangedRevisionDownloadsAgain() = runBlocking {
        var requests = 0
        val source = {
            requests++
            png.copyOf(13 * 1024 * 1024).inputStream()
        }
        val old = versionedCoverKey("audio:41", "revision-A")
        val new = versionedCoverKey("audio:41", "revision-B")
        fun decode(file: java.io.File) = java.io.DataInputStream(file.inputStream()).use { input ->
            ByteArray(png.size).also(input::readFully).takeIf { it.contentEquals(png) }
        }
        assertNotNull(CoverFiles(folder.root).load(old, listOf(source), ::decode) { png })
        assertEquals(png.size.toLong(), folder.root.listFiles()!!.single().length())
        assertArrayEquals(png, CoverFiles(folder.root).load(old, listOf(source), ::decode) { png })
        assertEquals(1, requests)
        assertNotNull(CoverFiles(folder.root).load(new, listOf(source), ::decode) { png })
        assertEquals(2, requests)
    }

    @Test fun connectionErrorsRetryAndAlternateArtworkNeverReplacesTheOriginalOnDisk() = runBlocking {
        val files = CoverFiles(folder.root)
        val key = versionedCoverKey("audio:72", "revision")
        var attempts = 0
        val temporarilyOffline = {
            attempts++
            throw IOException("offline")
        }
        val fallback = byteArrayOf(42)
        var primaryHits = 0
        assertArrayEquals(fallback, files.load(key, listOf(temporarilyOffline, { fallback.inputStream() }),
            { it.readBytes() }, onPrimary = { primaryHits++ }) { it })
        assertEquals(0, primaryHits)
        assertEquals(2, attempts)
        assertArrayEquals(fallback, files.load(key, listOf(temporarilyOffline, { null }), { it.readBytes() }) { it })
        assertEquals(2, attempts)
        folder.root.listFiles()!!.single { it.name.endsWith("-alt.cover") }.setLastModified(System.currentTimeMillis() - 301000L)
        assertArrayEquals(png, files.load(key, listOf({ png.inputStream() }, { null }), { it.readBytes() }) { it })
        assertArrayEquals(png, CoverFiles(folder.root).load(key, listOf({ png.inputStream() }), { it.readBytes() }) { it })
    }
}
