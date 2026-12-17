package app.yourneeds.foliocue

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

internal fun clockLabel(ms: Long): String {
    val seconds = ms / 1000
    return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

@Composable
internal fun PlayerTheme(mode: Mode, colors: ColorScheme, book: Publication, online: OnlineBook?, file: File,
                        covers: CoverStore, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors) {
        if (mode == Mode.Listen) CoverTheme(covers, listeningCoverKey(file, book, online), listeningCoverSources(book, online), content)
        else content()
    }
}

// A read-along edition keeps its colour even when opened in listen-only mode.
private fun playbackCategory(book: Publication, online: OnlineBook?, podcast: Boolean) = when {
    podcast || online?.detail?.podcast == true || online?.detail?.category == "podcast" -> "podcast"
    book.audioOnly || online?.detail?.audioOnly == true -> "audio"
    else -> "audilege"
}

/** Leave the reading viewport and its pagination alone. Only audio uses split panes. */
@Composable
internal fun ColumnScope.ReaderPanel(
    mode: Mode, book: Publication, online: OnlineBook?, file: File, covers: CoverStore, chapter: Int,
    podcast: Boolean, speed: Float, onSpeed: () -> Unit, controls: @Composable ColumnScope.(compact: Boolean) -> Unit,
) {
    if (mode != Mode.Listen) {
        controls(false)
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
        val split = maxWidth >= 600.dp && maxWidth > maxHeight * 1.15f
        val compact = split && maxHeight < 260.dp
        val artwork: @Composable (Modifier) -> Unit = { modifier ->
            ListeningArtwork(book, online, file, covers, chapter, modifier, podcast)
        }
        val dock: @Composable ColumnScope.() -> Unit = {
            controls(compact)
            if (!compact) PlaybackOptions(speed, onSpeed)
        }
        // Keep controls reachable even if a sync warning and enlarged text need extra room.
        val scroll = rememberScrollState()
        if (split) {
            Row(Modifier.widthIn(max = 1120.dp).fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(.47f).fillMaxHeight()) {
                    artwork(Modifier.weight(1f).fillMaxWidth())
                    if (compact) PlaybackOptions(speed, onSpeed)
                }
                Column(Modifier.weight(.53f).verticalScroll(scroll), content = dock)
            }
        } else {
            val dockLimit = maxHeight * .68f
            Column(Modifier.fillMaxSize()) {
                artwork(Modifier.weight(1f).fillMaxWidth())
                Column(Modifier.fillMaxWidth().heightIn(max = dockLimit).verticalScroll(scroll), content = dock)
            }
        }
    }
}

