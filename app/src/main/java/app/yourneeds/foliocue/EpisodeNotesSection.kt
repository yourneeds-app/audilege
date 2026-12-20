package app.yourneeds.foliocue

import android.text.Html
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val markup = Regex("""(?i)<(?:p|br|div|a|strong|em|b|i|ul|ol|li|span|blockquote|h[1-6])\b""")

private fun episodeText(raw: String): String {
    // Older servers sometimes send HTML. Plain feed text must retain its line breaks.
    val plain = if (markup.containsMatchIn(raw)) Html.fromHtml(raw, Html.FROM_HTML_MODE_COMPACT).toString() else raw
    return plain.replace("\r\n", "\n").replace('\r', '\n').trim().replace(Regex("""\n{3,}"""), "\n\n")
}

@Composable
internal fun EpisodeNotesSection(book: BookDetail, offline: Boolean, busy: Boolean, open: (ReaderTarget) -> Unit) {
    val online = book.onlineBook
    val current = online?.detail?.episodeNotes
    val identity = online?.catalog?.statisticsIdentity
    val file = book.localFile
    val cached by key(file, identity) {
        produceState<EpisodeNotes?>(null, offline, current) {
            value = if (offline && current == null && identity != null) {
                withContext(Dispatchers.IO) { EpisodeNoteCache.read(file, identity) }
            } else null
        }
    }
    val notes = current ?: cached ?: book.entry.episodeNotes
    val raw = notes?.description ?: online?.detail?.description.orEmpty().ifBlank { book.publication?.description.orEmpty() }
    val text = remember(raw) { episodeText(raw) }
    val summary = notes?.summary.orEmpty()
    if (text.isBlank() && summary.isBlank()) return

    val styles = TextLinkStyles(style = SpanStyle(color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline))
    val handler = LocalUriHandler.current
    val onTime by rememberUpdatedState(open)
    val publication = book.publication
    val annotated = remember(text, styles, handler, publication, busy) {
        buildAnnotatedString {
            append(text)
            for ((start, url) in episodeLinks(text)) {
                addLink(LinkAnnotation.Clickable(url, styles) { runCatching { handler.openUri(url) } }, start, start + url.length)
            }
            if (publication != null && !busy) {
                for ((range, millis) in episodeTimecodes(text)) {
                    val target = podcastTarget(publication, millis) ?: continue
                    addLink(LinkAnnotation.Clickable("time-" + millis, styles) { onTime(target) }, range.first, range.last + 1)
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.about_episode), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium)
        if (summary.isNotBlank() && summary != text) {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.episode_summary), style = MaterialTheme.typography.labelLarge)
                    Text(summary, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (text.isNotBlank()) {
            // Expanded touch targets would make the next line of plain text seek to a nearby
            // timestamp. Keep native link semantics and restrict hit testing to the text itself.
            val configuration = LocalViewConfiguration.current
            val inlineLinks = remember(configuration) {
                object : ViewConfiguration by configuration {
                    override val minimumTouchTargetSize = DpSize.Zero
                }
            }
            CompositionLocalProvider(LocalViewConfiguration provides inlineLinks) {
                Text(annotated, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
