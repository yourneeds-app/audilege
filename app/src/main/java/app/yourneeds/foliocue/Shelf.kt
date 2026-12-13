package app.yourneeds.foliocue

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
import kotlin.math.roundToInt
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.InputStream

internal enum class ShelfTab(val label: Int, val icon: Int) {
    Home(R.string.shelf_start, R.drawable.shelf_start),
    Library(R.string.shelf_home, R.drawable.shelf_book),
    Discover(R.string.shelf_discover, R.drawable.shelf_discover),
    Downloads(R.string.downloads, R.drawable.shelf_download),
    Profile(R.string.shelf_profile, R.drawable.shelf_profile),
}

internal data class ShelfItem(val key: String, val title: String, val author: String,
    val cover: () -> InputStream?, val open: () -> Unit, val caption: String = "", val category: String = "", val added: Long? = null,
    val showKey: String = "", val showTitle: String = "", val series: String = "", val volume: String = "",
    val bookId: Long? = null, val companionId: Long? = null, val authorAction: (() -> Unit)? = null,
    val seriesAction: (() -> Unit)? = null, val narrator: String = "", val percent: Double = 0.0,
    val played: Boolean = false, val narratorAction: (() -> Unit)? = null, val resume: (() -> Unit)? = null,
    val coverKey: String = key, val shelfMode: Mode? = null, val modeAction: ((Mode) -> Unit)? = null, val otherFinished: Boolean = false) {
    val finished get() = played || percent >= 100.0
    val progressFraction: Float? get() =
        if (!finished && percent > 0.0) (percent / 100.0).toFloat() else null
}

internal data class QueueTitle(val id: Long, val title: String)

internal enum class ShelfStatus { All, Started, Finished }

internal fun shelfProgressPercent(local: Double, savedAt: Long, pending: Boolean, entry: CatalogEntry?): Double {
    val server = entry?.readingPercent
    if (local !in 0.0..100.0) return server ?: 0.0
    if (server == null || pending) return local
    // The catalog can still contain the position from before a successful playback sync.
    return if (savedAt > (entry.updated ?: 0L)) local else server
}

