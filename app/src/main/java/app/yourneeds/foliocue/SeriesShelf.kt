package app.yourneeds.foliocue

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal data class ShelfSeries(val name: String, val books: List<ShelfItem>) {
    val next: ShelfItem? get() {
        val current = books.firstOrNull { !it.played && it.percent > 0 && it.percent < 100 }
        if (current != null) return current
        val completed = books.indexOfLast { it.played || it.percent >= 100 }
        return if (completed >= 0) books.getOrNull(completed + 1) else null
    }
}

internal fun shelfSeries(items: List<ShelfItem>): List<ShelfSeries> = items
    .filter { it.category != "podcast" && it.series.isNotBlank() }
    .groupBy { it.series.trim().lowercase() }.values.map { entries ->
        val books = entries.groupBy { it.volume.replace(',', '.').toDoubleOrNull()?.toString() ?: it.title.lowercase() }
            .values.map { editions -> editions.maxWith(compareBy<ShelfItem> { it.played }.thenBy { it.percent }.thenBy { it.category == "audilege" }) }
            .sortedWith(compareBy<ShelfItem> { it.volume.replace(',', '.').toDoubleOrNull() ?: Double.MAX_VALUE }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        ShelfSeries(entries.first().series.trim(), books)
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

@Composable
internal fun ContinueSeriesRow(series: List<ShelfSeries>, covers: CoverStore, enabled: Boolean, seeAll: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ShelfHeading(stringResource(R.string.home_continue_series), seeAll)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(series, key = { it.name }) { row ->
                val next = row.next ?: return@items
                SeriesTile(row, covers, enabled, Modifier.width(142.dp), next) { (next.resume ?: next.open)() }
            }
        }
    }
}

@Composable
internal fun SeriesTile(series: ShelfSeries, covers: CoverStore, enabled: Boolean, modifier: Modifier = Modifier,
    next: ShelfItem? = null, open: () -> Unit) {
    val coverBooks = (listOfNotNull(next) + series.books).distinctBy { it.key }.take(3)
    Surface(onClick = open, enabled = enabled, modifier = modifier,
        shape = AudilegeLayout.controlShape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                val step = minOf(16.dp, maxWidth * .115f)
                val width = maxWidth - step * 2
                val depth = coverBooks.lastIndex
                coverBooks.withIndex().reversed().forEach { (index, book) ->
                    val square = book.squareCover()
                    BookCover(book.title, covers, book.coverKey, book.cover,
                        Modifier.offset(x = step * (index - depth / 2f), y = step * (depth / 2f - index) * .45f)
                            .size(if (square) width else width * .78f, if (square) width else width * 1.15f),
                        category = book.category)
                }
            }
            Text(series.name, style = MaterialTheme.typography.titleSmall, minLines = 2,
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text(next?.title ?: pluralStringResource(R.plurals.shelf_series_count, series.books.size, series.books.size),
                style = MaterialTheme.typography.labelMedium, color = mediaAccent(next?.category.orEmpty()),
                minLines = if (next != null) 2 else 1, maxLines = if (next != null) 2 else 1,
                textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        }
    }
}
