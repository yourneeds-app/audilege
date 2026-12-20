package app.yourneeds.foliocue

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.Html
import android.text.format.Formatter
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
internal fun BookCover(
    title: String, covers: CoverStore, key: String, load: () -> InputStream?, modifier: Modifier,
    crop: Boolean = false, category: String = "", mode: Mode? = null, alignBottom: Boolean = false,
) = BookCover(title, covers, key, listOf(load), modifier, crop, category, mode, alignBottom)

@Composable
internal fun BookCover(
    title: String, covers: CoverStore, key: String, sources: List<() -> InputStream?>, modifier: Modifier,
    crop: Boolean = false, category: String = "", mode: Mode? = null, alignBottom: Boolean = false,
) {
    var bitmap by remember(covers, key) { mutableStateOf(covers.cached(key)) }
    LaunchedEffect(covers, key) { if (bitmap == null) bitmap = covers.get(key, sources) }
    BoxWithConstraints(modifier.clearAndSetSemantics { },
        contentAlignment = if (alignBottom) Alignment.BottomCenter else Alignment.Center) {
        val side = minOf(maxWidth, maxHeight)
        val shape = when {
            side < 48.dp -> RoundedCornerShape(5.dp)
            side < 88.dp -> RoundedCornerShape(7.dp)
            else -> AudilegeLayout.coverShape
        }
        val image = bitmap
        if (image != null) {
            val ratio = image.width.toFloat() / image.height
            val width = minOf(maxWidth, maxHeight * ratio)
            // A portrait fallback in a square audio slot must retain the title and author on the cover.
            val framed = maxWidth == maxHeight && ratio !in .96f..1.04f &&
                (crop || category == "audio" || mode == Mode.Listen)
            val frame = when {
                framed -> Modifier.fillMaxSize().clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                crop -> Modifier.fillMaxSize().clip(shape)
                else -> Modifier.size(width, width / ratio).clip(shape)
            }
            Image(image.asImageBitmap(), contentDescription = null, modifier = frame,
                contentScale = if (crop && !framed) ContentScale.Crop else ContentScale.Fit)
        } else {
            val colors = MaterialTheme.colorScheme
            val tint = mediaTint(category, mode)
            val gradient = remember(tint, colors.surfaceContainerHigh) {
                Brush.linearGradient(listOf(tint, colors.surfaceContainerHigh))
            }
            Box(Modifier.fillMaxSize().clip(shape).background(gradient), contentAlignment = Alignment.Center) {
                val icon = if (category.isBlank() && mode == null) R.drawable.shelf_book else mediaIcon(category, mode)
                Icon(painterResource(icon), title, Modifier.size((side * .38f).coerceIn(16.dp, 56.dp)),
                    tint = mediaAccent(category, mode))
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
private fun ReadingProgress(fraction: Float, color: Color) {
    Box(Modifier.fillMaxWidth().height(3.dp).progressSemantics(fraction)
        .clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant)) {
        Spacer(Modifier.widthIn(min = 1.dp).fillMaxWidth(fraction).fillMaxHeight().background(color))
    }
}

@Composable
private fun TileArt(item: ShelfItem, covers: CoverStore, list: Boolean, alignMixed: Boolean, accent: Color) {
    val square = item.squareCover()
    val ratio = if (square) 1f else .70f
    Column(if (list) Modifier.width(56.dp).padding(top = 6.dp) else Modifier.fillMaxWidth()) {
        // Keep the title baseline level across rows that mix square audio and portrait book artwork.
        Box(Modifier.fillMaxWidth().aspectRatio(if (alignMixed && !list) .70f else ratio),
            contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.fillMaxWidth().aspectRatio(ratio)) {
                BookCover(item.title, covers, item.coverKey, item.cover, Modifier.matchParentSize(),
                    crop = square, category = item.category, mode = item.shelfMode, alignBottom = !list)
                if (item.finished) {
                    val ink = contrastingInk(accent)
                    Box(Modifier.align(Alignment.BottomEnd).padding(if (list) 3.dp else 4.dp)
                        .size(if (list) 20.dp else 24.dp).background(accent, CircleShape)
                        .border(1.dp, ink.copy(alpha = .20f), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Check,
                            stringResource(if (item.category == "podcast") R.string.podcast_played else R.string.shelf_finished),
                            Modifier.size(if (list) 14.dp else 17.dp), tint = ink)
                    }
                }
            }
        }
        // Changes to the reading position must not shift the list while it is on screen.
        Box(Modifier.fillMaxWidth().height(if (list) 6.dp else 9.dp),
            contentAlignment = if (list) Alignment.BottomCenter else Alignment.Center) {
            item.progressFraction?.let { ReadingProgress(it, accent) }
        }
    }
}

@Composable
internal fun LibraryTile(
    item: ShelfItem, covers: CoverStore, list: Boolean, enabled: Boolean,
    alignMixed: Boolean = false, queueGrid: Boolean = false, open: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = mediaAccent(item.category, item.shelfMode)
    val titleLines = if (LocalDensity.current.fontScale > 1.3f) 3 else 2
    val subtitle = item.author.isNotBlank() || item.series.isNotBlank() || item.caption.isNotBlank() || item.otherFinished
    fun metadata(action: (() -> Unit)?): Modifier = if (enabled && action != null) {
        Modifier.clickable(role = Role.Button, onClick = action)
    } else Modifier
    Surface(onClick = open, enabled = enabled, color = Color.Transparent,
        modifier = Modifier.fillMaxWidth(), shape = AudilegeLayout.coverShape) {
        val description: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier.padding(vertical = if (list) 4.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.title, style = if (list) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
                    minLines = if (queueGrid) titleLines else if (!list && subtitle) 2 else 1, maxLines = if (list) 4 else titleLines,
                    overflow = TextOverflow.Ellipsis)
                if (item.otherFinished) Text(stringResource(if (item.category == "audio")
                    R.string.read_now_listen else R.string.heard_now_read), style = MaterialTheme.typography.labelSmall,
                    color = accent)
                // The queue has a position button below each card. Keep its baseline independent of missing metadata.
                if (item.author.isNotBlank() || queueGrid) Text(item.author, modifier = metadata(item.authorAction),
                    style = if (list) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = if (list) 2 else 1, overflow = TextOverflow.Ellipsis)
                if (item.series.isNotBlank() || queueGrid) {
                    Row(metadata(item.seriesAction), verticalAlignment = Alignment.Bottom) {
                        Text(item.series, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelMedium,
                            color = accent, maxLines = if (queueGrid) 1 else 2, overflow = TextOverflow.Ellipsis)
                        if (item.series.isNotBlank() && item.volume.isNotBlank()) Text(" · " + item.volume, style = MaterialTheme.typography.labelMedium,
                            color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (list && item.category != "podcast" && item.category != "ebook" && item.narrator.isNotBlank()) {
                    Text(stringResource(R.string.shelf_narrator, item.narrator),
                        modifier = metadata(item.narratorAction), color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (item.caption.isNotBlank()) Text(item.caption, style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant)
            }
        }
        if (list) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AudilegeLayout.gutter)) {
            TileArt(item, covers, true, false, accent)
            description(Modifier.weight(1f))
        } else Column {
            TileArt(item, covers, false, alignMixed, accent)
            description(Modifier.fillMaxWidth().padding(bottom = 4.dp))
        }
    }
}

@Composable
private fun DetailHeader(
    square: Boolean, alternateArt: Boolean,
    artwork: @Composable (Modifier) -> Unit, metadata: @Composable (TextAlign) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Keep the format switch in place when changing between reading and listening.
        val width = (maxWidth * (if (square || alternateArt) .39f else .34f)).coerceIn(108.dp, 196.dp)
        val gap = AudilegeLayout.compactInset
        val stacked = maxWidth - width - gap < 164.dp * LocalDensity.current.fontScale
        val ratio = if (square) 1f else .70f
        val cover: @Composable () -> Unit = {
            Box(Modifier.width(if (stacked) 148.dp else width).aspectRatio(if (alternateArt) .82f else ratio),
                contentAlignment = Alignment.Center) {
                artwork(Modifier.aspectRatio(ratio))
            }
        }
        if (stacked) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap),
                horizontalAlignment = Alignment.CenterHorizontally) {
                cover()
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    metadata(TextAlign.Center)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gap)) {
                cover()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    metadata(TextAlign.Start)
                }
            }
        }
    }
}

