package app.yourneeds.foliocue

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.roundToInt

internal const val PODCAST_GUIDE_PATH = "podcast-guide.json"
internal data class EpisodePassage(val text: String, val millis: Int?)
internal data class EpisodeGuide(val chapters: List<EpisodePassage>, val transcript: List<EpisodePassage>)

internal fun episodeGuideFile(book: File) = File(book.parentFile,book.name + ".episode.json")

internal fun readPodcastGuide(stream: InputStream): JSONObject = stream.bufferedReader(Charsets.UTF_8).use { reader ->
    val buffer = CharArray(8192)
    val body = StringBuilder()
    while (true) {
        val read = reader.read(buffer)
        if (read < 0) break
        if (body.length + read > 5 * 1024 * 1024) throw IOException("Episode guide exceeds size limit")
        body.append(buffer, 0, read)
    }
    try { JSONObject(body.toString()) }
    catch (e: org.json.JSONException) { throw IOException("Invalid episode guide", e) }
}

internal fun cachePodcastGuide(book: File, data: JSONObject) {
    if (!book.isFile) return
    val partial = File.createTempFile("episode-", ".part", book.parentFile)
    try {
        partial.writeText(data.toString())
        Files.move(partial.toPath(), episodeGuideFile(book).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally { partial.delete() }
}

internal fun decodeEpisodeGuide(data: JSONObject): EpisodeGuide {
    fun rows(key: String): List<EpisodePassage> {
        val array = data.optJSONArray(key) ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val row = array.optJSONObject(index) ?: return@mapNotNull null
            val label = row.optString("text").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val time = row.optDouble("start").takeIf { it.isFinite() && it >= 0 && it < Int.MAX_VALUE / 1000.0 }
            EpisodePassage(label, time?.let { (it * 1000).roundToInt() })
        }
    }
    return EpisodeGuide(rows("chapters"), rows("transcript"))
}

internal fun podcastTarget(book: Publication, millis: Int): ReaderTarget? {
    var offset = millis.toLong()
    for (index in book.spine.indices) {
        // Server-created podcast EPUBs declare each section's exact clip duration in the package.
        val duration = book.sectionDurationMs(index) ?: return null
        if (offset in 0 until duration) return ReaderTarget(index, audioMs = offset.toInt())
        offset -= duration
    }
    return null
}

@Composable
internal fun PodcastGuideDialog(book: Publication, file: File, online: OnlineBook?, open: (ReaderTarget) -> Unit, dismiss: () -> Unit) {
    var guide by remember(book) { mutableStateOf<EpisodeGuide?>(null) }
    var failed by remember(book) { mutableStateOf(false) }
    var attempt by remember(book) { mutableIntStateOf(0) }
    var query by remember(book) { mutableStateOf("") }
    var transcriptTab by remember(book) { mutableStateOf(false) }
    LaunchedEffect(book, attempt) {
        failed = false
        guide = try {
            withContext(Dispatchers.IO) {
                val remote = if (online?.detail?.hasPodcastGuide == true) {
                    try { online.catalog.podcastGuide(online.detail.id) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                } else null
                if (remote != null && file.isFile) {
                    try { cachePodcastGuide(file,remote) } catch (_: IOException) { /* Read the current copy anyway. */ }
                }
                val cached = episodeGuideFile(file)
                val data = remote ?: cached.takeIf(File::isFile)?.inputStream()?.use(::readPodcastGuide)
                    ?: book.open(PODCAST_GUIDE_PATH)?.use(::readPodcastGuide)
                data?.let(::decodeEpisodeGuide)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
        failed = guide == null
        transcriptTab = guide?.chapters?.isEmpty() == true
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.podcast_guide)) },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.close)) } },
        text = {
            val data = guide
            if (failed) TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.podcast_guide_retry)) }
            else if (data == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (data.chapters.isNotEmpty() && data.transcript.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!transcriptTab, { transcriptTab = false }, { Text(stringResource(R.string.podcast_chapters)) })
                        FilterChip(transcriptTab, { transcriptTab = true }, { Text(stringResource(R.string.podcast_transcript)) })
                    }
                }
                if (transcriptTab) OutlinedTextField(query, { query = it }, singleLine = true,
                    label = { Text(stringResource(R.string.podcast_search_transcript)) }, modifier = Modifier.fillMaxWidth())
                val rows = remember(data, transcriptTab, query) {
                    if (transcriptTab) data.transcript.filter { it.text.contains(query.trim(), ignoreCase = true) }
                    else data.chapters
                }
                if (rows.isEmpty()) Text(stringResource(R.string.reader_no_hits))
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(rows) { passage ->
                        val target = remember(book, passage.millis) { passage.millis?.let { podcastTarget(book, it) } }
                        if (target == null) Text(passage.text, Modifier.padding(vertical = 6.dp))
                        else TextButton(onClick = { open(target) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(clockLabel(passage.millis!!.toLong()), style = MaterialTheme.typography.labelMedium)
                                Text(passage.text, color = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }
        })
}