@Composable
private fun ListeningArtwork(
    book: Publication, online: OnlineBook?, file: File, covers: CoverStore, chapter: Int, modifier: Modifier, podcast: Boolean,
) {
    val accent = MaterialTheme.colorScheme.primary
    BoxWithConstraints(modifier.drawBehind {
        drawRect(Brush.radialGradient(listOf(accent.copy(alpha = .25f), Color.Transparent),
            center = Offset(size.width * .5f, size.height * .40f), radius = size.minDimension.coerceAtLeast(1f) * .72f))
    }, contentAlignment = Alignment.Center) {
        val chapterLabel = book.chapterTitle(chapter) ?: stringResource(R.string.audio_chapter, chapter + 1)
        val showChapter = !chapterLabel.equals(book.title, ignoreCase = true)
        val compact = maxHeight < 280.dp
        val sideBySide = maxHeight < 210.dp && maxWidth >= 250.dp
        val cover: @Composable (Modifier) -> Unit = { bounds ->
            val category = playbackCategory(book, online, podcast)
            BookCover(book.title, covers, listeningCoverKey(file, book, online), listeningCoverSources(book, online),
                bounds.aspectRatio(1f).shadow(10.dp, AudilegeLayout.coverShape), crop = category == "podcast", category = category)
        }
        val caption: @Composable (Modifier) -> Unit = { bounds ->
            val align = if (sideBySide) TextAlign.Start else TextAlign.Center
            Column(bounds.verticalScroll(rememberScrollState()),
                horizontalAlignment = if (sideBySide) Alignment.Start else Alignment.CenterHorizontally) {
                Text(book.title, style = when {
                    sideBySide -> MaterialTheme.typography.titleMedium
                    compact -> MaterialTheme.typography.titleLarge
                    else -> MaterialTheme.typography.headlineSmall
                },
                    fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textAlign = align, modifier = Modifier.semantics { heading() })
                if (showChapter) {
                    Text(chapterLabel, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, color = accent, textAlign = align)
                }
                ListenOutputStatus()
            }
        }
        if (sideBySide) {
            val widthLimit = maxWidth * .40f
            Row(Modifier.fillMaxSize().padding(start = AudilegeLayout.pageInset, top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                cover(Modifier.widthIn(max = widthLimit))
                caption(Modifier.weight(1f))
            }
        } else {
            val widthLimit = minOf(maxWidth * .84f, 420.dp)
            val captionLimit = maxHeight * .70f
            Column(Modifier.widthIn(max = AudilegeLayout.contentWidth).fillMaxSize()
                .padding(horizontal = AudilegeLayout.pageInset, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                // Reserve the actual caption height before sizing the square cover.
                cover(Modifier.weight(1f, fill = false).widthIn(max = widthLimit))
                caption(Modifier.heightIn(max = captionLimit).padding(top = if (compact) 8.dp else 18.dp))
            }
        }
    }
}

@Composable
private fun PlayControl(playing: Boolean, loading: Boolean, enabled: Boolean, large: Boolean, onClick: () -> Unit,
                        tint: Color? = null) {
    val label = stringResource(if (playing) R.string.pause else R.string.play)
    FilledIconButton(onClick = onClick, enabled = enabled, shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = tint ?: MaterialTheme.colorScheme.primary,
            contentColor = tint?.let(::contrastingInk) ?: MaterialTheme.colorScheme.onPrimary),
        modifier = Modifier.size(if (large) 68.dp else 48.dp).semantics { contentDescription = label }) {
        val ink = LocalContentColor.current
        if (loading) CircularProgressIndicator(Modifier.size(22.dp),color = ink,strokeWidth = 2.dp)
        else if (playing) Canvas(Modifier.size(if (large) 26.dp else 21.dp)) {
            drawLine(ink, Offset(size.width * .3f,size.height * .13f), Offset(size.width * .3f,size.height * .87f),size.width * .2f)
            drawLine(ink, Offset(size.width * .7f,size.height * .13f), Offset(size.width * .7f,size.height * .87f),size.width * .2f)
        } else Icon(Icons.Filled.PlayArrow,contentDescription = null,modifier = Modifier.size(if (large) 36.dp else 28.dp))
    }
}

@Composable
private fun ChapterButton(previous: Boolean, enabled: Boolean, click: () -> Unit, page: Boolean = false) {
    val label = stringResource(if (page && previous) R.string.reader_previous_page else if (page) R.string.reader_next_page
        else if (previous) R.string.chapter_previous else R.string.chapter_next)
    IconButton(onClick = click, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        val ink = LocalContentColor.current
        Canvas(Modifier.size(21.dp)) {
            fun x(frac: Float) = size.width * (if (previous) 1f-frac else frac)
            if (page) {
                val tip = Offset(x(.65f),size.height * .5f)
                drawLine(ink, Offset(x(.30f),size.height * .16f), tip, size.width * .11f, StrokeCap.Round)
                drawLine(ink, tip, Offset(x(.30f),size.height * .84f), size.width * .11f, StrokeCap.Round)
                return@Canvas
            }
            val play = Path().apply {
                moveTo(x(.1f),size.height*.10f); lineTo(x(.75f),size.height*.50f)
                lineTo(x(.1f),size.height*.90f); close()
            }
            drawPath(play, ink)
            drawLine(ink, Offset(x(.86f),size.height*.1f), Offset(x(.86f),size.height*.9f),size.width*.14f)
        }
    }
}

@Composable
private fun SkipButton(back: Boolean, enabled: Boolean) {
    val player = AudilegePlayback
    val label = stringResource(if (back) R.string.audio_skip_back else R.string.audio_skip_forward,player.skipSeconds)
    IconButton(onClick = { player.skip(if (back) -1 else 1) }, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(32.dp).clearAndSetSemantics { }) {
            val ink = LocalContentColor.current
            Canvas(Modifier.matchParentSize()) {
                scale(scaleX = if (back) 1f else -1f, scaleY = 1f) {
                    val d = size.minDimension
                    drawArc(ink, 135f, -225f, useCenter = false,
                        topLeft = Offset(.12f * d, .14f * d), size = Size(.76f * d, .76f * d),
                        style = Stroke(width = .063f * d, cap = StrokeCap.Round))
                    drawPath(Path().apply {
                        moveTo(.33f * d, .14f * d)
                        lineTo(.54f * d, .01f * d)
                        lineTo(.54f * d, .27f * d)
                        close()
                    }, ink)
                }
            }
            // These digits form part of the icon. TalkBack announces the full duration on the button.
            val digitSize = with(LocalDensity.current) { 11.dp.toSp() }
            Text(player.skipSeconds.toString(), Modifier.padding(top = 2.dp), maxLines = 1,
                style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                fontSize = digitSize, lineHeight = digitSize)
        }
    }
}

