package app.yourneeds.foliocue

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.Html
import android.text.format.Formatter
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal fun versionedCoverKey(key: String, revision: String): String =
    if (revision.isBlank()) key else "versioned:$key:$revision"

internal fun localCoverKey(file: File) = versionedCoverKey(file.absolutePath, "${file.length()}-${file.lastModified()}")

internal class CoverStore private constructor(disk: File) {
    private val files = CoverFiles(disk)
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val locks = Array(32) { Mutex() }
    private val slots = Semaphore(4)

    fun cached(key: String): Bitmap? = cache.get(key)

    suspend fun get(key: String, load: () -> InputStream?): Bitmap? = get(key, listOf(load))

    suspend fun get(key: String, sources: List<() -> InputStream?>): Bitmap? =
        locks[(key.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            cache.get(key) ?: slots.withPermit {
                withContext(Dispatchers.IO) {
                    files.load(key, sources, ::decodeCover, onPrimary = { cache.put(key, it) }) { bitmap ->
                        val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                        ByteArrayOutputStream().use { out ->
                            if (bitmap.compress(format, 90, out)) out.toByteArray() else null
                        }
                    }
                }
            }
        }

    private fun decodeCover(file: File): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        if (options.outWidth < 1 || options.outHeight < 1) return null
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1400) {
            options.inSampleSize *= 2
        }
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(file.path, options)
    }

    companion object {
        private var instance: CoverStore? = null
        @Synchronized fun shared(context: android.content.Context): CoverStore =
            instance ?: CoverStore(File(context.cacheDir, "covers")).also { instance = it }
    }
}

@Composable
internal fun BookCover(title: String, covers: CoverStore, key: String, load: () -> InputStream?, modifier: Modifier, crop: Boolean = false) =
    BookCover(title, covers, key, listOf(load), modifier, crop)

