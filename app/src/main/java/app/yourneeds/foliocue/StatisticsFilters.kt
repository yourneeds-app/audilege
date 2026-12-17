package app.yourneeds.foliocue

import android.icu.text.DateIntervalFormat
import android.icu.util.DateInterval
import android.icu.util.TimeZone
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter

private fun activityIcon(kind: ActivityKind) = when (kind) {
    ActivityKind.ALL -> R.drawable.menu_statistics
    ActivityKind.LISTEN -> R.drawable.shelf_headphones
    ActivityKind.READ -> R.drawable.shelf_book
    ActivityKind.TTS -> R.drawable.shelf_along
}

@Composable
internal fun activityAccent(kind: ActivityKind) = when (kind) {
    ActivityKind.ALL -> MaterialTheme.colorScheme.primary
    ActivityKind.LISTEN -> mediaAccent("audio")
    ActivityKind.READ -> mediaAccent("ebook")
    ActivityKind.TTS -> MaterialTheme.colorScheme.tertiary
}

@Composable
internal fun StatisticsFilters(
    period: ListeningPeriod,
    range: ListeningRange,
    kind: ActivityKind,
    canGoForward: Boolean,
    onShift: (Long) -> Unit,
    onPeriod: (ListeningPeriod) -> Unit,
    onKind: (ActivityKind) -> Unit
) {
    val locale = LocalConfiguration.current.locales[0]
    val rangeLabel = when (period) {
        ListeningPeriod.YEAR -> stringResource(R.string.statistics_year_recap, range.start.year)
        ListeningPeriod.MONTH -> range.start.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
        ListeningPeriod.ALL -> stringResource(R.string.statistics_full_range)
        ListeningPeriod.WEEK -> periodDates(range)
    }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (period != ListeningPeriod.ALL) {
                IconButton(onClick = { onShift(-1) }) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.statistics_previous_period))
                }
            }
            BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                val compactYear = period == ListeningPeriod.YEAR && maxWidth < 200.dp * LocalDensity.current.fontScale
                Text(if (compactYear) range.start.year.toString() else rangeLabel,
                    Modifier.semantics { heading() }, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
            }
            if (period != ListeningPeriod.ALL) {
                IconButton(onClick = { onShift(1) }, enabled = canGoForward) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.statistics_next_period))
                }
            }
        }
        if (period == ListeningPeriod.ALL) {
            Text(periodDates(range), Modifier.align(Alignment.CenterHorizontally),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth < 248.dp * LocalDensity.current.fontScale) 2 else 4
            val labels = ListeningPeriod.entries.map { option ->
                stringResource(when (option) {
                    ListeningPeriod.WEEK -> R.string.statistics_period_week
                    ListeningPeriod.MONTH -> R.string.statistics_period_month
                    ListeningPeriod.YEAR -> R.string.statistics_period_year
                    ListeningPeriod.ALL -> R.string.statistics_period_all
                })
            }
            SelectionStrip(labels, period.ordinal, columns) { onPeriod(ListeningPeriod.entries[it]) }
        }
        var expanded by remember { mutableStateOf(false) }
        Box(Modifier.align(Alignment.End)) {
            TextButton(onClick = { expanded = true }) {
                Icon(painterResource(activityIcon(kind)), null, Modifier.size(18.dp), tint = activityAccent(kind))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(kind.label), color = activityAccent(kind))
                Icon(Icons.Default.ArrowDropDown, stringResource(R.string.statistics_filter_activity), tint = activityAccent(kind))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                ActivityKind.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(stringResource(option.label)) },
                        leadingIcon = { Icon(painterResource(activityIcon(option)), null, tint = activityAccent(option)) },
                        trailingIcon = if (option == kind) { { Icon(Icons.Default.Check, null) } } else null,
                        modifier = Modifier.semantics { this.selected = option == kind },
                        onClick = { onKind(option); expanded = false })
                }
            }
        }
    }
}

@Composable
private fun periodDates(range: ListeningRange): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(range, locale) {
        val format = DateIntervalFormat.getInstance("yMMMd", locale).apply { timeZone = TimeZone.getTimeZone("UTC") }
        format.format(DateInterval(range.start.toEpochDay() * 86_400_000L, range.end.toEpochDay() * 86_400_000L))
    }
}
