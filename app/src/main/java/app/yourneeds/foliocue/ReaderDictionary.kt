package app.yourneeds.foliocue

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.DataInputStream
import java.io.InputStream
import java.text.Normalizer
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream

internal data class DictionaryEntry(val head: String, val senses: List<String>)
internal val dictionaryLanguages = listOf("de-de", "en-de", "de-en")

// Each block is independently compressed. Opening a word does not unpack the whole dictionary.
internal fun lookupDictionary(word: String, open: () -> InputStream): List<DictionaryEntry> {
    val selected = Normalizer.normalize(word.trim(), Normalizer.Form.NFC)
    if (selected.length !in 1..160) return emptyList()
    val pending = ArrayDeque(listOf(selected))
    val seen = mutableSetOf<String>()
    val result = mutableListOf<DictionaryEntry>()
    while (pending.isNotEmpty() && seen.size < 12) {
        val query = pending.removeFirst()
        if (!seen.add(query)) continue
        val folded = query.lowercase(Locale.ROOT)
        val slot = (CRC32().apply { update(folded.toByteArray(Charsets.UTF_8)) }.value % 256).toInt()
        val block = DataInputStream(open()).use { input ->
            require(input.readInt() == 0x414c4431)
            input.skipFully(slot * 4)
            val start = input.readInt()
            val end = input.readInt()
            input.skipFully(start - (12 + slot * 4))
            val bytes = ByteArray(end - start)
            input.readFully(bytes)
            JSONObject(GZIPInputStream(bytes.inputStream()).bufferedReader(Charsets.UTF_8).use { it.readText() })
        }
        val matches = if (block.has(query)) sequenceOf(query) else block.keys().asSequence().filter { it.lowercase(Locale.ROOT) == folded }
        for (head in matches) {
            val record = block.getJSONArray(head)
            val senses = record.getJSONArray(0)
            if (senses.length() > 0) result.add(DictionaryEntry(head, (0 until minOf(senses.length(),12)).map(senses::getString)))
            val lemmas = record.getJSONArray(1)
            for (i in 0 until lemmas.length()) pending.addLast(lemmas.getString(i))
        }
    }
    return result
}

private fun InputStream.skipFully(count: Int) {
    var remaining = count.toLong()
    require(remaining >= 0)
    while (remaining > 0) {
        val skipped = skip(remaining)
        if (skipped > 0) remaining -= skipped else {
            if (read() < 0) throw java.io.EOFException()
            remaining--
        }
    }
}

@Composable
internal fun ReaderDictionaryDialog(word: String, dismiss: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("reader", Context.MODE_PRIVATE) }
    var language by remember { mutableStateOf(prefs.getString("dictionary.language", "de-de").takeIf { it in dictionaryLanguages } ?: "de-de") }
    var entries by remember(word,language) { mutableStateOf<List<DictionaryEntry>?>(null) }
    var failed by remember(word,language) { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var showSource by remember { mutableStateOf(false) }
    LaunchedEffect(word,language) {
        try {
            entries = withContext(Dispatchers.IO) { lookupDictionary(word) { context.assets.open("lexicons/$language.ald", android.content.res.AssetManager.ACCESS_RANDOM) } }
        } catch (e: java.io.IOException) { failed = true }
    }
    val labels = listOf(stringResource(R.string.lookup_de), "English → Deutsch", "Deutsch → English")
    AlertDialog(onDismissRequest = dismiss, title = { Text(word) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box {
                OutlinedButton(onClick = { expanded = true }) { Text(labels[dictionaryLanguages.indexOf(language)]) }
                DropdownMenu(expanded, { expanded = false }) {
                    dictionaryLanguages.forEachIndexed { index, code ->
                        DropdownMenuItem(text = { Text(labels[index]) }, onClick = {
                            language = code
                            prefs.edit().putString("dictionary.language",code).apply()
                            expanded = false
                        })
                    }
                }
            }
            when {
                failed -> Text(stringResource(R.string.lookup_error))
                entries == null -> LinearProgressIndicator()
                entries!!.isEmpty() -> Text(stringResource(R.string.lookup_empty))
                else -> entries.orEmpty().forEach { entry ->
                    Text(entry.head, style = MaterialTheme.typography.titleMedium)
                    entry.senses.forEachIndexed { index, sense -> Text("${index + 1}. $sense") }
                }
            }
            TextButton(onClick = { showSource = !showSource }) { Text("Wiktionary · CC BY-SA 4.0") }
            if (showSource) {
                val notice = remember(context) { context.assets.open("lexicons/NOTICE.txt").bufferedReader().use { it.readText() } }
                Text(notice,style = MaterialTheme.typography.bodySmall)
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.lookup_back)) } })
}
