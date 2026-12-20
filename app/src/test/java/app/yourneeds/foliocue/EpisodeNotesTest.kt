package app.yourneeds.foliocue

import java.net.ServerSocket
import java.io.File
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpisodeNotesTest {
    @get:Rule val folder = TemporaryFolder()
    private val notes = EpisodeNotes("Fiktive Testfolge\n\n00:00 Intro\n03:22 Themen", "Kurzer Überblick")
    private val episode = CatalogEntry("Fiktive Folge", URI("https://example.invalid/books/1"), true,
        editionFileId = 12L, category = "podcast", episodeNotes = notes)
    private fun download(entry: CatalogEntry): File =
        folder.newFile(keyOf(entry.url.toString() + "#" + entry.editionFileId) + ".epub").apply {
            writeText("Existing, fictional offline audio")
        }

    @Test fun listAndDetailsUseTheSameNotesWithoutRequestingAudioOrProgress() {
        val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
        val calls = CopyOnWriteArrayList<String>()
        val item = JSONObject("""{"id":1, "category":"podcast", "title":"Fiktive Folge",
            "files":[{"format":"epub","id":12,"role":"primary"}]}""").put("metadata", notes.json())
        val worker = kotlin.concurrent.thread(isDaemon = true) {
            repeat(2) {
                server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                    val request = input.readLine().split(' ')
                    val route = request[1].substringAfterLast('/')
                    calls.add(request.first() + " " + route)
                    val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }
                    val length = headers.toList().firstOrNull { it.startsWith("Content-Length:", true) }
                        ?.substringAfter(':')?.trim()?.toInt() ?: 0
                    repeat(length) { input.read() }
                    val bytes = (if (route == "query") JSONObject().put("items", listOf(item)) else item)
                        .toString().toByteArray()
                    socket.getOutputStream().apply {
                        write(("HTTP/1.1 200 OK\r\nContent-Length: " + bytes.size + "\r\nConnection: close\r\n\r\n").toByteArray())
                        write(bytes)
                        flush()
                    }
                }
            }
        }
        try {
            val profile = Profile(label = "Fixture", server = "http://127.0.0.1:" + server.localPort,
                user = "test", localHttp = true, accountLogin = true)
            val client = OrbitCatalog(profile, """{"accessToken":"fictional"}""")
            val entry = client.page(profile.catalog).entries.single()
            assertEquals(notes, entry.episodeNotes)
            assertEquals(notes, client.details(entry.url).episodeNotes)
            assertEquals(listOf("POST query", "GET 1"), calls)
        } finally { server.close(); worker.join(1000) }
    }

    @Test fun olderServersAndNonPodcastEditionsKeepTheirNormalFallback() {
        val book = JSONObject().put("category","podcast")
        val metadata = JSONObject()
        book.put("metadata", metadata)
        assertNull(book.episodeNotes())
        metadata.put("description", JSONObject.NULL)
        assertNull(book.episodeNotes())
        metadata.put("description", "A podcast\n\nOne more paragraph")
        assertEquals(EpisodeNotes("A podcast\n\nOne more paragraph"), book.episodeNotes())
        metadata.put("podcastSummary", JSONObject.NULL)
        assertEquals("", book.episodeNotes()?.summary)
        metadata.put("description", "")
        assertEquals(EpisodeNotes(""), book.episodeNotes())
        book.put("category", "audio")
        assertNull(book.episodeNotes())
    }

    @Test fun existingDownloadRefreshesWithoutTouchingTheAudioOrUnrelatedEditions() {
        val file = download(episode)
        val original = file.readBytes()
        val timestamp = file.lastModified()
        val another = episode.copy(editionFileId = 15L)
        EpisodeNoteCache.refreshDownloads(folder.root, "a", listOf(another))
        assertEquals(listOf(file), folder.root.listFiles()!!.toList())
        EpisodeNoteCache.refreshDownloads(folder.root, "a", listOf(episode))
        assertEquals(notes, EpisodeNoteCache.read(file, "a"))
        val revised = notes.copy(description = "New description")
        EpisodeNoteCache.refreshDownloads(folder.root, "a", listOf(episode.copy(episodeNotes = revised)))
        assertEquals(revised, EpisodeNoteCache.read(file, "a"))
        assertEquals(timestamp, file.lastModified())
        assertArrayEquals(original, file.readBytes())
        assertEquals(setOf(file, EpisodeNoteCache.file(file)), folder.root.listFiles()!!.toSet())
    }

    @Test fun cachedNotesSurviveOmittedFieldsAndExpiredFeedItemsButRespectExplicitRemoval() {
        val file = download(episode)
        EpisodeNoteCache.save(file, "a", notes)
        val sidecar = EpisodeNoteCache.file(file)
        assertTrue(sidecar.setLastModified(1_000_000_000_000L))
        val modified = sidecar.lastModified()
        EpisodeNoteCache.refreshDownloads(folder.root, "a", listOf(episode))
        EpisodeNoteCache.refreshDownloads(folder.root, "a", listOf(episode.copy(episodeNotes = null)))
        EpisodeNoteCache.refreshDownloads(folder.root, "a", emptyList())
        assertEquals(modified, sidecar.lastModified())
        assertEquals(notes, EpisodeNoteCache.read(file, "a"))
        assertNull(EpisodeNoteCache.read(file, "other-account"))
        EpisodeNoteCache.save(file, "a", EpisodeNotes(""))
        assertEquals(EpisodeNotes(""), EpisodeNoteCache.read(file, "a"))
    }

    @Test fun brokenCacheIsIgnoredAndRepairsItselfOnRefresh() {
        val file = download(episode)
        val sidecar = EpisodeNoteCache.file(file)
        sidecar.writeText("{wrong")
        assertNull(EpisodeNoteCache.read(file, "a"))
        EpisodeNoteCache.refreshDownloads(folder.root, "a", listOf(episode))
        assertEquals(notes, EpisodeNoteCache.read(file, "a"))
        assertTrue(file.delete())
        assertNull(EpisodeNoteCache.read(file, "a"))
    }

    @Test fun connectionErrorsKeepSavedTextAccessibleButDoNotBypassAccountErrors() {
        val offline = java.net.UnknownHostException("example.invalid")
        val noNotes = episode.copy(episodeNotes = null)
        assertNull(cachedEpisodeFile(folder.root, noNotes, offline))
        val cached = requireNotNull(cachedEpisodeFile(folder.root, episode, offline))
        assertFalse(cached.exists())
        assertEquals(cached, download(episode))
        assertEquals(cached, cachedEpisodeFile(folder.root, noNotes, OrbitHttp(503)))
        assertNull(cachedEpisodeFile(folder.root, episode, CatalogAccessException(0)))
        assertNull(cachedEpisodeFile(folder.root, episode, OrbitHttp(404)))
        assertNull(cachedEpisodeFile(folder.root, episode, kotlinx.coroutines.CancellationException()))
        assertNull(cachedEpisodeFile(folder.root, episode.copy(category = "ebook"), offline))
    }

    @Test fun notesAndLineBreaksSurviveColdStartOfTheCorrectAccountOnly() {
        val page = CatalogPage(listOf(episode), null, CatalogFeatures(false, true, true))
        ShelfSnapshot(folder.root, "a").saveCatalog(page)
        assertEquals(page, ShelfSnapshot(folder.root, "a").restoreCatalog())
        assertNull(ShelfSnapshot(folder.root, "b").restoreCatalog())
    }

    @Test fun chapterLinksAcceptOnlyWellFormedLineTimestamps() {
        val text = "00:00 Start\n - [1:02:03] Kapitel\n• 119:40 – Ende\num 10:00 Uhr\n01:78 invalid\n1:60:00 no"
        val times = episodeTimecodes(text).toList()
        assertEquals(listOf("00:00", "1:02:03", "119:40"), times.map { text.substring(it.first) })
        assertEquals(listOf(0, 3_723_000, 7_180_000), times.map { it.second })
    }

    @Test fun linksAreOnlyHttpOrHttpsWithoutEmbeddedCredentials() {
        val text = "Shownotes (https://example.org/a), http://other.example/b?q=123.\n" +
            "file:///private javascript:alert(1) intent://launch https://user@example.com/bad https:///"
        val links = episodeLinks(text).toList()
        assertEquals(listOf("https://example.org/a", "http://other.example/b?q=123"), links.map { it.second })
        links.forEach { (start, url) -> assertEquals(url, text.substring(start, start + url.length)) }
    }
}
