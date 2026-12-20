package app.yourneeds.foliocue

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    internal val appVolume by lazy { AppVolumeControl(AndroidVolumeBackend(this)) }
    private var releaseVolumeKeys: (() -> Unit)? = null
    override fun onResume() { super.onResume(); appVolume.resume() }
    override fun onPause() { appVolume.pause(); super.onPause() }
    override fun onDestroy() { releaseVolumeKeys?.invoke(); releaseVolumeKeys = null; super.onDestroy() }
    private var playerRequest by mutableIntStateOf(0)
    override fun attachBaseContext(newBase: Context) {
        val language = newBase.getSharedPreferences("display", MODE_PRIVATE).getString("language", "").orEmpty()
        val config = Configuration(newBase.resources.configuration)
        if (language.isNotEmpty()) config.setLocale(Locale.forLanguageTag(language))
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        releaseVolumeKeys = installVolumeKeys(window, appVolume)
        enableEdgeToEdge()
        if (savedInstanceState == null) handlePlaybackIntent(intent)
        setContent {
            // Rotation is handled in place. Measure the live window even with a per-app locale.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                CompositionLocalProvider(LocalShortWindow provides (maxHeight < 420.dp)) {
                    FolioCue(this@MainActivity, playerRequest)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePlaybackIntent(intent)
    }

    private fun handlePlaybackIntent(intent: Intent) {
        when (intent.action) {
            PlaybackService.OPEN_PLAYER -> playerRequest++
            android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH -> {
                val command = Intent(this,PlaybackService::class.java).setAction(intent.action)
                    .putExtra(android.app.SearchManager.QUERY,intent.getStringExtra(android.app.SearchManager.QUERY).orEmpty().take(200))
                startForegroundService(command)
            }
        }
    }
}

