package app.yourneeds.foliocue

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
    close: () -> Unit, retry: () -> Unit, open: (Long) -> Unit,
    change: (String, Long, Long?) -> Unit,
) {
    val list = rememberLazyListState()
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            FolioBar(stringResource(R.string.queue_title), back = close) {}
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (failed) TextButton(onClick = retry, enabled = !busy) { Text(stringResource(R.string.retry)) }
            if (titles.isEmpty() && !busy && !failed) Text(stringResource(R.string.queue_empty), Modifier.padding(20.dp))
            LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 16.dp)) {
                itemsIndexed(titles, key = { _, row -> row.id }) { index, row ->
                    var menu by remember { mutableStateOf(false) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { open(row.id) }, enabled = !busy, modifier = Modifier.weight(1f)) {
                            Text(row.title, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleMedium)
                        }
                        Box {
                            TextButton(onClick = { menu = true }, enabled = !busy,
                                modifier = Modifier.pointerInput(titles, busy) {
                                    if (busy) return@pointerInput
                                    var y = 0f
                                    detectDragGesturesAfterLongPress(onDragStart = {
                                        val bounds = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                                        y = (bounds?.offset ?: 0) + (bounds?.size ?: 0) / 2f
                                    }, onDragEnd = {
                                        val target = list.layoutInfo.visibleItemsInfo.minByOrNull {
                                            kotlin.math.abs(it.offset + it.size / 2f - y)
                                        }?.index
                                        if (target != null && target != index)
                                            change(if (target < index) "before" else "after", row.id, titles[target].id)
                                    }) { event, delta -> event.consume(); y += delta.y }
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
                    HorizontalDivider()
                }
            }
        }
    }
}
