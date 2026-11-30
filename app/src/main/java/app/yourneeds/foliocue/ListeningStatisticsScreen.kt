package app.yourneeds.foliocue

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ListeningStatisticsScreen(context: Context, profile: Profile?, catalog: OrbitCatalog?,
                                      catalogById: Map<Long?, CatalogEntry>, close: () -> Unit) {
    val store = remember { ListeningStats(context) }
    val covers = remember { CoverStore.shared(context) }
    val profileId = profile?.id ?: "local"
    val identity = catalog?.statisticsIdentity
    var kindName by rememberSaveable(profileId) { mutableStateOf(ActivityKind.ALL.name) }
    val kind = ActivityKind.valueOf(kindName)
    var refresh by remember { mutableIntStateOf(0) }
    val summary = remember(profileId, identity, kind, refresh) { store.summary(profileId, identity, kind.wire) }
    var syncInfo by remember(profileId, identity) { mutableStateOf(identity?.let { store.syncInfo(profileId, it) }) }
    var syncing by remember { mutableStateOf(false) }
    var periodName by rememberSaveable { mutableStateOf(ListeningPeriod.YEAR.name) }
    var anchorText by rememberSaveable(profileId) { mutableStateOf<String?>(null) }
    val period = ListeningPeriod.valueOf(periodName)
    val today = LocalDate.now(statisticsZone(summary.timezone))
    val anchor = anchorText?.let(LocalDate::parse) ?: today
    val recap = remember(summary, period, anchor, today) { listeningRecap(summary, period,
        if (period == ListeningPeriod.ALL) today else anchor, today) }
    var allBooks by remember(period, anchor, identity, kind) { mutableStateOf(false) }
    var expandedBook by rememberSaveable(profileId, identity, periodName, anchorText, kindName) { mutableStateOf<String?>(null) }
    var syncDetails by rememberSaveable(profileId, identity) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    suspend fun synchronize() {
        if (catalog == null || syncing) return
        syncing = true
        try { store.synchronize(profileId, catalog, discover = true) }
        finally {
            syncInfo = store.syncInfo(profileId, catalog.statisticsIdentity)
            refresh++
            syncing = false
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(profileId, catalog, lifecycle) {
        if (catalog != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                synchronize()
                delay(300_000)
            }
        }
    }
    if (identity == null) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                FolioBar(stringResource(R.string.listening_statistics), back = close)
                Text(stringResource(R.string.activity_account_required), Modifier.align(Alignment.CenterHorizontally)
                    .widthIn(max = AudilegeLayout.contentWidth).fillMaxWidth().padding(AudilegeLayout.pageInset))
            }
        }
        return
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding()) {
            FolioBar(stringResource(R.string.listening_statistics), back = close)
            PullToRefreshBox(isRefreshing = syncing, onRefresh = { scope.launch { synchronize() } },
                modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = AudilegeLayout.contentWidth).fillMaxWidth().weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = AudilegeLayout.pageInset, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActivityKind.entries.forEach { option ->
                            FilterChip(selected = kind == option, onClick = { kindName = option.name },
                                label = { Text(stringResource(option.label)) })
                        }
                    }
                    if (kind == ActivityKind.ALL && summary.unknownMillis > 0) Text(stringResource(R.string.activity_unknown_hint),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ListeningPeriod.entries.forEach { option ->
                            FilterChip(selected = period == option, onClick = { periodName = option.name },
                                label = { Text(stringResource(when (option) {
                                    ListeningPeriod.WEEK -> R.string.statistics_period_week
                                    ListeningPeriod.MONTH -> R.string.statistics_period_month
                                    ListeningPeriod.YEAR -> R.string.statistics_period_year
                                    ListeningPeriod.ALL -> R.string.statistics_period_all
                                })) })
                        }
                    }
                    val locale = LocalConfiguration.current.locales[0]
                    val rangeLabel = when (period) {
                        ListeningPeriod.YEAR -> stringResource(R.string.statistics_year_recap, anchor.year)
                        ListeningPeriod.MONTH -> anchor.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
                        else -> "${recap.range.start.format(DateTimeFormatter.ofPattern("d.M.yyyy", locale))} – ${recap.range.end.format(DateTimeFormatter.ofPattern("d.M.yyyy", locale))}"
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (period != ListeningPeriod.ALL) IconButton(onClick = {
                            anchorText = shiftPeriod(anchor, period, -1).toString()
                        }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.statistics_previous_period)) }
                        Text(rangeLabel, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        if (period != ListeningPeriod.ALL) IconButton(onClick = {
                            anchorText = minOf(shiftPeriod(anchor, period, 1), today).toString()
                        }, enabled = shiftPeriod(recap.range.start, period, 1) <= today) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.statistics_next_period))
                        }
                    }
                }
                item {
                    Card(Modifier.fillMaxWidth(), shape = AudilegeLayout.cardShape,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(if (period == ListeningPeriod.ALL) R.string.statistics_total else R.string.statistics_period_time),
                                style = MaterialTheme.typography.labelLarge)
                            Text(listeningTimeLabel(recap.total), style = MaterialTheme.typography.headlineLarge)
                            HorizontalDivider()
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StatisticNumber(stringResource(R.string.statistics_active_days), recap.activeDays.toString(), Modifier.weight(1f))
                                val titleCount = if (recap.unassignedBookTime > 0) {
                                    if (recap.books.isEmpty()) "—" else stringResource(R.string.statistics_minimum_count, recap.books.size)
                                } else recap.books.size.toString()
                                StatisticNumber(stringResource(R.string.statistics_heard_books), titleCount, Modifier.weight(1f))
                                StatisticNumber(stringResource(R.string.activity_per_active_day),
                                    listeningTimeLabel(recap.activeDayAverage), Modifier.weight(1.3f))
                            }
                        }
                    }
                }
                item {
                    ListeningChart(recap.bars, period, today, recap.yearlyBars, openPeriod = if (period in listOf(ListeningPeriod.ALL, ListeningPeriod.YEAR)) { date ->
                        anchorText = date.toString()
                        periodName = (if (period == ListeningPeriod.ALL && recap.yearlyBars) ListeningPeriod.YEAR else ListeningPeriod.MONTH).name
                    } else null)
                }
                item {
                    OutlinedCard(Modifier.fillMaxWidth(), shape = AudilegeLayout.cardShape) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.activity_account_totals), style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { heading() })
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                syncInfo?.completedBooks?.let {
                                    StatisticNumber(stringResource(R.string.activity_finished), it.toString(), Modifier.weight(1f))
                                }
                                StatisticNumber(stringResource(R.string.activity_current_streak), summary.currentStreak.toString(), Modifier.weight(1f))
                                StatisticNumber(stringResource(R.string.activity_record_streak), summary.bestStreak.toString(), Modifier.weight(1f))
                            }
                            val info = syncInfo
                            if (info?.error != null || (info?.pending ?: 0) > 0 || syncDetails) {
                                val message = when {
                                    syncing -> R.string.statistics_syncing
                                    info?.error == "sign_in" -> R.string.statistics_sync_sign_in
                                    info?.error == "unsupported" -> R.string.statistics_sync_unsupported
                                    info?.error != null -> R.string.statistics_sync_offline
                                    (info?.pending ?: 0) > 0 -> R.string.statistics_sync_collected
                                    (info?.lastSync ?: 0) > 0 -> R.string.statistics_sync_done
                                    else -> R.string.statistics_sync_pending
                                }
                                Text(stringResource(message), style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            }
                            if (syncDetails) {
                                val locale = LocalConfiguration.current.locales[0]
                                val stamp = info?.lastSync?.takeIf { it > 0 }?.let {
                                    Instant.ofEpochMilli(it).atZone(statisticsZone(info.timezone))
                                        .format(DateTimeFormatter.ofLocalizedDateTime(java.time.format.FormatStyle.SHORT).withLocale(locale))
                                }
                                Text(listOfNotNull(profile?.label, info?.timezone, stamp).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall)
                                Text(stringResource(R.string.statistics_streak_hint), style = MaterialTheme.typography.bodySmall)
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { syncDetails = !syncDetails }) {
                                    Text(stringResource(if (syncDetails) R.string.activity_hide_sync else R.string.activity_show_sync))
                                }
                                if (syncDetails || info?.error != null || (info?.pending ?: 0) > 0)
                                    TextButton(onClick = { scope.launch { synchronize() } }, enabled = !syncing) {
                                        Text(stringResource(R.string.statistics_sync_now))
                                    }
                            }
                        }
                    }
                }
                if (period == ListeningPeriod.YEAR) item { ActivityCalendar(anchor.year, today, summary.history) }
                recap.peak?.let { peak -> item {
                    val locale = LocalConfiguration.current.locales[0]
                    val format = when (period) {
                        ListeningPeriod.YEAR -> "LLLL"
                        ListeningPeriod.ALL -> if (recap.range.end.year - recap.range.start.year >= 2) "yyyy" else "LLLL yyyy"
                        else -> "EEEE, d. MMMM"
                    }
                    OutlinedCard(Modifier.fillMaxWidth(), shape = AudilegeLayout.cardShape) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(R.string.statistics_peak), style = MaterialTheme.typography.labelLarge)
                            Text(peak.start.format(DateTimeFormatter.ofPattern(format, locale)), style = MaterialTheme.typography.titleMedium)
                            Text(listeningTimeLabel(peak.millis), color = MaterialTheme.colorScheme.primary)
                        }
                    }
                } }
                item {
                    Text(stringResource(R.string.statistics_top_books), style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() })
                    if (recap.unassignedBookTime > 0) Text(stringResource(R.string.statistics_undated_books),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (recap.books.isEmpty()) item { Text(stringResource(R.string.statistics_period_empty)) }
                itemsIndexed(if (allBooks) recap.books else recap.books.take(5), key = { _, book -> book.key }) { index, book ->
                    val artwork = remember(book.key, profile, catalog, catalogById, kind) {
                        statisticsCover(context, profile?.id ?: "local", book.key, catalog, catalogById, kind)
                    }
                    val expanded = book.key == expandedBook
                    OutlinedCard(onClick = { expandedBook = if (expanded) null else book.key },
                        modifier = Modifier.fillMaxWidth(), shape = AudilegeLayout.cardShape) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text((index + 1).toString(), style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            BookCover(book.title, covers, artwork.first, artwork.second,
                                Modifier.width(44.dp).aspectRatio(if (kind == ActivityKind.READ) .70f else 1f))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(book.title, fontWeight = FontWeight.SemiBold, maxLines = if (expanded) Int.MAX_VALUE else 2,
                                    overflow = TextOverflow.Ellipsis)
                                if (book.author.isNotBlank()) Text(book.author, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(listeningTimeLabel(book.millis), style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary)
                            Icon(Icons.Default.ArrowDropDown,
                                stringResource(if (expanded) R.string.activity_collapse_title else R.string.activity_expand_title),
                                modifier = Modifier.rotate(if (expanded) 180f else 0f))
                        }
                        if (expanded) Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            HorizontalDivider()
                            val topDays = remember(book) { book.days.entries.sortedWith(
                                compareByDescending<Map.Entry<LocalDate, Long>> { it.value }.thenBy { it.key }) }
                            if (topDays.isEmpty()) Text(stringResource(R.string.activity_no_title_dates),
                                style = MaterialTheme.typography.bodySmall)
                            else {
                                Text(stringResource(R.string.activity_title_days, topDays.size), style = MaterialTheme.typography.labelLarge)
                                val locale = LocalConfiguration.current.locales[0]
                                val format = remember(locale) { DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale) }
                                topDays.take(3).forEach { (day, millis) ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(day.format(format), style = MaterialTheme.typography.bodySmall)
                                        Text(listeningTimeLabel(millis), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
                if (recap.books.size > 5) item {
                    TextButton(onClick = { allBooks = !allBooks }) {
                        Text(stringResource(if (allBooks) R.string.statistics_show_top_five else R.string.statistics_show_all_books))
                    }
                }
                if (recap.authors.isNotEmpty()) {
                    item { Text(stringResource(R.string.statistics_top_authors), style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() }) }
                    items(recap.authors.take(5), key = { "author:${it.name}" }) { author ->
                        OutlinedCard(Modifier.fillMaxWidth(), shape = AudilegeLayout.cardShape) {
                            Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text((recap.authors.indexOf(author) + 1).toString(), style = MaterialTheme.typography.labelLarge)
                                Text(author.name, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listeningTimeLabel(author.millis), style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun ActivityCalendar(year: Int, today: LocalDate, history: List<ListeningDay>) {
    val first = LocalDate.of(year, 1, 1)
    val last = minOf(today, first.plusYears(1).minusDays(1))
    val activity = remember(history, year) { history.filter { it.date.year == year }.associate { it.date to it.millis } }
    val peak = (activity.values.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val firstMonday = first.minusDays((first.dayOfWeek.value - 1).toLong())
    val fullWeeks = (last.toEpochDay() - firstMonday.toEpochDay()).toInt() / 7 + 1
    val count = activity.values.count { it > 0 }
    val description = stringResource(R.string.statistics_active_days) + " · " + count
    OutlinedCard(Modifier.fillMaxWidth(), shape = AudilegeLayout.cardShape) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(description, style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()).semantics { contentDescription = description },
                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                repeat(fullWeeks.coerceIn(0,54)) { week ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        repeat(7) { weekday ->
                            val date = firstMonday.plusDays((week * 7 + weekday).toLong())
                            val value = activity[date] ?: 0L
                            val color = when {
                                date < first || date > last -> androidx.compose.ui.graphics.Color.Transparent
                                value <= 0 -> MaterialTheme.colorScheme.surfaceVariant
                                else -> MaterialTheme.colorScheme.primary.copy(alpha = .28f + .72f * (value.toFloat() / peak))
                            }
                            Spacer(Modifier.size(7.dp).background(color, RoundedCornerShape(1.dp)))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ListeningChart(bars: List<ListeningBar>, period: ListeningPeriod, today: LocalDate, yearly: Boolean, openPeriod: ((LocalDate) -> Unit)?) {
    var selected by remember(period, bars.map { it.start }) { mutableIntStateOf(-1) }
    val locale = LocalConfiguration.current.locales[0]
    val shortDate = remember(locale) { DateTimeFormatter.ofPattern("d.M.", locale) }
    val barDate = remember(locale, period, yearly) { DateTimeFormatter.ofPattern(when (period) {
        ListeningPeriod.WEEK -> "EE"
        ListeningPeriod.MONTH -> "d"
        ListeningPeriod.YEAR -> "MMM"
        ListeningPeriod.ALL -> if (yearly) "yyyy" else "MMM yy"
    }, locale) }
    val peak = bars.maxOfOrNull { it.millis } ?: 0
    OutlinedCard(Modifier.fillMaxWidth(), shape = AudilegeLayout.cardShape) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.statistics_chart), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            Text(listeningTimeLabel(peak), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
            val barWidth = maxOf(48.dp, (maxWidth - 4.dp * (bars.size - 1).coerceAtLeast(0)) / bars.size.coerceAtLeast(1))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                bars.forEachIndexed { index, bar ->
                    val dateLabel = "${bar.start.format(shortDate)}–${bar.end.format(shortDate)}"
                    val duration = listeningTimeLabel(bar.millis)
                    Column(Modifier.width(barWidth)
                        .background(if (selected == index) MaterialTheme.colorScheme.primaryContainer
                            else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(8.dp))
                        .selectable(selected = selected == index, onClick = { selected = index })
                        .semantics { contentDescription = "$dateLabel: $duration" },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height(128.dp), contentAlignment = Alignment.BottomCenter) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            if (bar.millis > 0) Box(Modifier.fillMaxWidth(.55f)
                                .height((128f * bar.millis / peak.coerceAtLeast(1)).dp.coerceAtLeast(2.dp))
                                .background(if (selected == index) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                    RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)))
                        }
                        Text(bar.start.format(barDate),
                            style = MaterialTheme.typography.labelSmall,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            }
            if (peak == 0L) Text(stringResource(R.string.statistics_chart_empty), style = MaterialTheme.typography.bodySmall)
            else if (selected in bars.indices) {
                val bar = bars[selected]
                Text("${bar.start.format(shortDate)}${if (bar.start != bar.end) " – ${bar.end.format(shortDate)}" else ""}: ${listeningTimeLabel(bar.millis)}",
                    style = MaterialTheme.typography.bodySmall)
                if (openPeriod != null && bar.start <= today) TextButton(onClick = { openPeriod(bar.start) }) {
                    Text(stringResource(R.string.statistics_open_period))
                }
            } else Text(stringResource(R.string.statistics_chart_hint), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun StatisticNumber(label: String, value: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, style = MaterialTheme.typography.titleLarge)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun shiftPeriod(date: LocalDate, period: ListeningPeriod, amount: Long) = when (period) {
    ListeningPeriod.WEEK -> date.plusWeeks(amount)
    ListeningPeriod.MONTH -> date.withDayOfMonth(1).plusMonths(amount)
    ListeningPeriod.YEAR -> date.withDayOfYear(1).plusYears(amount)
    ListeningPeriod.ALL -> date
}

@Composable
private fun listeningTimeLabel(millis: Long): String {
    val seconds = millis / 1000
    return when {
        seconds < 60 -> stringResource(R.string.statistics_seconds, seconds)
        seconds < 3600 -> stringResource(R.string.statistics_minutes, seconds / 60)
        else -> stringResource(R.string.statistics_hours_minutes, seconds / 3600, seconds / 60 % 60)
    }
}