@Composable
private fun PlaybackLine(modifier: Modifier, color: Color, fraction: () -> Float?) {
    Canvas(modifier) {
        val amount = fraction()?.coerceIn(0f, 1f) ?: return@Canvas
        val radius = size.height / 2f
        val rtl = layoutDirection == LayoutDirection.Rtl
        val from = Offset(if (rtl) size.width else 0f, radius)
        val to = Offset(if (rtl) 0f else size.width, radius)
        drawLine(color.copy(alpha = .21f), from, to, size.height, StrokeCap.Round)
        if (amount > 0) drawLine(color, from, Offset(from.x + (to.x - from.x) * amount, radius), size.height, StrokeCap.Round)
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ReaderDock(
    mode: Mode, chapter: Int, hasPrevious: Boolean, hasNext: Boolean, progress: TrackProgress?,
    previewDurationMs: Int, speed: Float,
    playing: Boolean, loading: Boolean, audioAvailable: Boolean, onPrevious: () -> Unit,
    onNext: () -> Unit, onContents: () -> Unit, onPlay: () -> Unit, previewPositionMs: Int = 0,
    onRepeat: (() -> Unit)? = null,
    pages: Pair<Int, Int>? = null, audioAfterChapterMs: Long? = null, onUndoJump: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Surface(color = if (mode == Mode.Listen) Color.Transparent else colors.surfaceContainer, contentColor = colors.onSurface,
        modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = AudilegeLayout.contentWidth).fillMaxWidth()
                .padding(horizontal = AudilegeLayout.pageInset)
                .padding(top = 6.dp, bottom = if (mode == Mode.Listen && !compact) 0.dp else 6.dp)) {
                if (mode == Mode.Listen) {
                    var drag by remember(chapter) { mutableStateOf<Float?>(null) }
                    val duration = progress?.durationMs ?: previewDurationMs
                    val position = drag?.roundToInt() ?: progress?.elapsedMs ?: previewPositionMs
                    val remaining = (duration - position).coerceAtLeast(0)
                    val remainingAtSpeed = (remaining / speed.toDouble()).toLong()
                    val label = stringResource(R.string.track_progress)
                    val seekable = progress != null && duration > 0 && !loading
                    val sliderColor = if (seekable) colors.primary else colors.onSurfaceVariant.copy(alpha = .46f)
                    val transport: @Composable () -> Unit = {
                        Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 0.dp else 10.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                            SkipButton(true, progress != null && !loading)
                            ChapterButton(true, hasPrevious, onPrevious)
                            PlayControl(playing, loading, audioAvailable, !compact, onPlay)
                            ChapterButton(false, hasNext, onNext)
                            SkipButton(false, progress != null && !loading)
                        }
                    }
                    // Landscape phones may only leave 130 dp between the app bars.
                    if (compact) transport()
                    Slider(value = position.toFloat().coerceIn(0f,duration.toFloat()), onValueChange = { drag = it },
                        onValueChangeFinished = { drag?.let { AudilegePlayback.seekTo(it.roundToInt()) }; drag = null },
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                        valueRange = 0f..duration.coerceAtLeast(1).toFloat(), enabled = seekable,
                        thumb = {
                            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                                Spacer(Modifier.size(if (drag == null) 16.dp else 20.dp).background(sliderColor, CircleShape))
                            }
                        },
                        track = { state ->
                            PlaybackLine(Modifier.fillMaxWidth().height(5.dp), sliderColor) {
                                state.value / duration.coerceAtLeast(1)
                            }
                        })
                    val timeStyle = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(if (duration > 0) clockLabel(position.toLong()) else "–:––", Modifier.padding(end = 8.dp),
                            color = colors.primary, fontWeight = FontWeight.Bold, style = timeStyle)
                        Text(if (duration > 0) stringResource(R.string.audio_chapter_remaining, clockLabel(remainingAtSpeed))
                            else "–:––", style = timeStyle, color = colors.onSurfaceVariant)
                    }
                    if ((audioAfterChapterMs != null && duration > 0) || onUndoJump != null) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            if (audioAfterChapterMs != null && duration > 0) {
                                val bookRemaining = ((audioAfterChapterMs + remaining) / speed.toDouble()).toLong()
                                Text(stringResource(R.string.audio_book_remaining, clockLabel(bookRemaining)),
                                    Modifier.align(Alignment.CenterVertically).padding(end = 8.dp), style = timeStyle)
                            } else Spacer(Modifier.weight(1f))
                            if (onUndoJump != null) TextButton(onClick = onUndoJump, contentPadding = PaddingValues(horizontal = 4.dp)) {
                                Text(stringResource(R.string.audio_undo_jump), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    if (!compact) transport()
                } else {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        ChapterButton(true,hasPrevious,onPrevious, page = pages != null)
                        if (mode == Mode.Follow) {
                            if (onRepeat != null) {
                                IconButton(onClick = onRepeat, enabled = audioAvailable) {
                                    Icon(Icons.Default.Refresh, stringResource(R.string.audio_repeat))
                                }
                            } else Spacer(Modifier.width(48.dp))
                        }
                        TextButton(onClick = onContents, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text(if (pages == null) stringResource(R.string.audio_chapter,chapter + 1)
                                else stringResource(R.string.reader_page_status, chapter + 1, pages.first + 1, pages.second),
                                textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
                        }
                        if (mode == Mode.Follow) PlayControl(playing,loading,audioAvailable,false,onPlay)
                        ChapterButton(false,hasNext,onNext, page = pages != null)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaybackOptions(speed: Float, onSpeed: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(bottom = 6.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = AudilegeLayout.contentWidth).fillMaxWidth()
            .padding(horizontal = AudilegeLayout.pageInset).height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val tempo = java.text.NumberFormat.getNumberInstance().apply {
                minimumFractionDigits = 1
                maximumFractionDigits = 2
            }.format(speed) + "×"
            PlaybackSetting(stringResource(R.string.speed), tempo, Modifier.weight(1f).fillMaxHeight(), onSpeed)
            SleepTimer(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun PlaybackSetting(title: String, value: String, modifier: Modifier, click: () -> Unit) {
    Surface(onClick = click, modifier = modifier, shape = AudilegeLayout.controlShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center)
            Text(value, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun SleepTimer(modifier: Modifier) {
    val player = AudilegePlayback
    var menu by remember { mutableStateOf(false) }
    val deadline = player.sleepUntil
    val mins by produceState(0,deadline) {
        while (deadline > 0L) {
            value = ((deadline-SystemClock.elapsedRealtime()+59_999L)/60_000L).coerceAtLeast(0).toInt()
            delay(1000)
        }
    }
    val status = when {
        player.sleepEndChapter -> stringResource(R.string.audio_chapter_end)
        deadline > 0 -> stringResource(R.string.audio_minutes,mins)
        else -> stringResource(R.string.audio_off)
    }
    Box(modifier, propagateMinConstraints = true) {
        PlaybackSetting(stringResource(R.string.audio_timer),status,Modifier.fillMaxWidth()) { menu = true }
        DropdownMenu(expanded = menu,onDismissRequest = { menu = false }, modifier = Modifier.appVolumeKeys()) {
            AppVolumeFeedback()
            listOf(0,5,15,30,45,60,-1).forEach { choice ->
                DropdownMenuItem(text = { Text(when (choice) {
                    0 -> stringResource(R.string.audio_off)
                    -1 -> stringResource(R.string.audio_chapter_end)
                    else -> stringResource(R.string.audio_minutes,choice)
                }) },onClick = { player.sleep(choice); menu = false })
            }
        }
    }
}

@Composable
internal fun MiniPlayer(covers: CoverStore, prefs: android.content.SharedPreferences, onQueue: (() -> Unit)?, onOpen: (OpenBook) -> Unit) {
    val player = AudilegePlayback
    val book = player.activeBook ?: return
    val category = playbackCategory(book.publication, book.online, OfflineBooks.isPodcast(prefs, book.file))
    val accent = mediaAccent(category)
    val openLabel = stringResource(R.string.audio_open)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = AudilegeLayout.pageInset, vertical = 4.dp), contentAlignment = Alignment.Center) {
        val buttonSpace = if (onQueue != null) 144.dp else 96.dp
        val compact = maxWidth < buttonSpace + 64.dp + 100.dp * LocalDensity.current.fontScale
        val title: @Composable () -> Unit = {
            Text(book.publication.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Surface(modifier = Modifier.widthIn(max = AudilegeLayout.contentWidth).fillMaxWidth(),
            color = mediaTint(category), contentColor = MaterialTheme.colorScheme.onSurface, shape = AudilegeLayout.cardShape) {
            Column(Modifier.fillMaxWidth().clickable(onClickLabel = openLabel) { onOpen(book) }
                .padding(horizontal = 8.dp, vertical = 6.dp)) {
                if (compact) Box(Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) { title() }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BookCover("", covers, listeningCoverKey(book.file, book.publication, book.online),
                            listeningCoverSources(book.publication, book.online), Modifier.size(40.dp), crop = category == "podcast", category = category)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                            if (!compact) title()
                            MiniPlayerProgress(book, compact, accent)
                        }
                    }
                    if (onQueue != null) IconButton(onClick = onQueue) {
                        Icon(androidx.compose.ui.res.painterResource(R.drawable.shelf_list), stringResource(R.string.queue_title))
                    }
                    PlayControl(player.playing, player.loading, true, false, player::toggle, tint = accent)
                    IconButton(onClick = player::stop) { Icon(Icons.Default.Close, stringResource(R.string.close)) }
                }
                // Observe the existing playback clock only in the draw phase.
                PlaybackLine(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp).height(3.dp), accent) {
                    val progress = player.progress
                    if (progress != null && progress.durationMs > 0) progress.elapsedMs.toFloat() / progress.durationMs else null
                }
            }
        }
    }
}

@Composable
private fun MiniPlayerProgress(book: OpenBook, compact: Boolean, accent: Color) {
    val player = AudilegePlayback
    val chapter = book.publication.chapterTitle(player.chapter)
        ?: stringResource(R.string.audio_chapter, player.chapter + 1)
    val second by remember { derivedStateOf { player.progress?.elapsedMs?.div(1000) } }
    val chapterLabel: @Composable (Modifier) -> Unit = { modifier ->
        if (!chapter.equals(book.publication.title, ignoreCase = true)) {
            Text(chapter, modifier, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val time: @Composable () -> Unit = {
        second?.let {
            Text(clockLabel(it * 1000L), style = MaterialTheme.typography.labelMedium, color = accent,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    if (compact) {
        Column {
            chapterLabel(Modifier)
            time()
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            chapterLabel(Modifier.weight(1f, fill = false))
            time()
        }
    }
}
