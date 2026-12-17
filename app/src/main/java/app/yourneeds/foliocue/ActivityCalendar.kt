package app.yourneeds.foliocue

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

// Fixed steps keep a single long session from washing out the rest of the year.
internal fun activityShade(millis: Long, threshold: Long): Int = when {
    millis < threshold -> 0
    millis < 30 * 60_000L -> 1
    millis < 60 * 60_000L -> 2
    millis < 120 * 60_000L -> 3
    millis < 240 * 60_000L -> 4
    else -> 5
}

// One row per month. Drawing and hit testing use the same fixed 31 columns.
internal class DayGrid(val last: LocalDate, val left: Int, val top: Int, val width: Int, val rowHeight: Int) {
    val height = top + rowHeight * last.monthValue
    fun centerX(day: Int) = left + ((day - .5f) * width / 31).roundToInt()
    fun centerY(month: Int) = top + (month - 1) * rowHeight + rowHeight / 2

    fun dateAt(x: Int, y: Int): LocalDate? {
        if (x !in left until left + width || y !in top until height) return null
        val month = last.withDayOfMonth(1).withMonth((y - top) / rowHeight + 1)
        val day = (x - left) * 31 / width + 1
        if (day > month.lengthOfMonth()) return null
        return month.withDayOfMonth(day).takeIf { it <= last }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActivityCalendar(recap: ListeningRecap, today: LocalDate, threshold: Long) {
    val last = minOf(recap.range.end, today)
    var selected by rememberSaveable(last.year) { mutableIntStateOf(0) }
    val detail = remember { BringIntoViewRequester() }
    var reveal by remember { mutableStateOf(false) }
    fun select(date: LocalDate) {
        selected = date.dayOfYear
        reveal = true
    }
    val locale = LocalConfiguration.current.locales[0]
    val colors = MaterialTheme.colorScheme
    val shades = listOf(lerp(colors.surface, colors.outlineVariant, .60f)) +
        listOf(.34f, .49f, .65f, .82f, 1f).map { lerp(colors.surface, colors.primary, it) }
    val title = stringResource(R.string.statistics_active_days)
    val count = stringResource(R.string.activity_days_in_year, recap.activeDays, last.dayOfYear)
    val selectDay = stringResource(R.string.activity_select_day)
    val dateFormat = remember(locale) {
        DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEMMMd"), locale)
    }
    val selection = if (selected in 1..last.dayOfYear) {
        val date = last.withDayOfYear(selected)
        "${date.format(dateFormat)} · ${listeningTimeLabel(recap.dailyMillis[date] ?: 0L)}"
    } else null

    OutlinedCard(Modifier.fillMaxWidth(), shape = AudilegeLayout.cardShape) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { heading() },
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(end = 8.dp))
                Text(count, style = MaterialTheme.typography.titleMedium, color = colors.primary)
            }

            val density = LocalDensity.current
            val measurer = rememberTextMeasurer()
            val style = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant)
            val months = remember(locale, last, measurer, style) {
                val format = DateTimeFormatter.ofPattern("LLL", locale)
                (1..last.monthValue).map { measurer.measure(last.withMonth(it).format(format), style) }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val grid = remember(last, months, density, constraints.maxWidth) { with(density) {
                    val left = months.maxOf { it.size.width } + 8.dp.roundToPx()
                    val labelHeight = months.maxOf { it.size.height }
                    val width = (constraints.maxWidth - left).coerceAtLeast(1)
                    val rowHeight = maxOf(labelHeight, (width / 31).coerceAtMost(20.dp.roundToPx()))
                    DayGrid(last, left, labelHeight + 4.dp.roundToPx(), width, rowHeight)
                } }
                val ticks = remember(grid, measurer, style) {
                    val labels = listOf(1, 5, 10, 15, 20, 25, 31)
                    val compact = measurer.measure("30", style).size.width * 2 > grid.centerX(5) - grid.centerX(1)
                    (if (compact) listOf(1, 10, 20, 31) else labels).associateWith {
                        measurer.measure(it.toString(), style)
                    }
                }
                Canvas(Modifier.fillMaxWidth().height(with(density) { grid.height.toDp() })
                    .pointerInput(grid) {
                        detectTapGestures { point ->
                            grid.dateAt(point.x.toInt(), point.y.toInt())?.let { select(it) }
                        }
                    }
                    .semantics {
                        contentDescription = title
                        onClick(label = selectDay) { select(last); true }
                    }) {
                    val cellWidth = (grid.width / 31 - 1.dp.roundToPx()).coerceAtLeast(1)
                    val cellHeight = (grid.rowHeight - 3.dp.roundToPx()).coerceIn(1, 2 * cellWidth)
                    val cellSize = Size(cellWidth.toFloat(), cellHeight.toFloat())
                    val radius = CornerRadius(minOf(2.dp.toPx(), cellWidth / 4f))
                    ticks.forEach { (number, label) ->
                        val x = minOf(grid.centerX(number) - label.size.width / 2, size.width.toInt() - label.size.width)
                        drawText(label, topLeft = Offset(x.toFloat(), 0f))
                    }
                    months.forEachIndexed { index, label ->
                        val y = grid.centerY(index + 1) - label.size.height / 2
                        drawText(label, topLeft = Offset(0f, y.toFloat()))
                    }
                    for (n in 1..last.dayOfYear) {
                        val date = last.withDayOfYear(n)
                        val x = grid.centerX(date.dayOfMonth) - cellWidth / 2
                        val y = grid.centerY(date.monthValue) - cellHeight / 2
                        val position = Offset(x.toFloat(), y.toFloat())
                        val shade = activityShade(recap.dailyMillis[date] ?: 0L, threshold)
                        drawRoundRect(shades[shade], position, cellSize, radius)
                        if (n == selected) {
                            drawRoundRect(colors.onSurface, position, cellSize, radius, style = Stroke(1.5.dp.toPx()))
                            drawCircle(if (shade >= 3) colors.onPrimary else colors.onSurface,
                                minOf(cellWidth, cellHeight) * .19f, position + cellSize.center)
                        }
                    }
                }
            }

            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Spacer(Modifier.size(10.dp).background(shades.first(), RoundedCornerShape(2.dp)))
                    Text(stringResource(R.string.activity_inactive), style = style)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.activity_less), style = style)
                    shades.drop(1).forEach { shade ->
                        Spacer(Modifier.size(10.dp).background(shade, RoundedCornerShape(2.dp)))
                    }
                    Text(stringResource(R.string.activity_more), style = style)
                }
            }
            if (selection != null) {
                // Only a deliberate tap should move the list, never a refresh or restored state.
                if (reveal) LaunchedEffect(Unit) {
                    try {
                        withFrameNanos { }
                        detail.bringIntoView()
                    } finally {
                        reveal = false
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().bringIntoViewRequester(detail), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { selected-- }, enabled = selected > 1) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.activity_previous_day))
                    }
                    Text(selection, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                    IconButton(onClick = { selected++ }, enabled = selected < last.dayOfYear) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.activity_next_day))
                    }
                }
            }
        }
    }
}
