package app.yourneeds.foliocue

import java.io.File
import java.io.InputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.net.URI
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

private fun archiveEntry(file: File, path: String): InputStream? {
    val zip = ZipFile(file)
    try {
        val entry = zip.getEntry(path)
        if (entry != null) return object : java.io.FilterInputStream(zip.getInputStream(entry)) {
            override fun close() {
                try { super.close() } finally { zip.close() }
            }
        }
    } catch (failure: Exception) {
        zip.close()
        throw failure
    }
    zip.close()
    return null
}

private fun readXmlBytes(input: InputStream): ByteArray = input.use { stream ->
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = stream.read(buffer)
        if (count < 0) break
        require(result.size() + count <= 32 * 1024 * 1024) { "XML exceeds 32 MiB." }
        result.write(buffer, 0, count)
    }
    result.toByteArray()
}

internal fun xml(input: InputStream): Element = parseXml(readXmlBytes(input))

private fun parseXml(bytes: ByteArray): Element {
    val charset = when {
        bytes.take(2) == listOf(0xFE.toByte(), 0xFF.toByte()) -> Charsets.UTF_16
        bytes.take(2) == listOf(0xFF.toByte(), 0xFE.toByte()) -> Charsets.UTF_16
        bytes.firstOrNull() == 0.toByte() -> Charsets.UTF_16BE
        bytes.getOrNull(1) == 0.toByte() -> Charsets.UTF_16LE
        else -> Charsets.UTF_8
    }
    val source = bytes.toString(charset).removePrefix("\uFEFF")
        .replace(Regex("<!DOCTYPE\\s+html\\s*>", RegexOption.IGNORE_CASE), "")
    require(!source.contains("<!DOCTYPE", ignoreCase = true)) { "XML document types are unsupported." }
    val factory = DocumentBuilderFactory.newInstance()
    factory.isNamespaceAware = true
    val builder = factory.newDocumentBuilder()
    builder.setEntityResolver { _, _ -> throw IllegalArgumentException("External XML resource") }
    return builder.parse(InputSource(StringReader(source))).documentElement
}

internal fun Element.children(name: String) = (0 until childNodes.length)
    .mapNotNull { childNodes.item(it) as? Element }.filter { it.localName == name }

private fun Element.descendants(name: String) = getElementsByTagNameNS("*", name).let { nodes ->
    (0 until nodes.length).map { nodes.item(it) as Element }
}

internal const val BOOK_HOST = "epub.invalid"
private val literalPercent = Regex("%(?![0-9a-fA-F]{2})")
private val propertySeparator = Regex("\\s+")
private val audioCoverTypes = setOf("image/jpeg", "image/png", "image/gif", "image/webp")

internal fun resource(base: String, href: String): URI? = runCatching {
    val origin = URI("https", BOOK_HOST, "/$base", null)
    val reference = literalPercent.replace(href.replace(" ", "%20"), "%25")
    val uri = origin.resolve(reference).normalize()
    require(uri.scheme == "https" && uri.rawAuthority == BOOK_HOST && uri.rawQuery == null)
    require(uri.path.split('/').none { it == "." || it == ".." || '\\' in it })
    uri
}.getOrNull()

internal data class Item(val path: String, val type: String, val overlay: String)
internal data class Cue(val fragment: String?, val audio: String, val start: Int, val end: Int)
internal data class Section(val path: String, val label: String, val fragment: String? = null)

internal fun clock(value: String): Int? {
    val text = value.trim().removePrefix("npt=")
    val seconds = if (':' in text) text.split(':').map { it.toDoubleOrNull() ?: return null }
        .takeIf { it.size in 2..3 }?.fold(0.0) { total, next -> total * 60 + next } ?: return null
    else {
        val units = listOf("min" to 60.0, "ms" to 0.001, "h" to 3600.0, "s" to 1.0)
        val unit = units.firstOrNull { text.endsWith(it.first) }
        (text.removeSuffix(unit?.first.orEmpty()).toDoubleOrNull() ?: return null) * (unit?.second ?: 1.0)
    }
    return (seconds * 1000).takeIf { it.isFinite() && it in 0.0..Int.MAX_VALUE.toDouble() }
        ?.let { kotlin.math.round(it).toInt() }
}

internal data class AudioStream(val url: URI, val headers: Map<String, String>)

private val volumePrefix = Regex("^(?:vol(?:ume)?|band)\\.?\\s*(\\d+(?:[.,]\\d+)?)\\s*[-–—]\\s*", RegexOption.IGNORE_CASE)
private val seriesSuffix = Regex("\\s+\\((?:ein|eine)\\s+[^()]+?\\s+(\\d+)\\)$", RegexOption.IGNORE_CASE)

