package app.yourneeds.foliocue

import java.io.File
import java.io.InputStream
import org.json.JSONObject

internal data class PodcastCover(val subscriptionId: Long, val revision: String?) {
    fun key(catalog: OrbitCatalog) = versionedCoverKey("podcast:${catalog.artworkIdentity}:$subscriptionId", revision.orEmpty())

    fun saveTo(data: JSONObject) {
        data.put("podcast", JSONObject().put("subscriptionId", subscriptionId))
            .put("cover", revision != null).put("coverRevision", revision ?: JSONObject.NULL)
    }
}

internal fun JSONObject.podcastCover(): PodcastCover? {
    val id = optJSONObject("podcast")?.optLong("subscriptionId")?.takeIf { it > 0 } ?: return null
    val revision = (opt("coverRevision") as? String)?.takeIf { it.isNotBlank() && optBoolean("cover") }
    return PodcastCover(id, revision)
}

internal fun listeningCoverKey(file: File, book: Publication, online: OnlineBook?): String {
    if (online != null) {
        online.detail.podcastCover?.let { return it.key(online.catalog) }
        if (online.detail.coverRevision.isNotBlank()) return online.catalog.listeningKey(online.detail.id, online.detail.coverRevision)
    }
    return versionedCoverKey("listen:${file.absolutePath}:${online?.detail?.id}:${online?.detail?.fileId}:${book.audioStream != null}",
        if (file.isFile) "${file.length()}-${file.lastModified()}" else "")
}

internal fun listeningCoverSources(book: Publication, online: OnlineBook?): List<() -> InputStream?> = buildList {
    online?.detail?.podcastCover?.let { art ->
        add { online.catalog.podcastCover(art) }
        return@buildList
    }
    val serverCover: (() -> InputStream)? = online?.takeUnless { it.detail.hasAudiobookCover == false }?.let {
        { it.catalog.audiobookCover(it.detail.id) }
    }
    if (serverCover != null) add(serverCover)
    book.audiobookCover?.let { path -> add { book.open(path) } }
    if (book.audioStream == null) book.cover?.let { path -> add { book.open(path) } }
    online?.let { add { it.catalog.cover(it.detail.id) } }
    if (book.audioStream != null) book.cover?.let { path -> add { book.open(path) } }
}
