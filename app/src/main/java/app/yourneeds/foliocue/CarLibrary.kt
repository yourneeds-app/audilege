package app.yourneeds.foliocue

import android.content.Context
import android.media.MediaDescription
import android.media.browse.MediaBrowser.MediaItem
import android.net.Uri
import java.io.File

/** Resolves Auto items through the very same profile, publication and resume state as the phone. */
internal class CarLibrary(private val context: Context) {
    private val reader = context.getSharedPreferences("reader", Context.MODE_PRIVATE)
    private val display = context.getSharedPreferences("display", Context.MODE_PRIVATE)
    private val store = Profiles(context)
    private val profile = store.list().firstOrNull { it.id == display.getString("profile", null) }
    val profileId = profile?.id ?: "local"
    private val folder = File(context.filesDir, "books/$profileId")
    private val catalog by lazy {
        profile?.takeIf { it.accountLogin }?.let { p ->
            OrbitCatalog(p, store.credential(p), readSession = { store.credential(p) }) { store.renew(p,it) }
        }
    }

    fun children(parent: String): List<MediaItem> {
        if (parent == "root") return listOf(
            item("resume", context.getString(R.string.car_resume), folder = true),
            item("downloads", context.getString(R.string.car_downloads), folder = true),
            item("queue", context.getString(R.string.car_queue), folder = true))
        if (parent == "queue") return catalog?.queue().orEmpty().map { item(id("server",it.id.toString()),it.title) }
        if (parent !in setOf("downloads","resume")) return emptyList()
        val local = folder.listFiles().orEmpty().asSequence().filter { it.isFile && it.extension == "epub" }
            .filter { parent == "downloads" || started(it) }
            .sortedByDescending { reader.getLong("${keyOf(it.absolutePath)}.shelfProgressAt",0L) }
            .mapNotNull { file ->
                runCatching {
                    val publication = Publication(file)
                    if (publication.spine.none { it.overlay.isNotBlank() }) return@runCatching null
                    file to item(id("file",file.name),publication.title,publication.author)
                }.getOrNull()
            }.toList()
        if (parent == "downloads") return local.map { it.second }
        val downloaded = local.mapNotNull { reader.getString("edition.${keyOf(it.first.absolutePath)}",null) }.toSet()
        val remote = runCatching { catalog?.continueReading().orEmpty() }.getOrDefault(emptyList()).mapNotNull { entry ->
            val book = entry.url.path.substringAfterLast('/').toLongOrNull() ?: return@mapNotNull null
            if (entry.category == "ebook" || "$book:${entry.editionFileId}" in downloaded) return@mapNotNull null
            item(id("server",book.toString(),entry.editionFileId),entry.title, entry.author)
        }
        return local.map { it.second } + remote
    }

    private fun started(file: File): Boolean {
        val key = keyOf(file.absolutePath)
        val percent = reader.getFloat("$key.shelfPercent", 0f)
        return percent > 0 && percent < 100 && !reader.getBoolean("$key.markedFinished",false)
    }

    fun search(query: String): String? {
        val term = query.trim().take(200)
        if (term.isEmpty()) return children("resume").firstOrNull()?.mediaId ?: children("queue").firstOrNull()?.mediaId
        val local = children("downloads")
        local.firstOrNull { it.description.title.toString().equals(term,true) }?.let { return it.mediaId }
        var partial = local.firstOrNull { it.description.title.toString().contains(term,true) }?.mediaId
        val api = catalog ?: return partial
        var page = profile?.catalog
        while (page != null) {
            val result = runCatching { api.page(requireNotNull(page)) }.getOrNull() ?: break
            for (entry in result.entries) {
                if (entry.category !in setOf("audilege","audio","podcast")) continue
                val number = entry.url.path.substringAfterLast('/').toLongOrNull() ?: continue
                if (entry.title.equals(term,true)) return id("server",number.toString(),entry.editionFileId)
                if (partial == null && (entry.title.contains(term,true) || entry.author.equals(term,true)))
                    partial = id("server",number.toString(),entry.editionFileId)
            }
            page = result.next
        }
        return partial
    }

    private fun id(kind: String, key: String, edition: Long? = null): String =
        Uri.Builder().scheme("audilege").authority("car").appendPath(profileId).appendPath(kind).appendPath(key)
            .apply { edition?.let { appendQueryParameter("edition",it.toString()) } }.build().toString()

    fun open(value: String): OpenBook? {
        val uri = Uri.parse(value)
        val parts = uri.pathSegments
        if (uri.scheme != "audilege" || uri.authority != "car" || parts.size != 3 || parts[0] != profileId) return null
        if (parts[1] == "file") {
            val file = File(folder, parts[2])
            if (file.name != parts[2] || file.extension != "epub" || file.canonicalFile.parentFile != folder.canonicalFile || !file.isFile) return null
            val online = OfflineBooks.online(reader,file,catalog)
            return OpenBook(file,Publication(file),Mode.Listen,online,runCatching { online?.progress() }.getOrNull())
        }
        if (parts[1] != "server") return null
        val book = parts[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val api = catalog ?: return null
        val entry = api.companionEntry(book) ?: return null
        val detail = api.details(book, uri.getQueryParameter("edition")?.toLongOrNull())
        val file = File(folder,keyOf("${entry.url}#${detail.fileId}") + ".epub")
        val pub = if (file.isFile) Publication(file,entry.title) else api.publication(detail,entry.title,file)
        val online = OnlineBook(api,detail)
        OfflineBooks.associate(reader,file,detail)
        OfflineBooks.rememberPodcast(reader,file,entry)
        EpisodeNoteCache.save(file, api.statisticsIdentity, detail.episodeNotes ?: entry.episodeNotes)
        val streams = context.getSharedPreferences("reading-shelf.$profileId.${api.statisticsIdentity}",Context.MODE_PRIVATE)
        rememberStream(streams,file,online,entry.title,entry.author,pub.spine.size,entry.primaryFileId)
        return OpenBook(file,pub,Mode.Listen,online,online.progress())
    }

    private fun item(id: String, title: String, subtitle: String = "", folder: Boolean = false): MediaItem {
        val description = MediaDescription.Builder().setMediaId(id).setTitle(title).setSubtitle(subtitle).build()
        return MediaItem(description, if (folder) MediaItem.FLAG_BROWSABLE else MediaItem.FLAG_PLAYABLE)
    }
}