internal fun displayAudiobookTitle(value: String): String {
    val prefix = volumePrefix.find(value) ?: return value
    val title = value.substring(prefix.range.last + 1).trim()
    val suffix = seriesSuffix.find(title) ?: return title
    val volume = prefix.groupValues[1].toIntOrNull()
    return if (volume != null && suffix.groupValues[1].toIntOrNull() == volume) title.substring(0, suffix.range.first) else title
}

internal class Publication(
    fallbackTitle: String,
    private val resourceStream: (String) -> InputStream?,
    val audioStream: ((String) -> AudioStream)? = null,
    preferredTitle: String? = null,
    private val chapterIndex: ChapterIndex? = null,
) {
    constructor(file: File, preferredTitle: String? = null) :
        this(file.nameWithoutExtension, { path -> archiveEntry(file, path) }, preferredTitle = preferredTitle,
            chapterIndex = ChapterIndex(file, archive = true))
    val cover: String?
    val audiobookCover: String?
    val author: String
    val description: String
    val narrationDurationSeconds: Long?
    val packageSpineStep: Int
    private val manifest: Map<String, Item>
    private val packageRevision: String
    val title: String
    val audioOnly: Boolean
    val spine: List<Item>
    val contents: List<Section>
    val mime: Map<String, String>
    private val sharedOverlays: Set<String>
    private val overlayDurations = mutableMapOf<String, Long>()
    private val pendingCues = mutableMapOf<Item, FutureTask<List<Cue>>>()
    private val silentSections = mutableSetOf<Item>()
    private var bufferedChapters: Map<Int, List<Cue>> = emptyMap()
    private var bufferedLocations: Map<Int, NarratedPage> = emptyMap()
    fun keepBufferedChapters(window: ListeningWindow) {
        synchronized(narratedChapters) {
            bufferedLocations = window.chapters.keys.mapNotNull { i ->
                (narratedChapters[i] ?: bufferedLocations[i])?.let { i to it }
            }.toMap()
        }
        synchronized(recentCues) { bufferedChapters = window.chapters }
    }
    fun clearBufferedChapters() {
        synchronized(recentCues) { bufferedChapters = emptyMap() }
        synchronized(narratedChapters) { bufferedLocations = emptyMap() }
    }
    private val recentCues = object : LinkedHashMap<Item, List<Cue>>(3, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Item, List<Cue>>?) = size > 2
    }
    private val narratedChapters = object : LinkedHashMap<Int, NarratedPage>(3, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, NarratedPage>?) = size > 2
    }
    private val sectionStarts = object : LinkedHashMap<String, Map<String, Long>>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, Long>>?) = size > 3
    }
    init {
        val container = xml(resourceStream("META-INF/container.xml") ?: error("EPUB container"))
        val packagePath = container.descendants("rootfile").first().getAttribute("full-path")
        val packageBytes = readXmlBytes(resourceStream(packagePath) ?: error("EPUB package"))
        packageRevision = if (chapterIndex != null) xmlDigest(packageBytes) else ""
        val opf = parseXml(packageBytes)
        val embeddedTitle = opf.descendants("title").firstOrNull()?.textContent?.trim().orEmpty().ifBlank { fallbackTitle }
        author = opf.descendants("creator").joinToString(", ") { it.textContent.trim() }
        description = opf.descendants("description").firstOrNull()?.textContent?.trim().orEmpty()
        val entries = opf.children("manifest").single().children("item")
        manifest = entries.mapNotNull { element ->
            resource(packagePath, element.getAttribute("href"))?.let {
                element.getAttribute("id") to Item(it.path.removePrefix("/"),
                    element.getAttribute("media-type"), element.getAttribute("media-overlay"))
            }
        }.toMap()
        mime = manifest.values.associate { it.path to it.type }
        val spineElement = opf.children("spine").single()
        val mediaDurations = opf.descendants("meta").filter { it.getAttribute("property") == "media:duration" }
        narrationDurationSeconds = mediaDurations.firstOrNull { it.getAttribute("refines").isBlank() }
            ?.let { clock(it.textContent.trim()) }?.takeIf { it > 0 }?.let { (it + 500L) / 1000L }
        mediaDurations.forEach { meta ->
            val target = meta.getAttribute("refines").removePrefix("#")
            if (target.isNotBlank()) clock(meta.textContent.trim())?.let { overlayDurations[target] = it.toLong() }
        }
        packageSpineStep = (0 until opf.childNodes.length).map { opf.childNodes.item(it) }
            .filterIsInstance<Element>().indexOf(spineElement).let { (it + 1) * 2 }
        val coverId = opf.descendants("meta").firstOrNull { it.getAttribute("name") == "cover" }
            ?.getAttribute("content")
        val audioCoverIds = entries.mapNotNull { entry ->
            val properties = entry.getAttribute("properties").split(propertySeparator)
            entry.getAttribute("id").takeIf { "storyteller:audio-cover-image" in properties && "cover-image" !in properties }
        }
        cover = (entries.firstOrNull { "cover-image" in it.getAttribute("properties").split(propertySeparator) }
            ?.getAttribute("id") ?: coverId?.takeUnless { it in audioCoverIds })?.let { manifest[it]?.path }
        audiobookCover = audioCoverIds.firstNotNullOfOrNull { id ->
            manifest[id]?.takeIf { it.path != cover && it.type.lowercase() in audioCoverTypes }?.path
        }
        spine = spineElement.children("itemref").map { manifest[it.getAttribute("idref")] ?: error("EPUB spine reference") }
        // Audilege Server wraps bare audio in synthetic EPUB chapters for playback.
        audioOnly = manifest["a0"]?.let { it.path.startsWith("track0.") && it.type.startsWith("audio/") } == true &&
            spine.isNotEmpty() && spine.withIndex().all { (index, chapter) ->
                chapter.path == "$index.xhtml" && chapter.overlay == "s$index" && manifest["s$index"]?.path == "$index.smil"
            }
        val displayTitle = preferredTitle?.takeIf(String::isNotBlank) ?: embeddedTitle
        title = if (audioOnly) displayAudiobookTitle(displayTitle) else displayTitle
        sharedOverlays = spine.filter { it.overlay.isNotEmpty() }.groupingBy { it.overlay }
            .eachCount().filterValues { it > 1 }.keys
        require(spine.isNotEmpty()) { "Das EPUB enthält keine lesbaren Kapitel." }
        val nav = entries.firstOrNull { "nav" in it.getAttribute("properties").split(Regex("\\s+")) }
            ?.let { manifest[it.getAttribute("id")] }
        contents = nav?.let { item ->
            runCatching {
                xml(resourceStream(item.path) ?: error("EPUB navigation")).descendants("nav")
                    .firstOrNull { it.getAttributeNS("http://www.idpf.org/2007/ops", "type") == "toc" }
                    ?.descendants("a")?.mapNotNull { anchor ->
                        resource(item.path, anchor.getAttribute("href"))?.let { uri ->
                            Section(uri.path.removePrefix("/"), anchor.textContent.trim(), uri.fragment)
                        }
                    }?.filter { section -> spine.any { it.path == section.path } }
            }.getOrNull()
        }.orEmpty().ifEmpty { spine.map { item -> Section(item.path, "") } }
    }

    fun open(path: String): InputStream? = if (path in mime) resourceStream(path) else null

    private fun <T> indexedXml(kind: String, chapter: Item, path: String, dependency: String,
                               decode: (DataInputStream) -> T, encode: (DataOutputStream, T) -> Unit,
                               parse: (Element) -> T): T {
        fun source() = open(path) ?: throw java.io.IOException("Missing EPUB resource: $path")
        val index = chapterIndex ?: return parse(xml(source()))
        val localRevision = index.localRevision(path)
        // A server can replace resources under the same file ID. Validate the actual XML bytes
        // when there is no local ZIP central-directory fingerprint.
        val bytes = if (localRevision == null) readXmlBytes(source()) else null
        val revision = localRevision ?: xmlDigest(requireNotNull(bytes))
        val signature = keyOf(listOf(packageRevision, path, dependency, revision).joinToString("\u0000"))
        return index.get(kind, chapter.path, signature, decode, encode) {
            parse(parseXml(bytes ?: readXmlBytes(source())))
        }
    }

    fun chapterTitle(index: Int): String? {
        val path = spine.getOrNull(index)?.path ?: return null
        return contents.firstNotNullOfOrNull { section -> section.label.takeIf { section.path == path && it.isNotBlank() } }
    }

    fun prepareNarrationLocations(chapter: Int, cues: List<Cue>) {
        if (cues.isEmpty() || synchronized(narratedChapters) {
            bufferedLocations[chapter]?.let { narratedChapters[chapter] = it }
            narratedChapters.containsKey(chapter)
        }) return
        val ids = cues.mapNotNullTo(mutableSetOf()) { it.fragment }
        val item = spine[chapter]
        val page = indexedXml("locations-v1", item, item.path, narrationAnchorSignature(ids),
            NarratedPage::readFrom, { output, value -> value.writeTo(output) }) { root ->
            val sentences = mutableMapOf<String, String>()
            NarratedPage(narrationLocations(root, ids, sentences), sentences)
        }
        val keep = synchronized(recentCues) { chapter in bufferedChapters }
        synchronized(narratedChapters) {
            narratedChapters[chapter] = page
            if (keep) bufferedLocations = bufferedLocations + (chapter to page)
        }
    }

    fun narratedCfi(chapter: Int, anchor: String?): String? =
        synchronized(narratedChapters) { narratedChapters[chapter]?.locations?.get(anchor) }

    fun sentenceGroups(chapter: Int): Map<String, String> =
        synchronized(narratedChapters) { narratedChapters[chapter]?.sentences.orEmpty() }

    /** Cheap navigation hint. Network and parse failures must remain retryable. */
    fun mayHaveNarration(index: Int): Boolean {
        val item = spine.getOrNull(index) ?: return false
        return item.overlay in manifest && synchronized(recentCues) { item !in silentSections }
    }

    /** Verify candidate overlays on the caller's IO dispatcher, in the requested direction. */
    fun findNarratedSection(start: Int, direction: Int): Int? {
        require(direction == 1 || direction == -1)
        var index = start
        while (index in spine.indices) {
            if (mayHaveNarration(index) && cues(spine[index]).isNotEmpty()) return index
            index += direction
        }
        return null
    }

    fun nextSectionUsesAudio(index: Int, audio: String): Boolean {
        val next = findNarratedSection(index + 1, 1) ?: return false
        return cues(spine[next]).any { it.audio == audio }
    }

    fun cues(chapter: Item): List<Cue> {
        val request = synchronized(recentCues) {
            recentCues[chapter]?.let { return it }
            if (bufferedChapters.isNotEmpty()) bufferedChapters[spine.indexOf(chapter)]?.let { return it }
            pendingCues.getOrPut(chapter) { FutureTask { readCues(chapter) } }
        }
        request.run()
        try {
            val result = request.get()
            synchronized(recentCues) {
                recentCues[chapter] = result
                if (result.isEmpty()) silentSections.add(chapter)
            }
            return result
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } finally {
            synchronized(recentCues) { if (request.isDone) pendingCues.remove(chapter, request) }
        }
    }

    private fun readCues(chapter: Item): List<Cue> {
        val overlay = manifest[chapter.overlay] ?: return emptyList()
        val cues = indexedXml("timings-v1", chapter, overlay.path, "", ::readChapterCues, ::writeChapterCues) { root ->
            parseCues(chapter, overlay, root)
        }
        val starts = HashMap<String, Long>()
        var elapsed = 0L
        for (cue in cues) {
            cue.fragment?.let { starts.putIfAbsent(it, elapsed) }
            elapsed += cue.end - cue.start
        }
        synchronized(sectionStarts) {
            sectionStarts[chapter.path] = starts
            // Some EPUBs split one SMIL across several spine documents.
            if (chapter.overlay !in sharedOverlays) overlayDurations[chapter.overlay] = elapsed
        }
        return cues
    }

    private fun parseCues(chapter: Item, overlay: Item, root: Element): List<Cue> =
        root.descendants("par").mapNotNull { par ->
            val text = par.children("text").firstOrNull() ?: return@mapNotNull null
            val audio = par.children("audio").firstOrNull() ?: return@mapNotNull null
            val target = resource(overlay.path, text.getAttribute("src")) ?: return@mapNotNull null
            val sound = resource(overlay.path, audio.getAttribute("src"))?.path?.removePrefix("/") ?: return@mapNotNull null
            if (target.path.removePrefix("/") != chapter.path || mime[sound]?.startsWith("audio/") != true) return@mapNotNull null
            val start = audio.getAttribute("clipBegin").ifBlank { "0" }.let(::clock) ?: return@mapNotNull null
            val end = clock(audio.getAttribute("clipEnd")) ?: return@mapNotNull null
            if (end <= start) return@mapNotNull null
            Cue(target.fragment, sound, start, end)
        }

    /** Declared duration, without reading the whole media overlay to follow an episode timestamp. */
    fun sectionDurationMs(index: Int): Long? = synchronized(sectionStarts) {
        val overlay = spine.getOrNull(index)?.overlay ?: return null
        if (overlay in sharedOverlays) null else overlayDurations[overlay]
    }

    /** Remaining audio after this chapter without downloading additional overlays. */
    fun narrationAfter(index: Int): Long? = synchronized(sectionStarts) {
        var remaining = 0L
        for (i in index + 1 until spine.size) {
            val overlay = spine[i].overlay
            if (overlay.isEmpty()) continue
            if (overlay in sharedOverlays) return null
            remaining += overlayDurations[overlay] ?: return null
        }
        remaining
    }

    /** BookOrbit counts elapsed clip durations across all sections, independent of per-track timestamps. */
    fun narrationSeconds(index: Int, anchor: String): Double? = synchronized(sectionStarts) {
        val within = sectionStarts[spine[index].path]?.get(anchor) ?: return null
        var total = within
        for (i in 0 until index) {
            val chapter = spine[i]
            if (chapter.overlay.isEmpty()) continue
            if (chapter.overlay in sharedOverlays) return null
            total += overlayDurations[chapter.overlay] ?: return null
        }
        total / 1000.0
    }
}
