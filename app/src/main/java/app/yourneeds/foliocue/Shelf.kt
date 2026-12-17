package app.yourneeds.foliocue

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.sp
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
private fun StatusFilters(selected: ShelfStatus, select: (ShelfStatus) -> Unit) {
    val labels = listOf(R.string.shelf_all_status, R.string.shelf_started, R.string.shelf_finished)
        .map { stringResource(it) }
    val style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val longest = remember(labels, style, measurer) {
        labels.maxOf { measurer.measure(it, style, softWrap = false).size.width }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = with(LocalDensity.current) { longest.toDp() }
        if (width + 8.dp <= (maxWidth - 6.dp) / labels.size) {
            SelectionStrip(labels, selected.ordinal) { select(ShelfStatus.entries[it]) }
        } else {
            var expanded by remember { mutableStateOf(false) }
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = AudilegeLayout.controlShape) {
                Text(labels[selected.ordinal], Modifier.weight(1f))
                Icon(Icons.Default.ArrowDropDown, null)
            }
            DropdownMenu(expanded, { expanded = false }) {
                labels.forEachIndexed { index, label ->
                    DropdownMenuItem(text = { Text(label) },
                        leadingIcon = { if (index == selected.ordinal) Icon(Icons.Default.Check, null) },
                        onClick = { select(ShelfStatus.entries[index]); expanded = false })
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
    val palette = MaterialTheme.colorScheme
    val tabs = listOf(ShelfTab.Home, ShelfTab.Library, ShelfTab.Downloads)
    if (LocalShortWindow.current) {
        Row(Modifier.fillMaxWidth().background(palette.surfaceContainerLow).navigationBarsPadding()
            .displayCutoutPadding().selectableGroup()) {
            tabs.forEach { target ->
                val selected = tab == target
                Box(Modifier.weight(1f).height(48.dp)
                    .selectable(selected, enabled = enabled, role = Role.Tab, onClick = { onSelect(target) }),
                    contentAlignment = Alignment.Center) {
                    Icon(painterResource(target.icon), stringResource(target.label),
                        Modifier.background(if (selected) palette.primaryContainer else Color.Transparent, CircleShape)
                            .padding(horizontal = 18.dp, vertical = 6.dp).size(24.dp),
                        tint = if (selected) palette.primary else palette.onSurfaceVariant)
                }
            }
        }
        return
    }
    NavigationBar(containerColor = palette.surfaceContainerLow, tonalElevation = 0.dp) {
        tabs.forEach { target ->
            NavigationBarItem(tab == target, { onSelect(target) }, enabled = enabled,
                colors = NavigationBarItemDefaults.colors(selectedIconColor = palette.primary,
                    selectedTextColor = palette.primary, indicatorColor = palette.primaryContainer),
                icon = { Icon(painterResource(target.icon), null) }, label = {
                    Text(stringResource(target.label), maxLines = 2, style = MaterialTheme.typography.labelMedium)
                })
        }
    }
}

@Composable
internal fun ShelfRail(tab: ShelfTab, enabled: Boolean, onSelect: (ShelfTab) -> Unit) {
    val palette = MaterialTheme.colorScheme
    NavigationRail(containerColor = palette.surfaceContainerLow) {
        listOf(ShelfTab.Home, ShelfTab.Library, ShelfTab.Downloads).forEach { target ->
            NavigationRailItem(tab == target, { onSelect(target) }, enabled = enabled,
                colors = NavigationRailItemDefaults.colors(selectedIconColor = palette.primary,
                    selectedTextColor = palette.primary, indicatorColor = palette.primaryContainer),
                icon = { Icon(painterResource(target.icon), null) },
                label = { Text(stringResource(target.label), style = MaterialTheme.typography.labelSmall) })
        }
    }
}

@Composable
private fun ContinueReading(books: List<RecentBook>, covers: CoverStore, enabled: Boolean) {
    val lead = books.first()
    val item = lead.item
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CoverTheme(covers, item.coverKey, lead.coverSources) {
            val accent = MaterialTheme.colorScheme.primary
            val base = lerp(Color(0xff101521), accent, .18f)
            val wash = lerp(Color(0xff14182a), accent, .46f)
            val light = readableAccent(lerp(Color.White, accent, .26f), wash)
            val label = when (lead.mode) {
                Mode.Read -> R.string.home_last_read
                Mode.Listen -> R.string.home_last_listen
                Mode.Follow -> R.string.home_last_follow
            }
            Surface(onClick = item.open, enabled = enabled, shape = AudilegeLayout.cardShape,
                color = base, contentColor = Color.White, modifier = Modifier.fillMaxWidth()) {
                BoxWithConstraints(Modifier.background(Brush.horizontalGradient(listOf(base, base, wash))).padding(18.dp)) {
                    val compact = maxWidth < 320.dp
                    val wide = maxWidth >= 500.dp
                    val square = lead.mode == Mode.Listen || item.category == "podcast"
                    val artWidth = (maxWidth * (if (square) .36f else .29f)).coerceAtMost(if (square) 192.dp else 132.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (wide) 32.dp else 14.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(painterResource(if (item.category == "podcast") R.drawable.shelf_podcast else modeIcon(lead.mode)),
                                        null, Modifier.size(17.dp), tint = light)
                                    Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = light)
                                }
                                Text(item.title, style = MaterialTheme.typography.headlineSmall.copy(
                                    fontSize = if (compact) 21.sp else 24.sp, lineHeight = 28.sp,
                                    letterSpacing = (-.4).sp), fontWeight = FontWeight.Bold,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                                val byline = item.showTitle.ifBlank { item.author }
                                if (byline.isNotBlank()) Text(byline, style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = .88f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (wide) {
                                    Spacer(Modifier.height(6.dp))
                                    ResumeSummary(lead, light)
                                }
                            }
                            BookCover(item.title, covers, item.coverKey, lead.coverSources, Modifier.width(artWidth)
                                .aspectRatio(if (square) 1f else .67f).shadow(8.dp, AudilegeLayout.coverShape),
                                crop = item.category == "podcast", category = item.category, mode = lead.mode)
                        }
                        if (!wide) ResumeSummary(lead, light)
                    }
                }
            }
        }
        if (item.category == "audilege" && item.modeAction != null) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Mode.entries.filter { it != lead.mode }.forEach { mode ->
                FilledTonalButton(onClick = { item.modeAction.invoke(mode) }, enabled = enabled,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = AudilegeLayout.controlShape,
                    contentPadding = PaddingValues(6.dp), colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = mediaTint("", mode), contentColor = mediaAccent("", mode))) {
                    Icon(painterResource(modeIcon(mode)), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(mode.label))
                }
            }
        }
        if (books.size > 1) {
            ShelfHeading(stringResource(R.string.home_started))
            LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(books.drop(1).take(12)) { book ->
                    val category = book.item.category
                    val tint = mediaAccent(category, book.mode)
                    val square = book.mode == Mode.Listen || category == "podcast"
                    Surface(onClick = book.item.open, enabled = enabled, modifier = Modifier.width(218.dp),
                        shape = AudilegeLayout.controlShape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(Modifier.width(55.dp).height(72.dp), contentAlignment = Alignment.Center) {
                                BookCover(book.item.title, covers, book.item.coverKey, book.coverSources,
                                    Modifier.width(if (square) 55.dp else 48.dp).aspectRatio(if (square) 1f else .67f),
                                    crop = category == "podcast", category = category, mode = book.mode)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(book.item.title, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleSmall)
                                Text(listOfNotNull(stringResource(book.mode.label), book.percentLabel()).joinToString(" · "),
                                    color = tint, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                book.fraction?.let { RecentProgress(it, tint, tint.copy(alpha = .2f)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentProgress(fraction: Float, color: Color, track: Color) {
    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(track)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).clip(CircleShape).background(color))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResumeSummary(lead: RecentBook, light: Color) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val location = listOfNotNull(lead.chapter.takeIf { it.isNotBlank() && lead.item.category != "podcast" },
            lead.percentLabel()).joinToString(" · ")
        val remaining = lead.remainingSeconds?.takeIf { lead.mode == Mode.Listen }?.let {
            stringResource(R.string.audio_book_remaining, clockLabel(it * 1000))
        }
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            lead.fraction?.let { RecentProgress(it, light, Color.White.copy(alpha = .22f)) }
            if (location.isNotEmpty() || remaining != null) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (location.isNotEmpty()) Text(location, Modifier.padding(end = if (remaining == null) 0.dp else 8.dp),
                        style = MaterialTheme.typography.labelMedium)
                    if (remaining != null) Text(remaining, style = MaterialTheme.typography.labelMedium, color = light)
                }
            }
        }
        Surface(shape = CircleShape, color = light, contentColor = contrastingInk(light)) {
            Text(stringResource(modeAction(lead.mode, true)), Modifier.padding(horizontal = 20.dp, vertical = 11.dp),
                style = MaterialTheme.typography.labelLarge)
        }
    }
}

private fun RecentBook.percentLabel() = fraction?.let { "${(it * 100).roundToInt()}\u00A0%" }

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
                IconButton(onClick = { sortMenu = true }) {
                    Icon(painterResource(R.drawable.shelf_sort), stringResource(R.string.shelf_sort))
                }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    choices.forEachIndexed { index, label -> DropdownMenuItem(text = { Text(stringResource(label)) },
                        leadingIcon = { if (index == sort) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary) },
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
        BoxWithConstraints(Modifier.align(Alignment.CenterHorizontally)
            .widthIn(max = if (home) 760.dp else AudilegeLayout.shelfWidth).fillMaxSize()) {
            val columns = if (list && !home && !seriesView) 1 else shelfColumns(maxWidth, LocalDensity.current.fontScale)
            PullToRefreshBox(isRefreshing = loading, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            LazyVerticalGrid(GridCells.Fixed(columns), state = grid,
                contentPadding = PaddingValues(start = AudilegeLayout.pageInset, end = AudilegeLayout.pageInset, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(AudilegeLayout.gutter),
                horizontalArrangement = Arrangement.spacedBy(AudilegeLayout.gutter)) {
                item(span = { GridItemSpan(maxLineSpan) }) { header() }
                if (canFilter && (category.isNotEmpty() || items.any { it.category.isNotEmpty() })) item(span = { GridItemSpan(maxLineSpan) }) {
                    val categories = listOf("" to R.string.shelf_all_media, "audilege" to R.string.app,
                        "ebook" to R.string.shelf_ebooks, "audio" to R.string.shelf_audio_category,
                        "podcast" to R.string.shelf_podcasts, "series" to R.string.home_series).filter { (value, _) ->
                        value.isEmpty() || value == category || (value == "series" && series.isNotEmpty()) || items.any { it.matchesCategory(value) }
                    }
                    MediaFilters(categories, category, setCategory)
                }
                if (tab == ShelfTab.Library && !seriesView) item(span = { GridItemSpan(maxLineSpan) }) {
                    StatusFilters(status, setStatus)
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
                        ShelfHeading(stringResource(R.string.queue_title), openQueue)
                        preview.forEachIndexed { index, row ->
                            if (index > 0) Spacer(Modifier.height(8.dp))
                            val entry = items.firstOrNull { it.bookId == row.id }
                            val tile = entry?.copy(narrator = "", narratorAction = null) ?: ShelfItem("queue:${row.id}", row.title, "", { null }, openQueue)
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
                        ShelfHeading(stringResource(R.string.home_series))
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
                            ShelfHeading(stringResource(if (home) R.string.home_podcasts else R.string.shelf_podcasts),
                                if (podcastView) null else ({ openPodcasts("") }), mediaAccent("podcast"))
                            if (home) freshEpisodes.forEach { episode ->
                                Surface(onClick = episode.resume ?: episode.open, enabled = !busy,
                                    shape = AudilegeLayout.controlShape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(AudilegeLayout.gutter)) {
                                        BookCover(episode.showTitle, covers, episode.coverKey, episode.cover,
                                            Modifier.size(56.dp), crop = true, category = "podcast")
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(episode.showTitle.ifBlank { episode.author }, style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis, color = mediaAccent("podcast"))
                                            Text(episode.title, style = MaterialTheme.typography.titleSmall,
                                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            } else LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(shows, key = { it.key }) { episode ->
                                    Box(Modifier.width(106.dp)) {
                                        LibraryTile(episode.copy(title = episode.showTitle.ifBlank { episode.author },
                                            author = "", caption = "", narrator = "", series = "", otherFinished = false,
                                            played = false, percent = 0.0), covers, false, !busy) { openPodcasts(episode.showKey) }
                                    }
                                }
                            }
                        }
                    }
                val displayed = if (home) visible.filterNot { it.bookId in excluded ||
                    it.title == recent.firstOrNull()?.item?.title }.take(columns) else visible
                if (!seriesView && (!home || displayed.isNotEmpty())) item(span = { GridItemSpan(maxLineSpan) }) {
                    if (home) ShelfHeading(stringResource(R.string.home_new), seeAll)
                    else Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (podcastView) show?.showTitle ?: stringResource(R.string.shelf_episodes)
                            else stringResource(if (tab == ShelfTab.Downloads) R.string.local else R.string.shelf_mine),
                            Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { setList(!list) }) { Icon(painterResource(if (list) R.drawable.shelf_grid else R.drawable.shelf_list),
                            stringResource(if (list) R.string.shelf_grid else R.string.shelf_list)) }
                    }
                }
                if (!seriesView) itemsIndexed(displayed, key = { _, book -> book.key }) { index, book ->
                    val align = columns > 1 && mixedCoverRow(index, columns, displayed.size) { displayed[it].squareCover() }
                    LibraryTile(book, covers, list && !home, !busy, alignMixed = align, open = book.open)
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