@Composable
internal fun BookCover(title: String, covers: CoverStore, key: String, sources: List<() -> InputStream?>, modifier: Modifier, crop: Boolean = false) {
    var bitmap by remember(covers, key) { mutableStateOf(covers.cached(key)) }
    LaunchedEffect(covers, key) { if (bitmap == null) bitmap = covers.get(key, sources) }
    BoxWithConstraints(modifier.clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) {
            val ratio = image.width.toFloat() / image.height
            val width = minOf(maxWidth, maxHeight * ratio)
            Image(image.asImageBitmap(), contentDescription = null,
                modifier = (if (crop) Modifier.fillMaxSize() else Modifier.size(width, width / ratio)).clip(RoundedCornerShape(4.dp)),
                contentScale = if (crop) ContentScale.Crop else ContentScale.Fit)
        } else Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(4.dp)) {
            Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(painterResource(R.drawable.shelf_book), null)
                if (title.isNotBlank()) {
                    Text(title, style = MaterialTheme.typography.labelMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

internal fun modeIcon(mode: Mode) = when (mode) {
    Mode.Read -> R.drawable.shelf_book
    Mode.Listen -> R.drawable.shelf_headphones
    Mode.Follow -> R.drawable.shelf_along
}

internal fun modeAction(mode: Mode, resume: Boolean) = when (mode) {
    Mode.Read -> if (resume) R.string.shelf_continue_read else R.string.shelf_start_read
    Mode.Listen -> if (resume) R.string.shelf_continue_listen else R.string.shelf_start_listen
    Mode.Follow -> if (resume) R.string.shelf_continue_follow else R.string.shelf_start_follow
}

internal fun savedMode(prefs: SharedPreferences, file: File, publication: Publication?): Mode {
    if (publication?.audioOnly == true) return Mode.Listen
    if (publication != null && publication.spine.none { it.overlay.isNotBlank() }) return Mode.Read
    return Mode.entries.getOrElse(prefs.getInt("${keyOf(file.absolutePath)}.mode", 0)) { Mode.Follow }
}

@Composable
internal fun LibraryTile(item: ShelfItem, covers: CoverStore, list: Boolean, enabled: Boolean, open: () -> Unit) {
    val square = item.category == "audio" || item.category == "podcast" || item.shelfMode == Mode.Listen
    val artwork: @Composable () -> Unit = {
        Column(if (list) Modifier.width(54.dp) else Modifier.fillMaxWidth()) {
            val ratio = when {
                square -> 1f
                list -> .70f
                else -> .72f
            }
            Box(Modifier.fillMaxWidth().aspectRatio(ratio)) {
                BookCover(item.title, covers, item.coverKey, item.cover, Modifier.matchParentSize(), crop = item.category == "podcast" || item.shelfMode == Mode.Listen)
                if (item.finished) {
                    Surface(modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).size(24.dp),
                        shape = CircleShape, color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Check, stringResource(if (item.category == "podcast") R.string.podcast_played else R.string.shelf_finished), Modifier.size(16.dp))
                        }
                    }
                }
            }
            val progress = item.progressFraction
            if (progress != null) {
                Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(3.dp).progressSemantics(progress)
                    .clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant)) {
                    Spacer(Modifier.widthIn(min = 1.dp).fillMaxWidth(progress).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
                }
            } else if (!list) Spacer(Modifier.height(9.dp))
        }
    }
    Surface(onClick = open, enabled = enabled, color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
        val description: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    maxLines = if (list) 4 else 2, overflow = TextOverflow.Ellipsis)
                if (item.otherFinished) Text(stringResource(if (item.category == "audio")
                    R.string.read_now_listen else R.string.heard_now_read), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary)
                if (item.author.isNotBlank()) Text(item.author,
                    modifier = item.authorAction?.let { if (enabled) Modifier.clickable(role = Role.Button, onClick = it) else Modifier } ?: Modifier,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (list) 2 else 1,
                    overflow = TextOverflow.Ellipsis)
                if (item.series.isNotBlank()) Text(listOf(item.series,item.volume).filter(String::isNotBlank).joinToString(" · "),
                    modifier = item.seriesAction?.let { if (enabled) Modifier.clickable(role = Role.Button, onClick = it) else Modifier } ?: Modifier,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (item.narrator.isNotBlank()) Text(stringResource(R.string.shelf_narrator, item.narrator),
                    modifier = item.narratorAction?.let { Modifier.clickable(enabled = enabled, role = Role.Button, onClick = it) } ?: Modifier,
                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (item.caption.isNotBlank()) Text(item.caption, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (list) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            artwork()
            description()
        } else Column {
            artwork()
            description()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailScreen(
    book: BookDetail, covers: CoverStore, prefs: SharedPreferences, busy: Boolean, problem: Int?, storageRevision: Int,
    close: () -> Unit, openCompanion: (CatalogEntry) -> Unit, browseAuthor: (String) -> Unit,
    browseSeries: (String) -> Unit, browseNarrator: (String) -> Unit, enqueue: (() -> Unit)?,
    toggleFinished: (() -> Unit)?, open: (Mode, Boolean, Int?, Boolean) -> Unit, download: () -> Unit, remove: () -> Unit,
) {
    val context = LocalContext.current
    val online = book.onlineBook
    val publication = book.publication
    val title = book.entry.title.ifBlank { publication?.title.orEmpty() }
    val author = book.entry.author.ifBlank { online?.detail?.author.orEmpty() }.ifBlank { publication?.author.orEmpty() }
    val rawDescription = online?.detail?.description.orEmpty().ifBlank { publication?.description.orEmpty() }
    val description = remember(rawDescription) { Html.fromHtml(rawDescription, Html.FROM_HTML_MODE_COMPACT).toString().trim() }
    val offline = remember(book.localFile, storageRevision) { book.localFile.isFile }
    val key = keyOf(book.localFile.absolutePath)
    val naturalEnd = shelfProgressPercent(prefs.getFloat("$key.shelfPercent", -1f).toDouble(),
        prefs.getLong("$key.shelfProgressAt", 0L), prefs.contains("$key.sync.pending"), book.entry) >= 100.0
    var chooseChapter by remember(book) { mutableStateOf(false) }
    val started = prefs.contains("$key.mode") || prefs.contains("$key.chapter")
    val sectionIndex = prefs.getInt("$key.chapter",0)
    val hasAudio = publication?.spine?.any { it.overlay.isNotBlank() } == true
    val podcast = book.entry.category == "podcast"
    val audioOnly = book.entry.category == "audio" || podcast || publication?.audioOnly == true
    val series = book.entry.series.ifBlank { online?.detail?.series.orEmpty() }
    var choice by remember(book, started) { mutableStateOf(when {
        audioOnly -> Mode.Listen
        hasAudio && book.shelfMode != null -> book.shelfMode
        else -> savedMode(prefs, book.localFile, publication)
    }) }
    var confirm by remember(book) { mutableStateOf(false) }
    val showAudioArt = hasAudio && !audioOnly && choice == Mode.Listen && book.entry.category == "audilege"
    val coverKey = if (showAudioArt) book.coverKey + ":audio" else book.coverKey
    val coverSources = buildList<() -> InputStream?> {
        if (showAudioArt) {
            if (online != null && !book.preferLocal) add { online.catalog.audiobookCover(online.detail.id, thumbnail = true) }
            publication?.audiobookCover?.let { path -> add { publication.open(path) } }
        } else {
            book.coverLoader?.let(::add)
            if (book.entry.podcastCover == null) publication?.cover?.let { path -> add { publication.open(path) } }
        }
    }
    CoverTheme(covers, coverKey, coverSources) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
            FolioBar(stringResource(R.string.book_info), back = close, backEnabled = !busy)
            Column(Modifier.weight(1f).align(Alignment.CenterHorizontally)
                .widthIn(max = AudilegeLayout.contentWidth).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(AudilegeLayout.pageInset),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                BoxWithConstraints {
                    val coverWidth = if (maxWidth >= 600.dp) 190.dp else (maxWidth * .42f).coerceAtMost(160.dp)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        val square = audioOnly || showAudioArt
                        BookCover(title, covers, coverKey, coverSources, Modifier.width(coverWidth).aspectRatio(if (square) 1f else .70f), crop = square)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold)
                            if (author.isNotBlank()) Text(author,
                                Modifier.clickable(enabled = !busy && !podcast, role = Role.Button) { browseAuthor(author) },
                                style = MaterialTheme.typography.titleMedium)
                            if (series.isNotBlank()) Text(series,
                                Modifier.clickable(enabled = !busy, role = Role.Button) { browseSeries(series) },
                                color = MaterialTheme.colorScheme.primary)
                            online?.detail?.pages?.takeIf { it > 0 }?.let { Text(stringResource(R.string.shelf_pages, it), style = MaterialTheme.typography.bodySmall) }
                            book.entry.narrator.ifBlank { online?.detail?.narrator.orEmpty() }.takeIf(String::isNotBlank)?.let { narrator ->
                                narrator.split(';').map(String::trim).filter(String::isNotEmpty).forEach { name ->
                                    Text(stringResource(R.string.shelf_narrator, name),
                                        Modifier.clickable(enabled = !busy, role = Role.Button) { browseNarrator(name) },
                                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (publication != null) Text(stringResource(if (podcast) R.string.shelf_podcasts else if (hasAudio) R.string.shelf_audio else R.string.shelf_plain), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                HorizontalDivider()
                book.companion?.let { alternate ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val otherLabel = if (alternate.category == "audio") R.string.shelf_audio_category else R.string.shelf_ebooks
                        val currentLabel = if (audioOnly) R.string.shelf_audio_category else R.string.shelf_ebooks
                        FilterChip(true, {}, { Text(stringResource(currentLabel)) })
                        FilterChip(false, { openCompanion(alternate) }, { Text(stringResource(otherLabel)) }, enabled = !busy)
                    }
                }
                if (publication != null) {
                    val chapter = sectionIndex.coerceIn(publication.spine.indices)
                    val label = publication.contents.firstOrNull { it.path == publication.spine[chapter].path }?.label
                    Text(label?.takeIf(String::isNotBlank) ?: stringResource(R.string.shelf_section, chapter + 1, publication.spine.size),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Button(onClick = { open(choice, online == null || book.preferLocal, if (naturalEnd) 0 else null, started && !naturalEnd) }, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp), shape = MaterialTheme.shapes.medium) {
                        Icon(painterResource(modeIcon(choice)), null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (!naturalEnd) modeAction(choice, started) else when (choice) {
                            Mode.Listen -> R.string.restart_listen
                            Mode.Read -> R.string.restart_read
                            Mode.Follow -> R.string.restart_follow
                        }))
                    }
                    if (naturalEnd && publication.spine.size > 1) {
                        TextButton(onClick = { chooseChapter = true }, enabled = !busy) {
                            Text(stringResource(R.string.restart_chapter))
                        }
                        if (chooseChapter) AlertDialog(
                            onDismissRequest = { chooseChapter = false },
                            title = { Text(stringResource(R.string.restart_chapter)) },
                            text = {
                                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 360.dp)) {
                                    items(publication.spine.size) { i ->
                                        val name = publication.contents.firstOrNull { it.path == publication.spine[i].path }?.label
                                        TextButton(onClick = {
                                            chooseChapter = false
                                            open(choice, online == null || book.preferLocal, i, false)
                                        }, modifier = Modifier.fillMaxWidth()) {
                                            Text(name?.takeIf(String::isNotBlank) ?: stringResource(R.string.shelf_section, i + 1, publication.spine.size))
                                        }
                                    }
                                }
                            },
                            confirmButton = { TextButton(onClick = { chooseChapter = false }) { Text(stringResource(R.string.close)) } })

                    }
                    if (hasAudio && !audioOnly) Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(Mode.Read to R.string.shelf_read, Mode.Listen to R.string.shelf_listen, Mode.Follow to R.string.shelf_follow).forEach { (item, text) ->
                            val picked = item == choice
                            Surface(Modifier.weight(1f), shape = MaterialTheme.shapes.medium, color = if (picked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer) {
                                Column(Modifier.fillMaxWidth().selectable(selected = picked, enabled = !busy, role = Role.RadioButton) { choice = item }
                                    .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(painterResource(modeIcon(item)), null)
                                    Text(stringResource(text), style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                    if (audioOnly && online?.detail?.readAlongBookId != null) {
                        TextButton(onClick = { open(Mode.Follow, false, null, false) }, enabled = !busy) {
                            Text(stringResource(R.string.shelf_follow))
                        }
                    }
                }
                if (enqueue != null) TextButton(onClick = enqueue, enabled = !busy) {
                    Text(stringResource(R.string.queue_add))
                }
                if (toggleFinished != null) {
                    TextButton(onClick = toggleFinished, enabled = !busy && !naturalEnd) {
                        Text(stringResource(when {
                            naturalEnd -> R.string.shelf_finished
                            book.entry.played -> R.string.shelf_unmark_finished
                            else -> R.string.shelf_mark_finished
                        }))
                    }
                }
                if (offline) {
                    Text(stringResource(R.string.shelf_offline_size, Formatter.formatFileSize(context, book.localFile.length())), style = MaterialTheme.typography.bodySmall)
                    if (online != null && !book.preferLocal) OutlinedButton(onClick = { open(choice, true, if (naturalEnd) 0 else null, started && !naturalEnd) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.offline_open))
                    }
                    TextButton(enabled = !busy, onClick = { confirm = true }) { Text(stringResource(R.string.offline_remove)) }
                } else if (book.entry.url.scheme != "file") OutlinedButton(enabled = !busy, onClick = download,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = MaterialTheme.shapes.medium) {
                    Icon(painterResource(R.drawable.shelf_download), null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.offline_save))
                }
                if (description.isNotBlank()) {
                    HorizontalDivider()
                    Text(stringResource(R.string.about_book), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    Text(description, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, text = { AppVolumeFeedback(); Text(stringResource(R.string.offline_confirm)) },
        confirmButton = { TextButton(onClick = { confirm = false; remove() }) { Text(stringResource(R.string.offline_remove)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } })
}