@Composable
private fun DetailOptions(labels: List<String>, index: Int, enabled: Boolean, select: (Int) -> Unit) {
    val style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val widest = remember(labels, style, measurer) {
        labels.maxOf { measurer.measure(it, style, softWrap = false).size.width }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minimum = with(LocalDensity.current) { widest.toDp() + 8.dp }
        SelectionStrip(labels, index, columns = if (maxWidth - 6.dp >= minimum * labels.size) labels.size else 1,
            enabled = enabled, select = select)
    }
}

@Composable
private fun DetailAction(
    icon: Painter, title: String, enabled: Boolean, destructive: Boolean = false, hint: String? = null,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(AudilegeLayout.gutter), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = when {
            !enabled -> colors.onSurfaceVariant
            destructive -> colors.error
            else -> colors.primary
        })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailScreen(
    book: BookDetail, covers: CoverStore, prefs: SharedPreferences, busy: Boolean, problem: Int?, storageRevision: Int,
    close: () -> Unit, openCompanion: (CatalogEntry) -> Unit, browseAuthor: (String) -> Unit,
    openEpisodeTime: (ReaderTarget) -> Unit, retryEpisode: () -> Unit,
    browseSeries: (String) -> Unit, browseNarrator: (String) -> Unit, enqueue: (() -> Unit)?,
    toggleFinished: (() -> Unit)?, open: (Mode, Boolean, Int?, Boolean) -> Unit, download: () -> Unit, remove: () -> Unit,
) {
    val context = LocalContext.current
    val online = book.onlineBook
    val publication = book.publication
    val title = book.entry.title.ifBlank { publication?.title.orEmpty() }
    val author = book.entry.author.ifBlank { online?.detail?.author.orEmpty() }.ifBlank { publication?.author.orEmpty() }
    val podcast = book.entry.category == "podcast"
    val rawDescription = if (podcast) "" else online?.detail?.description.orEmpty().ifBlank { publication?.description.orEmpty() }
    val description = remember(rawDescription) { Html.fromHtml(rawDescription, Html.FROM_HTML_MODE_COMPACT).toString().trim() }
    val offline = remember(book.localFile, storageRevision) { book.localFile.isFile }
    val key = keyOf(book.localFile.absolutePath)
    val percent = shelfProgressPercent(prefs.getFloat("$key.shelfPercent", -1f).toDouble(),
        prefs.getLong("$key.shelfProgressAt", 0L), prefs.contains("$key.sync.pending"), book.entry)
    val naturalEnd = percent >= 100.0
    var chooseChapter by remember(book) { mutableStateOf(false) }
    val started = prefs.contains("$key.mode") || prefs.contains("$key.chapter")
    val sectionIndex = prefs.getInt("$key.chapter",0)
    val hasAudio = publication?.spine?.any { it.overlay.isNotBlank() } == true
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
            FolioBar(stringResource(if (podcast) R.string.episode_info else R.string.book_info), back = close, backEnabled = !busy)
            Column(Modifier.weight(1f).align(Alignment.CenterHorizontally)
                .widthIn(max = AudilegeLayout.contentWidth).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(AudilegeLayout.pageInset),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                val colors = MaterialTheme.colorScheme
                val square = audioOnly || showAudioArt
                val category = book.entry.category.ifBlank {
                    when {
                        audioOnly -> "audio"
                        hasAudio -> "audilege"
                        else -> ""
                    }
                }
                val format = when (category) {
                    "podcast" -> R.string.media_podcast
                    "audio" -> R.string.media_audio
                    "audilege" -> R.string.app
                    "ebook" -> R.string.media_ebook
                    else -> if (publication != null) R.string.shelf_plain else null
                }
                val accent = mediaAccent(category, choice)
                val alternateArt = book.companion != null || (hasAudio && !audioOnly && book.entry.category == "audilege")
                DetailHeader(square, alternateArt, artwork = { size ->
                    BookCover(title, covers, coverKey, coverSources, size, crop = square, category = category, mode = choice)
                }) { align ->
                    if (format != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(mediaIcon(category, choice)), null, Modifier.size(18.dp), tint = accent)
                            Text(stringResource(format), style = MaterialTheme.typography.labelLarge, color = accent)
                        }
                    }
                    Text(title, Modifier.semantics { heading() }, textAlign = align,
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    if (author.isNotBlank()) Text(author,
                        if (podcast) Modifier else Modifier.clickable(enabled = !busy, role = Role.Button) { browseAuthor(author) },
                        textAlign = align, style = MaterialTheme.typography.titleMedium,
                        color = if (podcast) colors.onSurfaceVariant else colors.primary)
                    if (series.isNotBlank()) Text(listOf(series, book.entry.volume).filter(String::isNotBlank).joinToString(" · "),
                        Modifier.clickable(enabled = !busy, role = Role.Button) { browseSeries(series) },
                        textAlign = align, color = colors.primary, style = MaterialTheme.typography.bodyMedium)
                    online?.detail?.pages?.takeIf { it > 0 }?.let {
                        Text(stringResource(R.string.shelf_pages, it), textAlign = align,
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    book.entry.narrator.ifBlank { online?.detail?.narrator.orEmpty() }
                        .split(';').map(String::trim).filter(String::isNotEmpty).forEach { name ->
                            Text(stringResource(R.string.shelf_narrator, name),
                                Modifier.clickable(enabled = !busy, role = Role.Button) { browseNarrator(name) },
                                textAlign = align, color = colors.primary, style = MaterialTheme.typography.bodySmall)
                        }
                }
                book.companion?.let { alternate ->
                    // Keep the formats in the same order when opening the other edition.
                    val current = if (audioOnly) 1 else 0
                    val formats = listOf(stringResource(R.string.media_ebook), stringResource(R.string.media_audio))
                    DetailOptions(formats, current, !busy) { if (it != current) openCompanion(alternate) }
                }
                if (publication != null) {
                    if (hasAudio && !audioOnly) {
                        val modes = listOf(Mode.Read, Mode.Listen, Mode.Follow)
                        val labels = listOf(stringResource(R.string.shelf_read), stringResource(R.string.shelf_listen),
                            stringResource(R.string.shelf_follow))
                        DetailOptions(labels, modes.indexOf(choice), !busy) { choice = modes[it] }
                    }
                    val chapter = sectionIndex.coerceIn(publication.spine.indices)
                    val label = publication.contents.firstOrNull { it.path == publication.spine[chapter].path }?.label
                    val inProgress = !book.entry.played && !naturalEnd && percent > 0.0
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(label?.takeIf(String::isNotBlank) ?: stringResource(R.string.shelf_section, chapter + 1, publication.spine.size),
                            style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (inProgress) ReadingProgress((percent / 100.0).toFloat(), accent)
                    }
                    Button(onClick = { open(choice, online == null || book.preferLocal, if (naturalEnd) 0 else null, started && !naturalEnd) },
                        enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp), shape = AudilegeLayout.controlShape) {
                        Icon(painterResource(modeIcon(choice)), null, Modifier.size(22.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(when {
                            naturalEnd -> when (choice) {
                                Mode.Listen -> R.string.restart_listen
                                Mode.Read -> R.string.restart_read
                                Mode.Follow -> R.string.restart_follow
                            }
                            // Server-only audio opens differently from a paused local session.
                            inProgress && !started && choice == Mode.Listen -> R.string.shelf_listen
                            else -> modeAction(choice, started || (inProgress && online != null && !book.preferLocal))
                        }), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                    }
                    if (naturalEnd && publication.spine.size > 1 && chooseChapter) {
                        AlertDialog(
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
                }
                val chooseSection = publication != null && naturalEnd && publication.spine.size > 1
                val canFollow = publication != null && audioOnly && online?.detail?.readAlongBookId != null
                val canDownload = book.entry.url.scheme != "file" && !book.notesOnly
                if (book.notesOnly) {
                    Text(stringResource(R.string.episode_cached_offline),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    OutlinedButton(onClick = retryEpisode, enabled = !busy) { Text(stringResource(R.string.retry)) }
                }
                if (chooseSection || canFollow || enqueue != null || toggleFinished != null || offline || canDownload) {
                    Surface(Modifier.fillMaxWidth(), shape = AudilegeLayout.cardShape, color = colors.surfaceContainer) {
                        Column(Modifier.padding(vertical = 4.dp)) {
                            if (chooseSection) {
                                DetailAction(painterResource(R.drawable.shelf_list), stringResource(R.string.restart_chapter), !busy) {
                                    chooseChapter = true
                                }
                            }
                            if (canFollow) {
                                DetailAction(painterResource(R.drawable.shelf_along), stringResource(R.string.shelf_follow), !busy) {
                                    open(Mode.Follow, false, null, false)
                                }
                            }
                            if (enqueue != null) {
                                DetailAction(painterResource(R.drawable.shelf_list), stringResource(R.string.queue_add), !busy,
                                    onClick = enqueue)
                            }
                            if (toggleFinished != null) {
                                val label = when {
                                    naturalEnd -> R.string.shelf_finished
                                    book.entry.played -> R.string.shelf_unmark_finished
                                    else -> R.string.shelf_mark_finished
                                }
                                DetailAction(rememberVectorPainter(Icons.Default.Check), stringResource(label),
                                    !busy && !naturalEnd, onClick = toggleFinished)
                            }
                            if (offline) {
                                val size = stringResource(R.string.shelf_offline_size, Formatter.formatFileSize(context, book.localFile.length()))
                                val canOpen = online != null && !book.preferLocal
                                if (canOpen) {
                                    DetailAction(painterResource(R.drawable.shelf_download), stringResource(R.string.offline_open),
                                        !busy, hint = size) {
                                        open(choice, true, if (naturalEnd) 0 else null, started && !naturalEnd)
                                    }
                                }
                                DetailAction(rememberVectorPainter(Icons.Default.Delete), stringResource(R.string.offline_remove),
                                    !busy, destructive = true, hint = if (canOpen) null else size) { confirm = true }
                            } else if (canDownload) {
                                DetailAction(painterResource(R.drawable.shelf_download), stringResource(R.string.offline_save),
                                    !busy, onClick = download)
                            }
                        }
                    }
                }
                if (podcast) {
                    EpisodeNotesSection(book, offline, busy, openEpisodeTime)
                } else if (description.isNotBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.about_book), Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleMedium)
                        Text(description, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, text = { AppVolumeFeedback(); Text(stringResource(R.string.offline_confirm)) },
        confirmButton = { TextButton(onClick = { confirm = false; remove() }) { Text(stringResource(R.string.offline_remove)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } })
}
