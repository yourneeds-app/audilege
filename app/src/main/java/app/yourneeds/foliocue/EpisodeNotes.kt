package app.yourneeds.foliocue

import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONException
import org.json.JSONObject

/** Missing metadata on an old server is different from explicitly clearing the text. */
internal data class EpisodeNotes(val description: String, val summary: String = "") {
    fun json(): JSONObject = JSONObject().put("description", description).put("podcastSummary", summary)

    companion object {
        fun decode(metadata: JSONObject?): EpisodeNotes? {
            val text = metadata?.opt("description") as? String ?: return null
            val summary = metadata.opt("podcastSummary") as? String
            return EpisodeNotes(text.take(65_536).trim(), summary.orEmpty().trim().takeIf { it.length <= 2000 }.orEmpty())
        }
    }
}

internal fun JSONObject.episodeNotes(): EpisodeNotes? =
    if (optString("category") == "podcast") EpisodeNotes.decode(optJSONObject("metadata") ?: this) else null

private fun CatalogEntry.episodeFilename(): String? {
    val edition = editionFileId ?: return null
    return keyOf(url.toString() + "#" + edition) + ".epub"
}

/** Network outages can leave a usable local publication or just a shelf description. */
internal fun cachedEpisodeFile(folder: File, entry: CatalogEntry, failure: Exception): File? {
    if (failure !is IOException && !(failure is OrbitHttp && failure.status in 500..599)) return null
    if (entry.category != "podcast") return null
    val file = File(folder, entry.episodeFilename() ?: return null)
    val notes = entry.episodeNotes
    return file.takeIf { it.isFile || notes != null && (notes.description.isNotBlank() || notes.summary.isNotBlank()) }
}

/** A feed can drop an episode long before its download is removed. Keep notes with that edition. */
internal object EpisodeNoteCache {
    fun file(book: File) = File(book.parentFile, book.name + ".notes.json")

    fun read(book: File, identity: String): EpisodeNotes? {
        val notes = file(book)
        if (!book.isFile || notes.length() !in 1L..512_000L) return null
        return try {
            val record = JSONObject(notes.readText())
            if (record.optString("identity") == identity) EpisodeNotes.decode(record) else null
        } catch (_: IOException) { null } catch (_: JSONException) { null }
    }

    @Synchronized
    fun save(book: File, identity: String, notes: EpisodeNotes?) {
        if (notes == null || !book.isFile || read(book, identity) == notes) return
        try {
            val partial = File.createTempFile("episode-", ".part", book.parentFile)
            try {
                partial.writeText(notes.json().put("identity", identity).toString())
                Files.move(partial.toPath(), file(book).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } finally { partial.delete() }
        } catch (_: IOException) {
            // A full cache must not invalidate a working download. Retry on the next catalog refresh.
        }
    }

    fun refreshDownloads(folder: File, identity: String, entries: List<CatalogEntry>) {
        val local = folder.list()?.toSet().orEmpty()
        if (local.none { it.endsWith(".epub") }) return
        for (entry in entries) {
            val notes = entry.episodeNotes ?: continue
            val filename = entry.episodeFilename() ?: continue
            if (filename in local) save(File(folder, filename), identity, notes)
        }
    }
}

private val webLink = Regex("""(?i)\bhttps?://[^\s<>"']+""")
private val timecode = Regex("""(?m)^\h*(?:[-•]\h*)?\[?((?:\d{1,2}:[0-5]\d|\d{1,3}):[0-5]\d)]?(?=\s|$|[-–—])""")

internal fun episodeLinks(text: String): Sequence<Pair<Int, String>> =
    webLink.findAll(text).mapNotNull { match ->
        val url = match.value.trimEnd('.', ',', ';', '!', '?', ':', ']', '»', '”')
            .let { if (it.endsWith(")") && '(' !in it) it.dropLast(1) else it }
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri?.host != null && uri.userInfo == null) match.range.first to url else null
    }.take(100)

/** Only chapter-style timestamps at the start of a line, never times in prose or in a URL. */
internal fun episodeTimecodes(text: String): Sequence<Pair<IntRange, Int>> =
    timecode.findAll(text).take(100).map { match ->
        val stamp = requireNotNull(match.groups[1])
        val seconds = stamp.value.split(':').fold(0) { n, part -> 60 * n + part.toInt() }
        stamp.range to seconds * 1000
    }
