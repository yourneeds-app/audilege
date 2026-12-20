package app.yourneeds.foliocue

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** The launcher activity may be destroyed while the playback service keeps this process alive. */
internal class ShelfSnapshot(private val folder: File, private val identity: String) {
    @Volatile var catalog: CatalogPage? = null
        private set
    @Volatile var recent: List<CatalogEntry>? = null
        private set
    var downloads: List<OpenBook> = emptyList()
    private var lastFetch: Long? = null
    private var discarded = false
    @Synchronized fun recentlyFetched() = lastFetch?.let { System.nanoTime() - it < 60_000_000_000L } == true

    @Synchronized fun restoreCatalog(): CatalogPage? = catalog ?: read("catalog")?.let { record ->
        runCatching {
            val flags = record.getJSONObject("features")
            CatalogPage(entries(record), null, CatalogFeatures(flags.getBoolean("queue"),
                flags.getBoolean("bookmarks"), flags.getBoolean("annotations")))
        }.getOrNull()
    }?.also { catalog = it }

    @Synchronized fun saveCatalog(page: CatalogPage) {
        require(page.next == null)
        if (discarded) return
        lastFetch = System.nanoTime()
        if (catalog == page) return
        catalog = page
        val flags = requireNotNull(page.features)
        write("catalog", record(page.entries).put("features", JSONObject().put("queue", flags.queue)
            .put("bookmarks", flags.bookmarks).put("annotations", flags.annotations)))
    }

    @Synchronized fun restoreRecent(): List<CatalogEntry>? = recent ?: read("recent")?.let {
        runCatching { entries(it) }.getOrNull()
    }?.also { recent = it }

    @Synchronized fun saveRecent(rows: List<CatalogEntry>) {
        if (discarded || recent == rows) return
        recent = rows
        write("recent", record(rows))
    }

    private fun file(kind: String) = File(folder, ".shelf-v1-$identity-$kind.json")
    private fun read(kind: String) = runCatching { JSONObject(file(kind).readText()) }.getOrNull()

    private fun write(kind: String, data: JSONObject) {
        // A full cache directory must not prevent use of the freshly loaded library.
        try {
            folder.mkdirs()
            val target = file(kind)
            val temp = File.createTempFile(".shelf-", ".tmp", folder)
            try {
                temp.writeText(data.toString())
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally { temp.delete() }
        } catch (_: java.io.IOException) { }
    }

    // Store display metadata only. URLs on these account shelves identify books, never audio streams.
    private fun record(rows: List<CatalogEntry>) = JSONObject().put("books", JSONArray(rows.map { row ->
        JSONObject().put("url", row.url.toString()).put("title", row.title).put("author", row.author)
            .put("edition", row.editionFileId).put("primary", row.primaryFileId).put("percent", row.readingPercent)
            .put("category", row.category).put("added", row.added).put("showKey", row.showKey).put("show", row.showTitle)
            .put("narrator", row.narrator).put("played", row.played).put("series", row.series).put("volume", row.volume)
            .put("companion", row.companionId).put("mode", row.resumeMode?.name).put("chapter", row.resumeChapter).put("remaining",row.remainingSeconds)
            .put("updated", row.updated).put("coverRevision", row.coverRevision).put("guide", row.hasPodcastGuide)
            .put("subscription", row.podcastCover?.subscriptionId).put("artRevision", row.podcastCover?.revision)
            .put("notes", row.episodeNotes?.json())
    }))

    private fun entries(record: JSONObject): List<CatalogEntry> {
        val books = record.getJSONArray("books")
        return List(books.length()) { i ->
            val b = books.getJSONObject(i)
            fun number(field: String) = if (b.has(field)) b.getLong(field) else null
            CatalogEntry(b.getString("title"), URI(b.getString("url")), true, b.optString("author"),
                editionFileId = number("edition"), primaryFileId = number("primary"),
                readingPercent = if (b.has("percent")) b.getDouble("percent") else null,
                category = b.optString("category"), added = number("added"), showKey = b.optString("showKey"),
                showTitle = b.optString("show"), narrator = b.optString("narrator"), played = b.optBoolean("played"),
                series = b.optString("series"), volume = b.optString("volume"), companionId = number("companion"),
                resumeMode = Mode.entries.find { it.name == b.optString("mode") }, resumeChapter = number("chapter")?.toInt(), remainingSeconds = number("remaining"),
                updated = number("updated"), coverRevision = b.optString("coverRevision"),
                podcastCover = number("subscription")?.let { PodcastCover(it, b.opt("artRevision") as? String) },
                hasPodcastGuide = b.optBoolean("guide"), episodeNotes = EpisodeNotes.decode(b.optJSONObject("notes")))
        }
    }

    companion object {
        private var current: ShelfSnapshot? = null
        fun forProfile(folder: File, identity: String): ShelfSnapshot =
            current?.takeIf { it.folder == folder && it.identity == identity }
                ?: ShelfSnapshot(folder, identity).also { current = it }
        fun forget(folder: File) {
            current?.takeIf { it.folder == folder }?.let {
                synchronized(it) { it.discarded = true }
                current = null
            }
        }
    }
}

internal suspend fun completeAccountShelf(root: URI, fetch: (URI) -> CatalogPage): CatalogPage {
    return try { fetchShelf(root, fetch) } catch (_: ShelfExpired) { fetchShelf(root, fetch) }
}

private suspend fun fetchShelf(root: URI, fetch: (URI) -> CatalogPage): CatalogPage {
    var url = root
    val visited = mutableSetOf<URI>()
    val books = linkedMapOf<URI, CatalogEntry>()
    var features: CatalogFeatures? = null
    while (true) {
        currentCoroutineContext().ensureActive()
        check(visited.add(url))
        val page = fetch(url)
        if (features == null) features = page.features
        page.entries.forEach { books.putIfAbsent(it.url, it) }
        url = page.next ?: return CatalogPage(books.values.toList(), null, features)
    }
}
