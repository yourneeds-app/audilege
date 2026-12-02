package app.yourneeds.foliocue

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun QueuePage(
    titles: List<QueueTitle>, busy: Boolean, failed: Boolean,
    covers: CoverStore, list: Boolean, setList: (Boolean) -> Unit, tileFor: (QueueTitle) -> ShelfItem,
    close: () -> Unit, retry: () -> Unit, open: (Long) -> Unit,
    change: (String, Long, Long?) -> Unit,
) {
    val grid = rememberLazyGridState()
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            FolioBar(stringResource(R.string.queue_title), back = close) {
                IconButton(onClick = { setList(!list) }) {
                    Icon(painterResource(if (list) R.drawable.shelf_grid else R.drawable.shelf_list),
                        stringResource(if (list) R.string.shelf_grid else R.string.shelf_list))
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) TextButton(onClick = retry, enabled = !busy) { Text(stringResource(R.string.retry)) }
            if (titles.isEmpty() && !busy && !failed) Text(stringResource(R.string.queue_empty), Modifier.padding(20.dp))
            LazyVerticalGrid(if (list) GridCells.Fixed(1) else GridCells.Adaptive(104.dp), state = grid,
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(16.dp)) {
                itemsIndexed(titles, key = { _, row -> row.id }) { index, row ->
                    var menu by remember { mutableStateOf(false) }
                    val actions: @Composable () -> Unit = {
                        Box {
                            TextButton(onClick = { menu = true }, enabled = !busy,
                                modifier = Modifier.pointerInput(titles, busy, list) {
                                    if (busy) return@pointerInput
                                    var point = Offset.Zero
                                    detectDragGesturesAfterLongPress(onDragStart = {
                                        val bounds = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                                        if (bounds != null) point = Offset(bounds.offset.x + bounds.size.width / 2f,
                                            bounds.offset.y + bounds.size.height / 2f)
                                    }, onDragEnd = {
                                        val target = grid.layoutInfo.visibleItemsInfo.minByOrNull {
                                            (Offset(it.offset.x + it.size.width / 2f, it.offset.y + it.size.height / 2f) - point).getDistanceSquared()
                                        }?.index
                                        if (target != null && target != index)
                                            change(if (target < index) "before" else "after", row.id, titles[target].id)
                                    }) { event, delta -> event.consume(); point += delta }
                                }) { Text(stringResource(R.string.shelf_sort)) }
                            DropdownMenu(menu, { menu = false }) {
                                for ((action,label) in listOf("up" to R.string.queue_up, "down" to R.string.queue_down,
                                    "last" to R.string.queue_last, "queue" to R.string.queue_remove)) {
                                    val enabled = when (action) { "up" -> index > 0; "down","last" -> index < titles.lastIndex; else -> true }
                                    DropdownMenuItem(text = { Text(stringResource(label)) }, enabled = enabled,
                                        onClick = { menu = false; change(action,row.id,null) })
                                }
                            }
                        }
                    }
                    val tile = tileFor(row)
                    if (list) Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { LibraryTile(tile, covers, true, !busy) { open(row.id) } }
                            actions()
                        }
                        HorizontalDivider()
                    } else Column {
                        LibraryTile(tile, covers, false, !busy) { open(row.id) }
                        actions()
                    }
                }
            }
        }
    }
}
