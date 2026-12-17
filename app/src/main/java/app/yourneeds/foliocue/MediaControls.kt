package app.yourneeds.foliocue

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun mediaIcon(category: String, mode: Mode? = null): Int = when (category) {
    "audilege" -> R.drawable.shelf_along
    "ebook" -> R.drawable.shelf_book
    "audio" -> R.drawable.shelf_headphones
    "podcast" -> R.drawable.shelf_podcast
    "series" -> R.drawable.shelf_series
    else -> mode?.let { modeIcon(it) } ?: R.drawable.shelf_grid
}

internal fun shelfColumns(width: Dp, fontScale: Float): Int = when {
    width < 360.dp || (fontScale > 1.3f && width < 480.dp) -> 2
    width < 520.dp -> 3
    else -> ((width - AudilegeLayout.pageInset * 2 + AudilegeLayout.gutter) /
        (136.dp * fontScale.coerceIn(1f, 1.35f) + AudilegeLayout.gutter)).toInt().coerceAtLeast(3)
}

// A row with a portrait edition reserves space for the tallest cover. A row of just audio stays square.
internal fun mixedCoverRow(index: Int, columns: Int, count: Int, square: (Int) -> Boolean): Boolean {
    val first = index - index % columns
    return (first until minOf(first + columns, count)).any { !square(it) }
}

internal fun ShelfItem.squareCover() = category == "audio" || category == "podcast" || shelfMode == Mode.Listen

@Composable
internal fun ShelfHeading(text: String, action: (() -> Unit)? = null, actionColor: Color = MaterialTheme.colorScheme.primary) {
    val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
    val actionLabel = stringResource(R.string.shelf_see_all)
    val labelStyle = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val needed = remember(text, style, actionLabel, labelStyle, measurer) {
        measurer.measure(text, style, softWrap = false).size.width +
            measurer.measure(actionLabel, labelStyle, softWrap = false).size.width
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = with(LocalDensity.current) { needed.toDp() } + 20.dp > maxWidth
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, Modifier.weight(1f).semantics { heading() }, style = style)
            if (action != null) {
                if (compact) IconButton(onClick = action) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "$actionLabel · $text", tint = actionColor)
                } else TextButton(onClick = action, contentPadding = PaddingValues(horizontal = 4.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = actionColor)) {
                    Text(actionLabel, style = labelStyle)
                }
            }
        }
    }
}

@Composable
internal fun MediaFilters(options: List<Pair<String, Int>>, selected: String, select: (String) -> Unit) {
    val labels = options.map { stringResource(it.second) }
    val style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp)
    val measurer = rememberTextMeasurer()
    val widest = remember(labels, style, measurer) {
        labels.maxOf { measurer.measure(it, style, softWrap = false).size.width }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 8.dp
        val minimum = with(LocalDensity.current) { widest.toDp() + 10.dp }
        val slots = ((maxWidth + gap) / (minimum + gap)).toInt().coerceAtLeast(1)
        val columns = when {
            options.size <= slots && (options.size <= 4 || maxWidth >= 646.dp) -> options.size
            options.size > 4 && slots >= 3 -> 3
            else -> minOf(2, slots)
        }
        val hasRoom = (maxWidth - gap * (columns - 1)) / columns >= minimum + 23.dp
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(gap)) {
            options.indices.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    group.forEach { index ->
                        val key = options[index].first
                        val active = key == selected
                        val accent = mediaAccent(key)
                        val colors = MaterialTheme.colorScheme
                        val fill by animateColorAsState(if (active) mediaTint(key) else colors.surfaceContainerLow,
                            label = "Media filter")
                        Surface(shape = AudilegeLayout.controlShape, color = fill,
                            border = BorderStroke(if (active) 1.5.dp else 1.dp, if (active) accent else colors.outlineVariant),
                            modifier = Modifier.weight(1f).fillMaxHeight()) {
                            Row(Modifier.selectable(active, role = Role.Tab, onClick = { select(key) })
                                .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
                                if (hasRoom) Icon(painterResource(mediaIcon(key)), null, Modifier.size(18.dp),
                                    tint = if (key.isEmpty() || key == "series") {
                                        if (active) accent else colors.onSurfaceVariant
                                    } else accent)
                                Text(labels[index], style = style, textAlign = TextAlign.Center,
                                    color = if (active || !hasRoom) accent else colors.onSurface)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SelectionStrip(labels: List<String>, index: Int, columns: Int = labels.size, enabled: Boolean = true, select: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val selectedInk = remember(colors) { readableAccent(colors.primary, colors.primaryContainer) }
    FlowRow(Modifier.fillMaxWidth().clip(AudilegeLayout.controlShape).background(colors.surfaceContainer)
        .padding(3.dp).selectableGroup(), maxItemsInEachRow = columns) {
        labels.forEachIndexed { at, label ->
            val selected = index == at
            val fill by animateColorAsState(if (selected) colors.primaryContainer else Color.Transparent,
                label = "Selection")
            Box(Modifier.weight(1f).clip(AudilegeLayout.coverShape).background(fill)
                .then(if (selected) Modifier.border(1.dp, selectedInk.copy(alpha = .52f), AudilegeLayout.coverShape) else Modifier)
                .selectable(selected, enabled = enabled, role = Role.Tab, onClick = { select(at) })
                .heightIn(min = 48.dp).padding(horizontal = 3.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                Text(label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    textAlign = TextAlign.Center, color = if (selected) selectedInk else colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun EmptyShelf(icon: Int, message: String, actions: @Composable ColumnScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(AudilegeLayout.pageInset),
        verticalArrangement = Arrangement.spacedBy(AudilegeLayout.gutter),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(shape = AudilegeLayout.cardShape, color = MaterialTheme.colorScheme.primaryContainer) {
            Icon(painterResource(icon), null, Modifier.padding(16.dp).size(28.dp),
                tint = MaterialTheme.colorScheme.primary)
        }
        Text(message, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        actions()
    }
}
