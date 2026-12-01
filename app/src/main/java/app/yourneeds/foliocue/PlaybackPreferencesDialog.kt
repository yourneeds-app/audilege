package app.yourneeds.foliocue

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlin.math.roundToInt

@Composable
internal fun ListeningHistoryDialog(book: Publication, journal: PlaybackJournal, restore: (PlaybackPoint) -> Unit, close: () -> Unit) {
    val points = remember(journal) { journal.history().filter { it.chapter in book.spine.indices } }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.audio_history)) }, text = {
        if (points.isEmpty()) Text(stringResource(R.string.audio_history_empty))
        else LazyColumn(Modifier.heightIn(max = 440.dp)) {
            items(points) { point ->
                TextButton(onClick = { restore(point) }) {
                    Column(Modifier.fillMaxWidth()) {
                        val chapter = book.chapterTitle(point.chapter) ?: stringResource(R.string.audio_chapter, point.chapter + 1)
                        Text("$chapter · ${clockLabel(point.elapsedMs.toLong())}")
                        Text(stringResource(point.reason.label) + " · " +
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(point.at)),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } })
}

@Composable
internal fun PlaybackPreferencesDialog(prefs: SharedPreferences, journal: PlaybackJournal, speed: Float, aligned: Boolean,
                                      setSpeed: (Float) -> Unit, close: () -> Unit) {
    var intro by remember(journal) { mutableIntStateOf(journal.introSeconds) }
    var sentence by remember { mutableStateOf(prefs.getBoolean("sentenceResume", false)) }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.audio_preferences)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val label = stringResource(if (journal.podcast) R.string.audio_show_speed else R.string.audio_book_speed)
            Text(label + " · " + NumberFormat.getNumberInstance().format(speed.toDouble()) + "×")
            Slider(value = speed, onValueChange = { setSpeed((it * 20).roundToInt() / 20f) }, valueRange = .75f..2f, steps = 24,
                modifier = Modifier.semantics { contentDescription = label })
            if (journal.podcast) {
                val introLabel = stringResource(R.string.audio_skip_intro)
                Text(introLabel + " · " + stringResource(R.string.audio_intro_seconds, intro))
                Slider(value = intro.toFloat(), onValueChange = { intro = (it / 5).roundToInt() * 5 },
                    onValueChangeFinished = { journal.introSeconds = intro }, valueRange = 0f..180f, steps = 35,
                    modifier = Modifier.semantics { contentDescription = introLabel })
            }
            if (aligned) {
                Row(Modifier.fillMaxWidth().toggleable(sentence, role = Role.Switch) {
                    sentence = it
                    prefs.edit().putBoolean("sentenceResume", it).apply()
                }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.audio_resume_sentence), Modifier.weight(1f))
                    Switch(checked = sentence, onCheckedChange = null)
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } })
}