@Composable
private fun <T> ShelfFilterRows(options: List<Pair<T, Int>>, selected: T, select: (T) -> Unit) {
    val labels = options.map { stringResource(it.second) }
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val widest = remember(labels, style, measurer) {
        labels.maxOf { measurer.measure(it, style, softWrap = false).size.width }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 8.dp
        val inset = 4.dp
        val minimum = with(LocalDensity.current) { maxOf(98.dp * fontScale, widest.toDp() + inset * 2) }
        val columns = ((maxWidth + gap) / (minimum + gap)).toInt().coerceAtLeast(1)
        val perRow = when {
            options.size <= columns -> options.size
            columns >= 3 && options.size in 5..6 -> 3
            options.size == 3 -> 1
            else -> minOf(2, columns)
        }
        if (perRow == 1 && options.size == 3) {
            var expanded by remember { mutableStateOf(false) }
            val index = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
            Box {
                OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(labels[index] + " ▾")
                }
                DropdownMenu(expanded, { expanded = false }) {
                    options.forEachIndexed { at, option ->
                        DropdownMenuItem(text = { Text(labels[at]) }, onClick = {
                            expanded = false
                            select(option.first)
                        })
                    }
                }
            }
        } else Column {
            options.indices.chunked(perRow).forEach { row ->
                val cellWidth = (this@BoxWithConstraints.maxWidth - gap * (row.size - 1)) / row.size
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { index ->
                        val value = options[index].first
                        FilterChip(selected == value, { select(value) }, {
                            Text(labels[index], Modifier.requiredWidth((cellWidth - inset * 2).coerceAtLeast(1.dp)),
                                style = style, textAlign = TextAlign.Center)
                        }, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

internal fun readAlongShelfMode(category: String, filter: String): Mode? =
    if (category != "audilege") null else when (filter) {
        "ebook" -> Mode.Read
        "audio" -> Mode.Listen
        "audilege" -> Mode.Follow
        else -> null
    }

internal fun ShelfItem.matchesCategory(filter: String): Boolean =
    filter.isEmpty() || category == filter || readAlongShelfMode(category, filter) != null

internal fun matchesShelfAuthor(credit: String, selected: String): Boolean =
    selected.isBlank() || credit.trim().equals(selected.trim(), true) ||
        credit.split(',', ';').any { it.trim().equals(selected.trim(), true) }

internal fun groupedShelf(items: List<ShelfItem>, status: ShelfStatus): List<ShelfItem> {
    val ebooks = items.filter { it.category == "ebook" }.mapNotNull { it.bookId }.toSet()
    val companions = items.filter { it.category == "audio" && it.companionId in ebooks }.groupBy { it.companionId }
    return items.mapNotNull { item ->
        if (item.category == "audio" && item.companionId in ebooks) return@mapNotNull null
        val editions = if (item.category == "ebook") listOf(item) + companions[item.bookId].orEmpty() else listOf(item)
        val active = editions.firstOrNull { it.progressFraction != null }
        val finished = editions.firstOrNull { it.finished }
        when (status) {
            ShelfStatus.Started -> active
            ShelfStatus.Finished -> finished
            ShelfStatus.All -> when {
                active != null && finished != null -> active.copy(otherFinished = true)
                active != null -> active
                finished != null -> finished
                else -> item
            }
        }
    }
}

internal fun compareVolume(left: String, right: String, descending: Boolean): Int {
    fun number(text: String) = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf(Double::isFinite)
    val a = number(left)
    val b = number(right)
    return when {
        a == null -> if (b == null) 0 else 1
        b == null -> -1
        descending -> b.compareTo(a)
        else -> a.compareTo(b)
    }
}

internal class ShelfPositions {
    private val saved = object : LinkedHashMap<List<Any>, LazyGridState>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<List<Any>, LazyGridState>?) = size > 24
    }
    fun get(key: List<Any>) = saved.getOrPut(key) { LazyGridState() }
}

internal data class RecentBook(val item: ShelfItem, val mode: Mode, val chapter: String, val fraction: Float?,
                              val coverSources: List<() -> InputStream?> = listOf(item.cover), val remainingSeconds: Long? = null)

@Composable
internal fun ShelfTabs(tab: ShelfTab?, enabled: Boolean, onSelect: (ShelfTab) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        listOf(ShelfTab.Home, ShelfTab.Library, ShelfTab.Downloads).forEach { target ->
            NavigationBarItem(tab == target, { onSelect(target) }, enabled = enabled,
                icon = { Icon(painterResource(target.icon), null) }, label = {
                    Text(stringResource(target.label), maxLines = 2, style = MaterialTheme.typography.labelSmall)
                })
        }
    }
}

@Composable
internal fun ShelfRail(tab: ShelfTab, enabled: Boolean, onSelect: (ShelfTab) -> Unit) {
    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
        listOf(ShelfTab.Home, ShelfTab.Library, ShelfTab.Downloads).forEach { target ->
            NavigationRailItem(tab == target, { onSelect(target) }, enabled = enabled,
                icon = { Icon(painterResource(target.icon), null) },
                label = { Text(stringResource(target.label), style = MaterialTheme.typography.labelSmall) })
        }
    }
}

@Composable
private fun ContinueReading(books: List<RecentBook>, covers: CoverStore, enabled: Boolean) {
    val lead = books.first()
    val item = lead.item
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CoverTheme(covers, item.coverKey, lead.coverSources) {
            val accent = MaterialTheme.colorScheme.primary
            val base = lerp(accent, Color(0xff101d21), .68f)
            Surface(onClick = item.open, enabled = enabled, shape = AudilegeLayout.cardShape,
                color = base, contentColor = Color.White, modifier = Modifier.fillMaxWidth()) {
                BoxWithConstraints(Modifier.background(Brush.horizontalGradient(listOf(base, lerp(accent,Color(0xff14212c),.46f), accent))).padding(18.dp)) {
                    val artWidth = (maxWidth * .26f).coerceAtMost(120.dp)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val label = when (lead.mode) {
                                Mode.Read -> R.string.home_last_read
                                Mode.Listen -> R.string.home_last_listen
                                Mode.Follow -> R.string.home_last_follow
                            }
                            Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
                            Text(item.title, style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Serif)
                            if (item.showTitle.isNotBlank() || item.author.isNotBlank()) Text(item.showTitle.ifBlank { item.author }, style = MaterialTheme.typography.bodyMedium)
                            lead.fraction?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                color = Color.White, trackColor = Color.White.copy(alpha = .28f)) }
                            val location = listOfNotNull(lead.chapter.takeIf { it.isNotBlank() && item.category != "podcast" }, lead.percentLabel(), lead.remainingSeconds?.takeIf { lead.mode == Mode.Listen }?.let { stringResource(R.string.audio_book_remaining, clockLabel(it*1000)) }).joinToString(" · ")
                            if (location.isNotEmpty()) Text(location, style = MaterialTheme.typography.labelMedium)
                            Surface(modifier = Modifier.padding(top = 6.dp), shape = CircleShape, color = Color(0xffe6efe1), contentColor = Color(0xff1d332d)) {
                                Text(stringResource(modeAction(lead.mode,true)), Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        BookCover(item.title, covers, item.coverKey, lead.coverSources, Modifier.width(artWidth).aspectRatio(if (lead.mode == Mode.Listen || item.category == "podcast") 1f else .67f), crop = item.category == "podcast")
                    }
                }
            }
        }
        if (item.category == "audilege" && item.modeAction != null) Row {
            Mode.entries.filter { it != lead.mode }.forEach { mode ->
                TextButton(onClick = { item.modeAction.invoke(mode) }, enabled = enabled) { Text(stringResource(mode.label)) }
            }
        }
        if (books.size > 1) {
            Text(stringResource(R.string.home_started), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(books.drop(1).take(12)) { book ->
                    Surface(onClick = book.item.open, enabled = enabled, modifier = Modifier.width(184.dp),
                        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            BookCover(book.item.title, covers, book.item.coverKey, book.coverSources, Modifier.width(32.dp).aspectRatio(if (book.mode == Mode.Listen || book.item.category == "podcast") 1f else .67f), crop = book.item.category == "podcast")
                            Column {
                                Text(book.item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                                Text(listOfNotNull(stringResource(book.mode.label), book.percentLabel()).joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun RecentBook.percentLabel() = fraction?.let { "${(it * 100).roundToInt()} %" }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShelfContent(tab: ShelfTab, items: List<ShelfItem>, recent: List<RecentBook>, covers: CoverStore, busy: Boolean, loading: Boolean,
    sort: Int, setSort: (Int) -> Unit, category: String, setCategory: (String) -> Unit,
    list: Boolean, setList: (Boolean) -> Unit, openMenu: () -> Unit, more: (() -> Unit)?, seeAll: () -> Unit,
    header: @Composable () -> Unit, empty: @Composable () -> Unit, query: String, setQuery: (String) -> Unit,
    homeQueue: List<QueueTitle>, openQueue: () -> Unit,
    showKey: String, openPodcasts: (String) -> Unit, browseSeries: (String) -> Unit, seeSeries: () -> Unit, importEpub: () -> Unit,
    facetAuthor: String, facetSeries: String, facetNarrator: String, clearFacet: () -> Unit,
    positions: ShelfPositions, allowBack: Boolean, status: ShelfStatus, setStatus: (ShelfStatus) -> Unit, onRefresh: () -> Unit) {
    val canSearch = tab == ShelfTab.Home || tab == ShelfTab.Library
    var search by rememberSaveable(tab) { mutableStateOf(false) }
    var focusSearch by remember(tab) { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(focusSearch) {
        if (focusSearch) {
            searchFocus.requestFocus()
            keyboard?.show()
            focusSearch = false
        }
    }
    var sortMenu by remember { mutableStateOf(false) }
    val series = remember(items) { shelfSeries(items) }
    val scopeKey = listOf(tab, query, sort, category, showKey, facetAuthor, facetSeries, facetNarrator, status, list)
    val grid = remember(positions, scopeKey) { positions.get(scopeKey) }
    androidx.activity.compose.BackHandler(enabled = allowBack && !busy && (search || query.isNotEmpty())) {
        keyboard?.hide()
        search = false
        setQuery("")
    }
    val shows = remember(items) {
        items.filter { it.category == "podcast" }.sortedByDescending { it.added }
            .distinctBy { it.showKey }.sortedBy { it.showTitle.lowercase() }
    }
    val home = tab == ShelfTab.Home && query.isBlank() && !search
    val canFilter = tab == ShelfTab.Library || tab == ShelfTab.Discover
    val podcastView = canFilter && category == "podcast"
    val seriesView = canFilter && category == "series"
    val choices = if (podcastView) listOf(R.string.sort_new, R.string.sort_old, R.string.sort_az, R.string.sort_za, R.string.podcast_sort_show)
        else listOf(R.string.sort_new, R.string.sort_old, R.string.sort_az, R.string.sort_za, R.string.shelf_by_author) +
            if (facetSeries.isNotBlank()) listOf(R.string.band_up, R.string.band_down) else listOf(R.string.shelf_by_series)
    val filtering = query.isNotBlank() || (canFilter && category.isNotEmpty()) ||
        (tab == ShelfTab.Library && status != ShelfStatus.All) ||
        facetAuthor.isNotBlank() || facetSeries.isNotBlank() || facetNarrator.isNotBlank()
    val show = shows.firstOrNull { showKey.isNotEmpty() && it.showKey == showKey }
    val visible = remember(items, query, sort, category, tab, showKey, home, facetAuthor, facetSeries, facetNarrator, status) {
        val term = query.trim()
        val filtered = items.filter { (!canFilter || it.matchesCategory(category)) &&
            (!podcastView || showKey.isEmpty() || it.showKey == showKey) &&
            (!home || it.category != "podcast") &&
            matchesShelfAuthor(it.author, facetAuthor) &&
            (facetSeries.isEmpty() || it.series.equals(facetSeries, true)) &&
            (facetNarrator.isEmpty() || it.narrator.split(';').any { name -> name.trim().equals(facetNarrator, true) }) &&
            (it.title.contains(term, true) || it.author.contains(term, true) || it.showTitle.contains(term, true) ||
                it.narrator.contains(term, true) || it.series.contains(term, true)) }
        val alphabet = compareBy<ShelfItem, String>(String.CASE_INSENSITIVE_ORDER) { it.title }
        val grouped = groupedShelf(filtered, if (tab == ShelfTab.Library) status else ShelfStatus.All)
        val ordering = when (if (home) 0 else sort) {
            0 -> compareByDescending<ShelfItem> { it.added }.then(alphabet)
            1 -> compareBy<ShelfItem> { it.added == null }.thenBy { it.added }.then(alphabet)
            3 -> alphabet.reversed()
            4 -> compareBy<ShelfItem> { (if (it.category == "podcast") it.showTitle.ifBlank { it.author } else it.author).isBlank() }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { if (it.category == "podcast") it.showTitle.ifBlank { it.author } else it.author }
                .then(compareByDescending { if (it.category == "podcast") it.added else null }).then(alphabet)
            5, 6 -> if (facetSeries.isNotBlank()) Comparator<ShelfItem> { left, right ->
                compareVolume(left.volume, right.volume, sort == 6)
            }.then(alphabet) else compareBy<ShelfItem> { it.series.isBlank() }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.series }
                .thenBy { it.volume.replace(',', '.').toDoubleOrNull() ?: Double.MAX_VALUE }.then(alphabet)
            else -> alphabet
        }
        grouped.sortedWith(ordering)
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().displayCutoutPadding()) {
        FolioBar(stringResource(if (tab == ShelfTab.Discover) R.string.shelf_categories else tab.label), openMenu, brand = tab == ShelfTab.Home) {
            if (tab == ShelfTab.Library) IconButton(onClick = importEpub, enabled = !busy) {
                Icon(painterResource(R.drawable.menu_upload), stringResource(R.string.import_epub))
            }
            if (!home && !seriesView) Box {
                TextButton(onClick = { sortMenu = true }) { Text(stringResource(R.string.shelf_sort)) }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    choices.forEachIndexed { index, label -> DropdownMenuItem(text = { Text(stringResource(label)) },
                        leadingIcon = { if (index == sort) Text("✓") },
                        onClick = { setSort(index); sortMenu = false }) }
                }
            }
            if (canSearch) {
                val searchOpen = search || query.isNotEmpty()
                IconButton(onClick = {
                    search = !searchOpen
                    if (search) focusSearch = true
                    else {
                        keyboard?.hide()
                        setQuery("")
                    }
                }) {
                    Icon(if (searchOpen) Icons.Default.Close else Icons.Default.Search,
                        stringResource(if (searchOpen) R.string.shelf_close_search else R.string.shelf_search))
                }
            }
        }
        if (canSearch && (search || query.isNotEmpty())) OutlinedTextField(query, setQuery, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = AudilegeLayout.pageInset).focusRequester(searchFocus),
            label = { Text(stringResource(R.string.shelf_filter)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            trailingIcon = if (query.isEmpty()) null else {
                { IconButton(onClick = { setQuery(""); focusSearch = true }) {
                    Icon(Icons.Default.Close, stringResource(R.string.shelf_clear_search))
                } }
            })
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = when {
                home -> GridCells.Fixed(3)
                list && !seriesView -> GridCells.Fixed(1)
                maxWidth < 360.dp -> GridCells.Fixed(2)
                maxWidth < 520.dp -> GridCells.Fixed(3)
                else -> GridCells.Adaptive(136.dp)
            }
            PullToRefreshBox(isRefreshing = loading, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            LazyVerticalGrid(columns, state = grid, contentPadding = PaddingValues(start = AudilegeLayout.pageInset, end = AudilegeLayout.pageInset, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) { header() }
                if (canFilter && (category.isNotEmpty() || items.any { it.category.isNotEmpty() })) item(span = { GridItemSpan(maxLineSpan) }) {
                    val categories = listOf("" to R.string.shelf_all_media, "audilege" to R.string.app,
                        "ebook" to R.string.shelf_ebooks, "audio" to R.string.shelf_audio_category,
                        "podcast" to R.string.shelf_podcasts, "series" to R.string.home_series).filter { (value, _) ->
                        value.isEmpty() || value == category || (value == "series" && series.isNotEmpty()) || items.any { it.matchesCategory(value) }
                    }
                    ShelfFilterRows(categories, category, setCategory)
                }
                if (tab == ShelfTab.Library && !seriesView) item(span = { GridItemSpan(maxLineSpan) }) {
                    ShelfFilterRows(listOf(ShelfStatus.All to R.string.shelf_all_status,
                        ShelfStatus.Started to R.string.shelf_started,
                        ShelfStatus.Finished to R.string.shelf_finished), status, setStatus)
                }
                if (facetAuthor.isNotEmpty() || facetSeries.isNotEmpty() || facetNarrator.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    InputChip(true, clearFacet, { Text(facetSeries.ifEmpty { facetAuthor.ifEmpty { facetNarrator } }) },
                        trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.close)) })
                }
                if (home && recent.isNotEmpty()) item(key = "home:continue", span = { GridItemSpan(maxLineSpan) }) {
                    ContinueReading(recent, covers, !busy)
                }
                val recentIds = recent.mapNotNull { it.item.bookId }.toSet()
                val preview = homeQueue.filterNot { it.id == recent.firstOrNull()?.item?.bookId }.take(3)
                if (home && preview.isNotEmpty()) item(key = "home:queue", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.queue_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = openQueue) { Text(stringResource(R.string.shelf_see_all)) }
                        }
                        preview.forEach { row ->
                            val entry = items.firstOrNull { it.bookId == row.id }
                            val tile = entry ?: ShelfItem("queue:${row.id}", row.title, "", { null }, openQueue)
                            LibraryTile(tile, covers, list = true, enabled = !busy, open = tile.resume ?: tile.open)
                        }
                    }
                }
                val excluded = recentIds + preview.map { it.id }
                val continuingSeries = if (home) series.filter { it.next != null && it.next?.bookId !in excluded }.take(6) else emptyList()
                if (continuingSeries.isNotEmpty()) item(key = "home:series", span = { GridItemSpan(maxLineSpan) }) {
                    ContinueSeriesRow(continuingSeries, covers, !busy, seeSeries)
                }
                if (seriesView) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(R.string.home_series), Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    val matches = series.filter { it.name.contains(query.trim(), ignoreCase = true) }
                    items(matches, key = { it.name }) { row ->
                        SeriesTile(row, covers, !busy, Modifier.fillMaxWidth()) { browseSeries(row.name) }
                    }
                    if (matches.isEmpty() && !busy && !loading) item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(R.string.shelf_no_results), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val freshEpisodes = if (home) items.filter { it.category=="podcast" && !it.played && it.percent<100 && it.bookId !in excluded }
                    .sortedByDescending { it.added }.distinctBy { it.showKey }.take(3) else emptyList()
                if ((!home || freshEpisodes.isNotEmpty()) && (home || podcastView) && query.isBlank() && shows.isNotEmpty() && show == null)
                    item(key = "podcast:shows", span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(if (home) R.string.home_podcasts else R.string.shelf_podcasts), Modifier.weight(1f).semantics { heading() },
                                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                if (!podcastView) TextButton(onClick = { openPodcasts("") }) { Text(stringResource(R.string.shelf_see_all)) }
                            }
                            if (home) freshEpisodes.forEach { episode ->
                                Surface(onClick = episode.resume ?: episode.open, enabled = !busy,
                                    shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        BookCover(episode.showTitle, covers, episode.coverKey, episode.cover, Modifier.size(52.dp), crop = true)
                                        Column(Modifier.weight(1f)) {
                                            Text(episode.title, style = MaterialTheme.typography.titleSmall)
                                            Text(episode.showTitle.ifBlank { episode.author }, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            } else LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(shows, key = { it.key }) { episode ->
                                    Box(Modifier.width(106.dp)) {
                                        LibraryTile(episode.copy(title = episode.showTitle.ifBlank { episode.author },
                                            author = "", caption = "", played = false, percent = 0.0), covers, false, !busy) { openPodcasts(episode.showKey) }
                                    }
                                }
                            }
                        }
                    }
                if (!seriesView && (!home || visible.isNotEmpty())) item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (podcastView) show?.showTitle ?: stringResource(R.string.shelf_episodes)
                            else stringResource(if (home) R.string.home_new else if (tab == ShelfTab.Downloads) R.string.local else R.string.shelf_mine),
                            Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (home && items.isNotEmpty()) TextButton(onClick = seeAll) { Text(stringResource(R.string.shelf_see_all)) }
                        if (!home) IconButton(onClick = { setList(!list) }) { Icon(painterResource(if (list) R.drawable.shelf_grid else R.drawable.shelf_list),
                            stringResource(if (list) R.string.shelf_grid else R.string.shelf_list)) }
                    }
                }
                if (!seriesView) items(if (home) visible.filterNot { it.bookId in excluded || it.title == recent.firstOrNull()?.item?.title }.take(3) else visible, key = { it.key }) { book ->
                    LibraryTile(book, covers, list && !home, !busy, book.open)
                }
                if (visible.isEmpty() && !seriesView && !busy && !loading && (!home || shows.isEmpty())) item(span = { GridItemSpan(maxLineSpan) }) {
                    if (filtering) Column {
                        Text(stringResource(R.string.shelf_no_results), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = {
                            setQuery("")
                            if (canFilter) setCategory("")
                            if (tab == ShelfTab.Library) setStatus(ShelfStatus.All)
                            clearFacet()
                        }) { Text(stringResource(R.string.shelf_reset_filters)) }
                    } else empty()
                }
                if (more != null && !home) item(span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedButton(onClick = more, enabled = !busy) {
                        Text(stringResource(if (query.isBlank()) R.string.more else R.string.shelf_more_hits))
                    }
                }
            }
            }
        }
    }
}
