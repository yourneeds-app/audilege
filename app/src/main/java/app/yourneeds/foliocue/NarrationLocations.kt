package app.yourneeds.foliocue

import org.w3c.dom.Element
import org.w3c.dom.Node

/** Content-document CFIs at the start of each overlay target, in the EPUB's own DOM. */
internal fun narrationLocations(root: Element, anchors: Set<String>, sentences: MutableMap<String, String>? = null): Map<String, String> {
    val locations = mutableMapOf<String, String>()
    val plain = sentences?.let { StringBuilder() }
    val ungrouped = mutableMapOf<String, Int>()
    fun visit(element: Element, path: String, enclosingSentence: String): String? {
        val type = element.getAttributeNS("http://www.idpf.org/2007/ops", "type").ifEmpty { element.getAttribute("epub:type") }
        val sentence = if ("storyteller:sentence-span" in type.split(' ')) path else enclosingSentence
        val offsetBefore = plain?.length ?: 0
        var firstText: String? = null
        var elements = 0
        var textOffset = 0
        for (index in 0 until element.childNodes.length) {
            val child = element.childNodes.item(index)
            when (child.nodeType) {
                Node.ELEMENT_NODE -> {
                    elements++
                    textOffset = 0
                    val descendant = visit(child as Element, "$path/${2 * elements}", sentence)
                    if (firstText == null) firstText = descendant
                }
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    val value = child.nodeValue.orEmpty()
                    plain?.append(value)
                    if (firstText == null) {
                        val offset = value.indexOfFirst { !it.isWhitespace() }
                        if (offset >= 0) firstText = "$path/${2 * elements + 1}:${textOffset + offset}"
                    }
                    textOffset += value.length
                }
            }
        }
        val id = element.getAttribute("id")
        if (id in anchors && path.isNotEmpty()) {
            locations.putIfAbsent(id, firstText ?: path)
            if (sentence.isNotEmpty()) sentences?.put(id, sentence)
            else if (plain != null) ungrouped[id] = offsetBefore
        }
        when (element.localName ?: element.tagName) {
            "p", "div", "br", "li", "h1", "h2", "h3" -> plain?.append('\n')
        }
        return firstText
    }
    visit(root, "", "")
    if (plain != null && plain.isNotEmpty() && ungrouped.isNotEmpty()) {
        val language = root.getAttribute("lang").ifEmpty { root.getAttribute("xml:lang") }
        val breaks = java.text.BreakIterator.getSentenceInstance(java.util.Locale.forLanguageTag(language))
        breaks.setText(plain.toString())
        var sentenceStart = breaks.first()
        var sentenceEnd = breaks.next()
        for ((anchor, original) in ungrouped.entries.sortedBy { it.value }) {
            var start = original
            while (start < plain.length && plain[start].isWhitespace()) start++
            while (sentenceEnd != java.text.BreakIterator.DONE && sentenceEnd <= start) {
                sentenceStart = sentenceEnd
                sentenceEnd = breaks.next()
            }
            if (start < plain.length) sentences?.put(anchor, "text:$sentenceStart")
        }
    }
    return locations
}