internal fun keyOf(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

internal data class OpenBook(
    val file: File, val publication: Publication, val mode: Mode? = null, val online: OnlineBook? = null,
    val serverProgress: org.json.JSONObject? = null, val resumeSession: Boolean = false,
    val measurement: ReaderMeasurement? = null, val startTarget: ReaderTarget? = null, val pauseOnOpen: Boolean = false,
)
internal data class BookDetail(
    val entry: CatalogEntry, val onlineBook: OnlineBook?, val localFile: File, val publication: Publication?,
    val companion: CatalogEntry? = null,
    val preferLocal: Boolean = false, val coverKey: String = localFile.absolutePath, val coverLoader: (() -> InputStream?)? = null,
    val shelfMode: Mode? = null,
    val notesOnly: Boolean = false,
)
private data class TitleRequest(val entry: CatalogEntry, val resume: Mode?, val shelf: Mode?)
private data class ShelfReturn(val tab: ShelfTab, val category: String, val status: ShelfStatus, val query: String,
    val author: String, val series: String, val narrator: String, val seriesOrder: Int)
private data class CatalogScreen(val title: String, val url: URI, val page: CatalogPage)

@Composable
private fun FolioCue(activity: MainActivity, playerRequest: Int) {
    val context = LocalContext.current
    val store = remember { Profiles(context) }
    val scope = rememberCoroutineScope()
    val installed = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    val display = remember { context.getSharedPreferences("display", Context.MODE_PRIVATE) }
    val readerPrefs = remember { context.getSharedPreferences("reader", Context.MODE_PRIVATE) }
    val updates = remember { AppUpdates(store, installed, scope, readerPrefs) }
    LaunchedEffect(updates) { updates.check(automatic = true) }
    var accent by remember { mutableStateOf(Accent.entries.getOrElse(readerPrefs.getInt("accent", 0)) { Accent.Teal }) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var statistics by rememberSaveable { mutableStateOf(false) }
    var details by remember { mutableStateOf<BookDetail?>(null) }
    var storageRevision by remember { mutableIntStateOf(0) }
    val covers = remember { CoverStore.shared(context) }
    var profiles by remember { mutableStateOf(store.list()) }
    var selected by remember { mutableStateOf(profiles.firstOrNull { it.id == display.getString("profile", null) }) }
    var tab by rememberSaveable { mutableStateOf(ShelfTab.Home) }
    var shelfSort by rememberSaveable { mutableStateOf(display.getInt("shelf.order", 0)) }
    var category by rememberSaveable { mutableStateOf("") }
    var facetAuthor by rememberSaveable { mutableStateOf("") }
    var queueList by rememberSaveable { mutableStateOf(display.getBoolean("queue.list", true)) }
    var queueOpen by rememberSaveable { mutableStateOf(false) }
    var queueItems by remember { mutableStateOf<List<QueueTitle>>(emptyList()) }
    var queueError by remember { mutableStateOf(false) }
    var facetNarrator by rememberSaveable { mutableStateOf("") }
    var shelfStatus by rememberSaveable { mutableStateOf(ShelfStatus.All) }
    var facetSeries by rememberSaveable { mutableStateOf("") }
    var libraryCategory by rememberSaveable { mutableStateOf("") }
    var podcastShow by rememberSaveable { mutableStateOf("") }
    var podcastOrder by rememberSaveable { mutableStateOf(display.getInt("podcast.order", 0).coerceIn(0, 4)) }
    var query by rememberSaveable { mutableStateOf("") }
    var list by rememberSaveable { mutableStateOf(display.getBoolean("shelf.list", false)) }
    var form by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Profile?>(null) }
    val folder = remember(selected) { File(context.filesDir, "books/${selected?.id ?: "local"}") }
    val snapshot = remember(selected, folder) {
        ShelfSnapshot.forProfile(folder, keyOf("${selected?.server}\n${selected?.user}\n${selected?.accountLogin}"))
    }
    val positions = remember(selected) { ShelfPositions() }
    var parentShelf by remember(selected) { mutableStateOf<ShelfReturn?>(null) }
    var seriesOrder by rememberSaveable { mutableIntStateOf(5) }
    var failedTitle by remember(selected) { mutableStateOf<TitleRequest?>(null) }
    var history by remember(selected) { mutableStateOf(selected?.let { profile ->
        snapshot.catalog?.let { listOf(CatalogScreen(profile.label, profile.catalog, it)) }
    }.orEmpty()) }
    var opened by remember { mutableStateOf<OpenBook?>(null) }
    var busy by remember { mutableStateOf(false) }
    var catalogLoading by remember(selected) { mutableStateOf(selected != null && history.isEmpty()) }
    var manualRefresh by remember(selected) { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var library by remember(snapshot) { mutableStateOf(snapshot.downloads) }
    val podcastDownloadsRevision = watchPreference(display, setOf(PodcastDownloadJob.REVISION)) {
        display.getLong(PodcastDownloadJob.REVISION, 0L)
    }
    LaunchedEffect(selected) {
        val enabled = display.getBoolean(PodcastDownloadJob.ENABLED, false)
        PodcastDownloadJob.schedule(context, enabled, checkNow = enabled && selected?.accountLogin == true)
    }
    LaunchedEffect(folder, storageRevision, podcastDownloadsRevision) {
        library = withContext(Dispatchers.IO) {
            folder.listFiles().orEmpty().filter { it.extension == "epub" }
                .mapNotNull { file -> runCatching { OpenBook(file, Publication(file)) }.getOrNull() }
                .sortedBy { it.publication.title.lowercase() }
        }.also { snapshot.downloads = it }
    }
    LaunchedEffect(playerRequest) {
        if (playerRequest > 0) AudilegePlayback.activeBook?.takeIf { it.file.parentFile == folder }?.let { opened = it }
    }
    fun perform(failure: Int, request: TitleRequest? = null, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        failedTitle = null
        problem = null
        scope.launch {
            try { task() } catch (failure: CancellationException) {
                throw failure
            } catch (exception: Exception) {
                failedTitle = request
                problem = (exception as? CatalogAccessException)?.messageId ?: failure
            } finally { busy = false }
        }
    }
    fun from(profile: Profile): LibraryCatalog = if (profile.accountLogin) {
        OrbitCatalog(profile, store.credential(profile), readSession = { store.credential(profile) }) { store.renew(profile,it) }
    } else Catalog(profile, store.credential(profile))
    val catalog = remember(selected) { selected?.let { profile ->
        runCatching { from(profile) }.getOrNull()?.also { client ->
            if (client is OrbitCatalog) client.features = history.firstOrNull { it.url == profile.catalog }?.page?.features
        }
    } }
    val orbit = catalog as? OrbitCatalog
    fun updateQueue(action: String? = null, id: Long? = null, remove: Boolean = false, relative: Long? = null) {
        queueOpen = true
        queueError = false
        perform(R.string.stream_error) {
            try { queueItems = withContext(Dispatchers.IO) { requireNotNull(orbit).queue(action,id,remove,relative) } }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { queueError = true }
        }
    }
    LaunchedEffect(orbit, orbit?.supportsSharedQueue, tab, reload, queueOpen) {
        if (orbit?.supportsSharedQueue == true && tab == ShelfTab.Home && !queueOpen) {
            try { queueItems = withContext(Dispatchers.IO) { orbit.queue() } }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { /* Keep the last queue while offline. */ }
        }
    }
    val streams = remember(orbit, folder) { orbit?.let {
        context.getSharedPreferences("reading-shelf.${folder.name}.${it.statisticsIdentity}", Context.MODE_PRIVATE)
    } }
    SyncPendingEditions(readerPrefs, folder, orbit)
    SyncListeningStatistics(selected, catalog as? OrbitCatalog)
    val migrationPage = history.lastOrNull()?.page
    LaunchedEffect(folder, catalog, migrationPage) {
        if (catalog is OrbitCatalog && migrationPage != null) {
            val matched = withContext(Dispatchers.IO) {
                OfflineBooks.matchExisting(readerPrefs, folder, migrationPage.entries)
            }
            if (matched) storageRevision++
        }
    }
    fun coverKey(entry: CatalogEntry) = orbit?.coverKey(entry) ?: versionedCoverKey("${selected?.id}:${entry.url}", entry.coverRevision)
    fun cover(entry: CatalogEntry): InputStream? = when (catalog) {
        is OrbitCatalog -> if (entry.podcastCover != null) catalog.podcastCover(entry.podcastCover)
            else entry.url.path.substringAfterLast('/').toLongOrNull()?.let(catalog::cover)
        is Catalog -> entry.coverUrl?.let(catalog::cover)
        else -> null
    }
    fun openDetail(detail: BookDetail, mode: Mode, local: Boolean, refreshProgress: Boolean = !local, startTarget: ReaderTarget? = null, pauseOnOpen: Boolean = false) {
        val run = if (busy) null else ReaderMeasurement.begin(context, mode, detail.entry.title, if (local) "EPUB" else "Server")
        perform(R.string.book_error) {
            opened = withContext(Dispatchers.IO) {
                val known = detail.onlineBook
                val online = if (refreshProgress && known != null && known.detail.category.isBlank()) {
                    runCatching { OnlineBook(known.catalog, known.catalog.details(known.detail.id, known.detail.fileId)) }
                        .getOrDefault(known)
                } else known
                val title = online?.detail?.title?.takeIf(String::isNotBlank) ?: detail.entry.title
                val publication = if (local) Publication(detail.localFile, title) else detail.publication ?: error("Publication")
                run?.mark("publication")
                OpenBook(detail.localFile, publication, mode, online,
                    if (refreshProgress) runCatching { online?.progress() }.getOrNull() else null, measurement = run, startTarget = startTarget, pauseOnOpen = pauseOnOpen)
            }
        }
    }
    fun showDetails(entry: CatalogEntry, resumeIn: Mode? = null, shelfMode: Mode? = null) {
        val run = if (busy) null else ReaderMeasurement.begin(context, resumeIn, entry.title, if (orbit != null) "Server" else "EPUB")
        perform(R.string.stream_error, TitleRequest(entry, resumeIn, shelfMode)) {
            val detail = withContext(Dispatchers.IO) {
                try {
                    val orbit = catalog as? OrbitCatalog
                    val initial = orbit?.details(entry.url, if (resumeIn == Mode.Listen || resumeIn == Mode.Read) entry.editionFileId else null)
                    val alternate = if (resumeIn == Mode.Follow && initial?.audioOnly == true) {
                        initial.readAlongBookId?.let { orbit?.companionEntry(it) }
                    } else null
                    val source = alternate ?: entry
                    val online = orbit?.let {
                        OnlineBook(it, if (alternate == null) requireNotNull(initial) else it.details(source.url))
                    }
                    val file = File(folder, keyOf(online?.let { "${source.url}#${it.detail.fileId}" } ?: source.url.toString()) + ".epub")
                    if (online != null) {
                        OfflineBooks.associate(readerPrefs,file,online.detail)
                        OfflineBooks.rememberPodcast(readerPrefs,file,source)
                        EpisodeNoteCache.save(file, online.catalog.statisticsIdentity, online.detail.episodeNotes ?: source.episodeNotes)
                    }
                    val companion = source.companionId?.let { id ->
                        history.asSequence().flatMap { it.page.entries.asSequence() }
                            .firstOrNull { it.url.path.substringAfterLast('/').toLongOrNull()==id }
                            ?: runCatching { orbit?.companionEntry(id) }.getOrNull()
                    }
                    BookDetail(source,online,file,online?.let { it.catalog.publication(it.detail,source.title,file) }
                        ?: file.takeIf(File::isFile)?.let { Publication(it, source.title) }, companion = companion,
                        coverKey = coverKey(source), coverLoader = { cover(source) }, shelfMode = shelfMode)
                } catch (failure: Exception) {
                    if (resumeIn != null) throw failure
                    val file = cachedEpisodeFile(folder, entry, failure) ?: throw failure
                    val local = file.takeIf(File::isFile)?.let { Publication(it, entry.title) }
                    BookDetail(entry, local?.let { OfflineBooks.online(readerPrefs, file, orbit) }, file, local,
                        preferLocal = local != null, coverKey = coverKey(entry), coverLoader = { cover(entry) },
                        shelfMode = shelfMode, notesOnly = local == null)
                }
            }
            details = detail
            if (detail.publication != null) run?.mark("publication")
            if (resumeIn != null && detail.publication != null) opened = withContext(Dispatchers.IO) {
                OpenBook(detail.localFile, detail.publication, if (detail.publication.spine.none { it.overlay.isNotBlank() }) Mode.Read else resumeIn, detail.onlineBook,
                    runCatching { detail.onlineBook?.progress() }.getOrNull(), measurement = run, pauseOnOpen = true)
            }
        }
    }
    val catalogById = remember(history) { history.flatMap { it.page.entries }.filter { it.book }
        .associateBy { it.url.path.substringAfterLast('/').toLongOrNull() } }
    fun detailsForBook(book: OpenBook): BookDetail {
        val publication = book.publication
        val online = book.online ?: OfflineBooks.online(readerPrefs,book.file,orbit)
        val local = OfflineBooks.localEntry(readerPrefs,book.file,publication)
        val remote = online?.detail?.id?.let(catalogById::get)
        val entry = remote ?: online?.let { connection ->
            val info = connection.detail
            local.copy(url = connection.catalog.bookUrl(info.id), title = info.title.ifBlank { local.title },
                author = info.author.ifBlank { local.author }, category = info.category.ifBlank { local.category },
                series = info.series, narrator = info.narrator, coverRevision = info.coverRevision,
                podcastCover = info.podcastCover ?: local.podcastCover, editionFileId = info.fileId)
        } ?: local
        if (online != null && publication.audioStream != null) {
            return BookDetail(entry, online, book.file, publication, companion = entry.companionId?.let(catalogById::get),
                coverKey = coverKey(entry), coverLoader = { cover(entry) })
        }
        return BookDetail(entry,online,book.file,publication,
            companion = entry.companionId?.let(catalogById::get),
            preferLocal = true, coverKey = if (entry.podcastCover != null && orbit != null) orbit.coverKey(entry) else localCoverKey(book.file),
            coverLoader = { if (entry.podcastCover != null && orbit != null) orbit.podcastCover(entry.podcastCover)
                else publication.cover?.let(publication::open) })
    }
    fun clearFacet() {
        val prior = parentShelf
        parentShelf = null
        facetAuthor = prior?.author.orEmpty()
        facetSeries = prior?.series.orEmpty()
        facetNarrator = prior?.narrator.orEmpty()
        if (prior != null) {
            tab = prior.tab
            libraryCategory = prior.category
            shelfStatus = prior.status
            query = prior.query
            seriesOrder = prior.seriesOrder
        }
    }
    fun navigate(target: ShelfTab) {
        parentShelf = null
        failedTitle = null
        if (target == ShelfTab.Home && history.size > 1) history = history.take(1)
        podcastShow = ""
        facetAuthor = ""
        facetSeries = ""
        facetNarrator = ""
        query = ""
        details = null
        problem = null
        tab = target
    }
    fun leaveBookForShelf(target: ShelfTab) {
        opened = null
        settings = false
        statistics = false
        form = false
        queueOpen = false
        navigate(target)
    }
    val completion = AudilegePlayback.completion
    LaunchedEffect(completion) {
        if (completion != null) {
            if (opened?.file == completion.file) leaveBookForShelf(ShelfTab.Home)
            completion.queueId?.let { id -> queueItems = queueItems.filterNot { it.id == id } }
            reload++
            AudilegePlayback.consumeCompletion(completion)
        }
    }
    fun browseFacet(author: String = "", series: String = "", narrator: String = "") {
        val previous = ShelfReturn(tab, libraryCategory, shelfStatus, query, facetAuthor, facetSeries, facetNarrator, seriesOrder)
        navigate(ShelfTab.Library)
        parentShelf = previous
        seriesOrder = 5
        libraryCategory = ""
        facetAuthor = author
        facetSeries = series
        facetNarrator = narrator
        shelfStatus = ShelfStatus.All
    }
    fun openPodcasts(show: String) {
        if (tab == ShelfTab.Library) libraryCategory = "podcast" else {
            navigate(ShelfTab.Discover)
            category = "podcast"
        }
        podcastShow = show
    }
    fun select(profile: Profile?) {
        if (selected?.id != profile?.id) AudilegePlayback.stop()
        selected = profile
        libraryCategory = ""
        shelfStatus = ShelfStatus.All
        queueOpen = false
        queueItems = emptyList()
        display.edit().putString("profile",profile?.id).apply()
        navigate(ShelfTab.Home)
        reload++
    }
    LaunchedEffect(selected, reload) {
        val profile = selected ?: return@LaunchedEffect
        if (reload == 0 && history.isNotEmpty() && snapshot.recentlyFetched()) return@LaunchedEffect
        catalogLoading = true
        try {
            val client = catalog ?: from(profile)
            if (client is OrbitCatalog && history.isEmpty()) {
                withContext(Dispatchers.IO) { snapshot.restoreCatalog() }?.let {
                    history = listOf(CatalogScreen(profile.label, profile.catalog, it))
                    client.features = it.features
                }
            }
            val page = withContext(Dispatchers.IO) {
                if (client is OrbitCatalog) {
                    completeAccountShelf(profile.catalog, client::page).also {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        snapshot.saveCatalog(it)
                        EpisodeNoteCache.refreshDownloads(folder, client.statisticsIdentity, it.entries)
                    }
                } else client.page(profile.catalog)
            }
            history = listOf(CatalogScreen(profile.label,profile.catalog,page))
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            problem = (exception as? CatalogAccessException)?.messageId ?: R.string.catalog_error
        } finally { catalogLoading = false; manualRefresh = false }
    }
    val importBook = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) perform(R.string.book_error) {
            val book = withContext(Dispatchers.IO) {
                val file = File(folder,keyOf(uri.toString())+".epub")
                context.contentResolver.openInputStream(uri)?.use { savePublication(it,file) } ?: error("EPUB")
                OpenBook(file,Publication(file))
            }
            details = detailsForBook(book)
            opened = book
            storageRevision++
        }
    }
    fun startImport() = importBook.launch(arrayOf("application/epub+zip","application/octet-stream"))
    fun profileForm(profile: Profile?) {
        editing = profile
        form = true
        problem = null
    }
    BackHandler(enabled = !form && !busy && opened == null && (queueOpen || statistics || settings || details != null || tab != ShelfTab.Home || history.size > 1)) {
        when {
            queueOpen -> queueOpen = false
            statistics -> statistics = false
            settings -> settings = false
            details != null -> { details = null; problem = null }
            query.isNotEmpty() -> query = ""
            podcastShow.isNotEmpty() -> podcastShow = ""
            facetAuthor.isNotBlank() || facetSeries.isNotBlank() || facetNarrator.isNotBlank() -> clearFacet()
            history.size > 1 && tab != ShelfTab.Downloads && tab != ShelfTab.Profile -> history = history.dropLast(1)
            else -> navigate(ShelfTab.Home)
        }
    }

    MaterialTheme(colorScheme = appAppearanceColors(accent), typography = AudilegeLayout.typography, shapes = AudilegeLayout.shapes) {
        // Dispose the finished reader in this frame, before the navigation effect clears opened.
        val book = opened?.takeUnless { it.file == completion?.file }
        if (book == null) AppVolumeFeedback()
        if (book == null) SystemBarAppearance(activity)
        if (book != null) {
            LaunchedEffect(book.file, folder) {
                val detail = details?.takeIf { it.localFile == book.file }
                val bookKey = keyOf(book.file.absolutePath)
                readerPrefs.edit().apply {
                    putLong("$bookKey.shelfOpenedAt", System.currentTimeMillis())
                    book.mode?.let { putInt("$bookKey.mode", it.ordinal) }
                }.apply()
                if (streams != null && book.online != null) rememberStream(streams, book.file, book.online,
                    book.publication.title, book.publication.author, book.publication.spine.size, detail?.entry?.primaryFileId)
                val edit = display.edit().putString("last.${folder.name}",book.file.name)
                    .putString("last.title.${folder.name}",book.publication.title)
                    .putString("last.author.${folder.name}",book.publication.author)
                    .putInt("last.sections.${folder.name}",book.publication.spine.size)
                if (detail?.onlineBook != null && !detail.preferLocal) edit.putString("last.online.${folder.name}",detail.entry.url.toString())
                else if (book.online == null || detail?.preferLocal == true) edit.remove("last.online.${folder.name}")
                edit.apply()
            }
            val audio = book.online?.detail
            val aligned = audio?.readAlongBookId ?: audio?.id?.takeIf {
                audio.category == "audilege" && audio.primaryFileId != audio.fileId && book.publication.audioOnly
            }
            val openReadAlong: (() -> Unit)? = aligned?.let { id ->
                val target = requireNotNull(book.online).catalog
                val switchEdition: () -> Unit = { scope.launch {
                    try {
                        val entry = withContext(Dispatchers.IO) { target.companionEntry(id) }
                        if (entry != null) showDetails(entry, Mode.Follow)
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { problem = R.string.book_error }
                }; Unit }
                switchEdition
            }
            key(book.file) { BookReader(activity,book.file,book.publication,book.mode,accent,book.online,book.serverProgress,covers,scope,
                openReadAlong = openReadAlong,
                openMeasurement = book.measurement, startTarget = book.startTarget,
                onFinishedReading = { leaveBookForShelf(ShelfTab.Home) },
                resumeSession = book.resumeSession, pauseOnOpen = book.pauseOnOpen, backLabel = if (details != null && !settings && !statistics && !form)
                    R.string.reader_back else R.string.back) { mode, target ->
                val bookKey = keyOf(book.file.absolutePath)
                val index = readerPrefs.getInt("$bookKey.chapter",0)
                val chapterPath = book.publication.spine.getOrNull(index)?.path
                val chapterTitle = book.publication.contents.firstOrNull { it.path == chapterPath }?.label
                readerPrefs.edit().putInt("$bookKey.shelfChapterIndex",index).putString("$bookKey.shelfChapter",chapterTitle).apply()
                if (target != null) leaveBookForShelf(target) else {
                    if (mode == Mode.Listen) {
                        details = details?.takeIf { it.localFile == book.file } ?: detailsForBook(book)
                        settings = false
                        statistics = false
                        form = false
                        queueOpen = false
                        problem = null
                    }
                    opened = null
                }
            } }
            return@MaterialTheme
        }
        if (statistics) {
            ListeningStatisticsScreen(context, selected, orbit, catalogById) { statistics = false }
            return@MaterialTheme
        }
        if (settings) {
            SettingsScreen(readerPrefs,updates,accent,
                setAccent = { accent = it; readerPrefs.edit().putInt("accent",it.ordinal).apply() },
                onProfiles = { settings = false; navigate(ShelfTab.Profile) }
            ) { settings = false }
            return@MaterialTheme
        }
        if (form) {
            ProfileForm(editing,busy,problem,dismiss = {
                form = false
                navigate(ShelfTab.Profile)
            }) { profile,password ->
                perform(if (profile.accountLogin) R.string.catalog_error else R.string.setup_error) {
                    val page = withContext(Dispatchers.IO) {
                        when {
                            password.isEmpty() -> from(profile).page(profile.catalog).also { store.save(profile,store.credential(profile)) }
                            profile.accountLogin -> {
                                val connected = OrbitCatalog.signIn(profile,password)
                                connected.page(profile.catalog).also { store.save(profile,connected.credential()) }
                            }
                            else -> Catalog(profile,password).page(profile.catalog).also { store.save(profile,password) }
                        }
                    }
                    profiles = store.list()
                    select(profile)
                    if (!profile.accountLogin) history = listOf(CatalogScreen(profile.label,profile.catalog,page))
                    form = false
                }
            }
            return@MaterialTheme
        }

        val current = history.lastOrNull().takeIf { tab == ShelfTab.Home || tab == ShelfTab.Library || tab == ShelfTab.Discover }
        val selectedCategory = when (tab) {
            ShelfTab.Library -> libraryCategory
            ShelfTab.Discover -> category
            else -> ""
        }
        val activeFile = AudilegePlayback.activeBook?.file?.takeIf { it.parentFile == folder }
        val activeKey = remember(activeFile) { activeFile?.let { keyOf(it.absolutePath) } }
        val activePercent = activeKey?.let { key ->
            watchPreference(readerPrefs, setOf("$key.shelfPercent")) {
                readerPrefs.getFloat("$key.shelfPercent", -1f)
            }
        }
        fun progressFor(key: String, entry: CatalogEntry?): Double {
            val saved = if (key == activeKey && activePercent != null) activePercent else readerPrefs.getFloat("$key.shelfPercent", -1f)
            return shelfProgressPercent(saved.toDouble(), readerPrefs.getLong("$key.shelfProgressAt", 0L),
                readerPrefs.contains("$key.sync.pending"), entry)
        }
        val local = library.map { item ->
            val entry = OfflineBooks.localEntry(readerPrefs, item.file, item.publication)
            val shelfMode = readAlongShelfMode(entry.category, selectedCategory)
            val caption = if (tab == ShelfTab.Downloads) stringResource(R.string.shelf_offline_size,
                Formatter.formatFileSize(context,item.file.length())) else ""
            val catalogEntry = OfflineBooks.online(readerPrefs,item.file,orbit)?.detail?.id?.let(catalogById::get)
            ShelfItem(item.file.absolutePath,item.publication.title,catalogEntry?.author.orEmpty().ifBlank { item.publication.author },
                { when {
                    shelfMode == Mode.Listen -> item.publication.audiobookCover?.let(item.publication::open)
                    entry.podcastCover != null && orbit != null -> orbit.podcastCover(entry.podcastCover)
                    else -> item.publication.cover?.let(item.publication::open)
                } }, { details = detailsForBook(item).copy(shelfMode = shelfMode); problem = null },caption,
                entry.category, entry.added ?: item.file.lastModified(), entry.showKey, entry.showTitle,
                played = entry.played || catalogEntry?.played == true,
                percent = progressFor(keyOf(item.file.absolutePath), catalogEntry),
                coverKey = when {
                    shelfMode == Mode.Listen -> localCoverKey(item.file) + ":audio"
                    entry.podcastCover != null && orbit != null -> orbit.coverKey(entry)
                    else -> localCoverKey(item.file)
                }, shelfMode = shelfMode)
        }
        val progressKeys = remember(current?.page, folder) {
            current?.page?.entries.orEmpty().associateWith { entry ->
                entry.editionFileId?.let { edition ->
                    keyOf(File(folder, keyOf("${entry.url}#$edition") + ".epub").absolutePath)
                }
            }
        }
        val remote = current?.page?.entries.orEmpty().map { entry ->
            val shelfMode = readAlongShelfMode(entry.category, selectedCategory)
            val bookId = if (entry.book) entry.url.path.substringAfterLast('/').toLongOrNull() else null
            ShelfItem("${selected?.id}:${entry.url}",entry.title,entry.author,{
                if (shelfMode == Mode.Listen && orbit != null && bookId != null) orbit.audiobookCover(bookId, thumbnail = true)
                else cover(entry)
            },{
                if (entry.book) showDetails(entry, shelfMode = shelfMode)
                else perform(R.string.catalog_error) {
                    val page = withContext(Dispatchers.IO) { requireNotNull(catalog).page(entry.url) }
                    query = ""
                    libraryCategory = ""
                    if (tab == ShelfTab.Home) tab = ShelfTab.Library
                    history = history + CatalogScreen(entry.title,entry.url,page)
                }
            }, category = entry.category, added = entry.added, showKey = entry.showKey.ifBlank { entry.showTitle.ifBlank { entry.author } },
                showTitle = entry.showTitle.ifBlank { entry.author }, series = entry.series, volume = entry.volume,
                bookId = bookId, companionId = entry.companionId,
                authorAction = entry.author.takeIf { entry.book && entry.category != "podcast" && it.isNotBlank() }?.let { name -> { browseFacet(author = name) } },
                seriesAction = entry.series.takeIf(String::isNotBlank)?.let { name -> { browseFacet(series = name) } },
                narrator = entry.narrator, played = entry.played,
                coverKey = if (shelfMode == Mode.Listen) coverKey(entry) + ":audio" else coverKey(entry), shelfMode = shelfMode,
                percent = progressKeys[entry]?.let { progressFor(it, entry) } ?: entry.readingPercent ?: 0.0,
                narratorAction = entry.narrator.takeIf(String::isNotBlank)?.let { name -> { browseFacet(narrator = name) } },
                resume = { showDetails(entry, entry.resumeMode ?: when (entry.category) {
                    "audio", "podcast" -> Mode.Listen
                    "audilege" -> Mode.Follow
                    else -> Mode.Read
                }) })
        }
        val duplicateCopies = remember(current,library,catalog,storageRevision) {
            val remoteEntries = current?.page?.entries.orEmpty().filter { it.book }
            val ids = remoteEntries.mapNotNull { it.url.path.substringAfterLast('/').toLongOrNull() }.toSet()
            val opdsFilenames = if (catalog is Catalog) remoteEntries.map { keyOf(it.url.toString())+".epub" }.toSet() else emptySet()
            library.filter { it.file.name in opdsFilenames ||
                OfflineBooks.online(readerPrefs,it.file,catalog as? OrbitCatalog)?.detail?.id?.let(ids::contains) == true
            }.map { it.file.absolutePath }.toSet()
        }
        val items = (remote + local.filterNot { it.key in duplicateCopies }).distinctBy { it.key }
        val recent = if (tab == ShelfTab.Home && query.isBlank()) key(folder, catalog) {
            val entries = remember(history) { history.flatMap { it.page.entries } }
            continueReadingBooks(readerPrefs, display, streams, folder, library, entries, selected, orbit, snapshot, reload, ::cover) { localBook, entry, mode ->
                if (localBook != null) {
                    val local = detailsForBook(localBook)
                    val detail = if (entry != null) local.copy(entry = entry) else local
                    details = detail
                    openDetail(detail, mode, local = true, refreshProgress = detail.onlineBook != null && current != null, pauseOnOpen = true)
                } else if (entry != null) showDetails(entry, resumeIn = mode)
            }
        } else emptyList()
        val next = current?.page?.next
        val more: (() -> Unit)? = if (current != null && next != null) ({
            perform(R.string.catalog_error) {
                val page = withContext(Dispatchers.IO) { requireNotNull(catalog).page(next) }
                if (history.lastOrNull() == current) history = history.dropLast(1) + current.copy(page = CatalogPage(
                    (current.page.entries + page.entries).distinctBy { it.url }, page.next?.takeUnless { it == next }))
            }
        }) else null
        LaunchedEffect(query, next, busy, problem, current?.url) {
            if (!busy && problem == null && more != null) {
                kotlinx.coroutines.delay(350)
                more()
            }
        }
        val renderDetail: @Composable (BookDetail) -> Unit = { d ->
            key(d.localFile) {
                val endpoint = d.onlineBook?.catalog?.takeIf { it.supportsSharedQueue }
                val fileKey = keyOf(d.localFile.absolutePath)
                val localOnly = d.preferLocal && !readerPrefs.contains("edition.$fileKey")
                val toggleFinished: (() -> Unit)? = if (endpoint == null && !localOnly) null else ({
                    val marked = !d.entry.played
                    perform(R.string.catalog_error) {
                        if (endpoint != null) {
                            val id = requireNotNull(d.onlineBook).detail.id
                            withContext(Dispatchers.IO) { endpoint.queue("played", id, remove = !marked) }
                            history = history.map { screen ->
                                val entries = screen.page.entries.map { entry ->
                                    if (entry.book && entry.url.path.substringAfterLast('/').toLongOrNull() == id)
                                        entry.copy(played = marked) else entry
                                }
                                screen.copy(page = screen.page.copy(entries = entries))
                            }
                        } else {
                            readerPrefs.edit().putBoolean("$fileKey.markedFinished", marked).apply()
                        }
                        if (marked && AudilegePlayback.activeBook?.file == d.localFile) AudilegePlayback.stop()
                        if (details?.localFile == d.localFile) details = d.copy(entry = d.entry.copy(played = marked))
                        reload++
                    }
                })
                DetailScreen(d,covers,readerPrefs,busy,problem,storageRevision,
                    close = { details = null; problem = null },
                    openCompanion = { showDetails(it) },
                    retryEpisode = { showDetails(d.entry, shelfMode = d.shelfMode) },
                    openEpisodeTime = { target ->
                        openDetail(d, Mode.Listen, d.preferLocal || d.onlineBook == null, startTarget = target)
                    },
                    browseAuthor = { author ->
                        // Older cached shelves and some feeds only supply the creator inside the EPUB.
                        if (d.entry.author.isBlank()) history = history.map { screen ->
                            screen.copy(page = screen.page.copy(entries = screen.page.entries.map { entry ->
                                if (entry.url == d.entry.url && entry.author.isBlank()) entry.copy(author = author) else entry
                            }))
                        }
                        browseFacet(author = author)
                    },
                    browseSeries = { browseFacet(series = it) },
                    browseNarrator = { browseFacet(narrator = it) },
                    toggleFinished = toggleFinished,
                    enqueue = d.entry.url.path.substringAfterLast('/').toLongOrNull()
                        ?.takeIf { !d.notesOnly && orbit?.supportsSharedQueue == true }
                        ?.let { id -> { updateQueue("queue",id) } },
                    open = { mode,offline,start,resuming ->
                        if (mode == Mode.Follow && d.onlineBook?.detail?.readAlongBookId != null) showDetails(d.entry, mode)
                        else openDetail(d,mode,offline, startTarget = start?.let { ReaderTarget(it) }, pauseOnOpen = resuming)
                    },
                    download = {
                        perform(R.string.book_error) {
                            val publication = withContext(Dispatchers.IO) {
                                val online = d.onlineBook
                                if (online != null) {
                                    online.catalog.download(online.detail,d.localFile)
                                    OfflineBooks.associate(readerPrefs,d.localFile,online.detail)
                                    OfflineBooks.rememberPodcast(readerPrefs,d.localFile,d.entry)
                                    EpisodeNoteCache.save(d.localFile, online.catalog.statisticsIdentity,
                                        online.detail.episodeNotes ?: d.entry.episodeNotes)
                                    d.publication
                                } else {
                                    requireNotNull(catalog).download(d.entry.url,d.localFile)
                                    Publication(d.localFile)
                                }
                            }
                            details = d.copy(publication = publication)
                            storageRevision++
                        }
                    },
                    remove = {
                        perform(R.string.load_error) {
                            if (AudilegePlayback.activeBook?.file == d.localFile) AudilegePlayback.stop()
                            withContext(Dispatchers.IO) {
                                check(d.localFile.delete() || !d.localFile.exists())
                                ChapterIndex.remove(d.localFile)
                                episodeGuideFile(d.localFile).delete()
                                EpisodeNoteCache.file(d.localFile).delete()
                            }
                            if (d.preferLocal) details = null else if (d.onlineBook == null) details = d.copy(publication = null)
                            storageRevision++
                        }
                    })
            }
        }
        if (queueOpen) {
            QueuePage(queueItems, busy, queueError, covers, queueList, setList = { value ->
                queueList = value
                display.edit().putBoolean("queue.list", value).apply()
            }, tileFor = { row ->
                val entry = catalogById[row.id]
                ShelfItem(entry?.let(::coverKey) ?: "${selected?.id}:queue:${row.id}", row.title,
                    entry?.author.orEmpty(), { if (entry != null) cover(entry) else orbit?.cover(row.id) }, {},
                    category = entry?.category.orEmpty(), series = entry?.series.orEmpty(), volume = entry?.volume.orEmpty())
            }, close={ queueOpen=false },
            retry={ updateQueue() }, change={ action,id,target -> updateQueue(action,id,action=="queue",target) },
            open={ id ->
                queueOpen=false
                scope.launch {
                    try {
                        val entry = withContext(Dispatchers.IO) { requireNotNull(orbit?.companionEntry(id)) }
                        showDetails(entry, entry.resumeMode ?: if (entry.category=="ebook") Mode.Read else if (entry.category=="audilege") Mode.Follow else Mode.Listen)
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { queueOpen=true;queueError=true }
                }
            })
            return@MaterialTheme
        }
        FolioDrawer(stringResource(R.string.app),listOfNotNull(
            MenuItem(R.string.shelf_start, selected = tab == ShelfTab.Home, icon = R.drawable.shelf_start) { navigate(ShelfTab.Home) },
            MenuItem(R.string.shelf_home, selected = tab == ShelfTab.Library, icon = R.drawable.shelf_book) { navigate(ShelfTab.Library) },
            MenuItem(R.string.shelf_categories, selected = tab == ShelfTab.Discover && category != "podcast", icon = R.drawable.shelf_grid) { category = ""; navigate(ShelfTab.Discover) },
            if (history.any { screen -> screen.page.entries.any { it.category == "podcast" } })
                MenuItem(R.string.shelf_podcasts, selected = tab == ShelfTab.Discover && category == "podcast",
                    icon = R.drawable.shelf_podcast) { openPodcasts("") } else null,
            if (orbit?.supportsSharedQueue == true)
                MenuItem(R.string.queue_title, icon = R.drawable.shelf_list) { if (!busy) updateQueue() } else null,
            MenuItem(R.string.listening_statistics, icon = R.drawable.menu_statistics) { if (!busy) statistics = true }
        ), brand = true, profileItem = MenuItem(R.string.profile_and_server, selected = tab == ShelfTab.Profile,
                icon = R.drawable.shelf_profile, supporting = selected?.label ?: stringResource(R.string.local)) {
                if (!busy) navigate(ShelfTab.Profile)
            },
            bottomItem = MenuItem(R.string.app_settings, icon = R.drawable.menu_settings) { if (!busy) settings = true }
        ) { menu ->
            Surface(Modifier.fillMaxSize(),color = MaterialTheme.colorScheme.background) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val split = maxWidth >= 720.dp && tab != ShelfTab.Profile
                    val rail = maxWidth >= 840.dp
                    val detail = details
                    Row(Modifier.fillMaxSize()) {
                    if (rail) ShelfRail(tab,!busy) { navigate(it) }
                    Column {
                        Row(Modifier.weight(1f)) {
                            if (detail == null || split) Box(Modifier.weight(if (split && detail != null) .48f else 1f)) {
                                if (tab == ShelfTab.Profile) ProfilesScreen(profiles, selected, busy,
                                    openMenu = menu, select = ::select, edit = ::profileForm,
                                    remove = { profile ->
                                        perform(R.string.profile_remove_error) {
                                            val wasActive = selected?.id == profile.id
                                            if (wasActive) AudilegePlayback.stop()
                                            ShelfSnapshot.forget(File(context.filesDir, "books/${profile.id}"))
                                            withContext(Dispatchers.IO) {
                                                removeProfileBooks(File(context.filesDir, "books"), profile.id)
                                                store.remove(profile)
                                            }
                                            profiles = store.list()
                                            if (wasActive) {
                                                select(null)
                                                navigate(ShelfTab.Profile)
                                            }
                                        }
                                    }, problem = problem)
                                else {
                                    ShelfContent(tab,items,recent,covers,busy, catalogLoading && (manualRefresh || history.isEmpty()) && tab != ShelfTab.Downloads,
                                        if (facetSeries.isNotBlank()) seriesOrder else if (selectedCategory == "podcast") podcastOrder else shelfSort, {
                                            if (facetSeries.isNotBlank()) seriesOrder = it else if (selectedCategory == "podcast") {
                                                podcastOrder = it; display.edit().putInt("podcast.order",it).apply()
                                            } else { shelfSort = it; display.edit().putInt("shelf.order",it).apply() }
                                        },
                                        selectedCategory, {
                                            if (tab == ShelfTab.Library) libraryCategory = it else category = it
                                            podcastShow = ""
                                        }, list,
                                        homeQueue = queueItems, openQueue = { updateQueue() },
                                        showKey = podcastShow, openPodcasts = ::openPodcasts,
                                        browseSeries = { browseFacet(series = it) },
                                        seeSeries = { navigate(ShelfTab.Library); libraryCategory = "series" },
                                        setList = { list = it; display.edit().putBoolean("shelf.list",it).apply() },
                                        openMenu = menu, importEpub = ::startImport, more = more,seeAll = { libraryCategory = ""; navigate(ShelfTab.Library) },
                                        header = {
                                            Column {
                                                updates.available?.let { release -> TextButton(onClick = { settings = true }) {
                                                    Text(stringResource(R.string.release_available,release.version))
                                                } }
                                                if (history.size > 1 && current != null) TextButton(onClick = { history = history.dropLast(1); query = "" },enabled = !busy) {
                                                    Text(stringResource(R.string.back)+" · "+current.title)
                                                }
                                                if (busy || (catalogLoading && history.isEmpty() && tab != ShelfTab.Downloads)) LinearProgressIndicator(Modifier.fillMaxWidth())
                                                if (tab != ShelfTab.Downloads && detail == null && failedTitle == null) problem?.let { message ->
                                                    if (message == R.string.catalog_error && items.isNotEmpty()) {
                                                        TextButton(onClick = { problem = null; reload++ }, enabled = !busy) {
                                                            Text(stringResource(R.string.offline_shelf))
                                                        }
                                                    } else {
                                                    Text(stringResource(message),color = MaterialTheme.colorScheme.error)
                                                    TextButton(onClick = {
                                                        if (message == R.string.session_expired) profileForm(selected)
                                                        else { problem = null; reload++ }
                                                    },enabled = !busy) { Text(stringResource(R.string.retry)) }
                                                    }
                                                }
                                            }
                                        },empty = {
                                            if (!catalogLoading || tab == ShelfTab.Downloads) EmptyShelf(tab.icon,
                                                stringResource(when { tab == ShelfTab.Downloads -> R.string.shelf_empty_downloads
                                                    selected == null -> R.string.shelf_empty
                                                    else -> R.string.empty })) {
                                                if (selected == null && tab != ShelfTab.Downloads) Button(onClick = { profileForm(null) }) {
                                                    Text(stringResource(R.string.shelf_connect))
                                                }
                                                if (tab != ShelfTab.Library) OutlinedButton(onClick = { startImport() }) { Text(stringResource(R.string.shelf_local_import)) }
                                            }
                                        },query = query,setQuery = { query = it },
                                        facetAuthor = facetAuthor, facetSeries = facetSeries,
                                        facetNarrator = facetNarrator,
                                        positions = positions, allowBack = detail == null,
                                        clearFacet = ::clearFacet,
                                        status = shelfStatus,setStatus = { shelfStatus = it }, onRefresh = {
                                            storageRevision++
                                            if (tab != ShelfTab.Downloads && selected != null && !catalogLoading && !busy) {
                                                problem = null
                                                manualRefresh = true
                                                reload++
                                            }
                                        })
                                }
                            }
                            if (detail != null) {
                                if (split) VerticalDivider()
                                Box(Modifier.weight(if (split) .52f else 1f)) { renderDetail(detail) }
                            }
                        }
                        val retry = failedTitle
                        if (retry != null && problem != null && !busy) {
                            val id = retry.entry.url.path.substringAfterLast('/').toLongOrNull()
                            val offline = library.firstOrNull { local ->
                                id != null && OfflineBooks.online(readerPrefs, local.file, orbit)?.detail?.id == id
                            }
                            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                                    Text(retry.entry.title, maxLines = 1, style = MaterialTheme.typography.titleSmall)
                                    Text(stringResource(requireNotNull(problem)), style = MaterialTheme.typography.bodyMedium)
                                    Row {
                                        if (offline != null) TextButton(onClick = {
                                            problem = null
                                            failedTitle = null
                                            val local = detailsForBook(offline).copy(shelfMode = retry.shelf)
                                            details = local
                                            retry.resume?.let { openDetail(local, it, true, pauseOnOpen = true) }
                                        }) { Text(stringResource(R.string.offline_open)) }
                                        TextButton(onClick = {
                                            if (problem == R.string.session_expired) profileForm(selected)
                                            else showDetails(retry.entry, retry.resume, retry.shelf)
                                        }) { Text(stringResource(R.string.retry)) }
                                        IconButton(onClick = { failedTitle = null; problem = null }) {
                                            Text("×", modifier = Modifier.semantics { contentDescription = context.getString(R.string.close) })
                                        }
                                    }
                                }
                            }
                        }
                        MiniPlayer(covers, readerPrefs, if (orbit?.supportsSharedQueue == true) ({ updateQueue() }) else null) { opened = it }
                        if (!rail && (detail == null || split)) ShelfTabs(tab,!busy) { navigate(it) }
                    }
                    }
                }
            }
        }
    }
}
