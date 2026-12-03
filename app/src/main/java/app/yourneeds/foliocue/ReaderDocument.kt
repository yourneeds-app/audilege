package app.yourneeds.foliocue

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.SequenceInputStream

// For familiar XHTML headers the WebView can use the configured appearance on its first
// layout. Unusual encodings, large headers and other markup use the DOM-based fallback.
private val endOfHead = Regex("</head\\s*>\\s*(?=<body[\\s>])", RegexOption.IGNORE_CASE)
private val complexHeader = Regex("<!--|<!\\[CDATA\\[|<(?:script|style|template|noscript)\\b", RegexOption.IGNORE_CASE)
private val headerCharset = Charsets.ISO_8859_1

internal fun readerDocument(source: InputStream, css: String): InputStream {
    val prefix = ByteArray(8192)
    var used = 0
    try {
        while (used < prefix.size) {
            val n = source.read(prefix, used, prefix.size - used)
            if (n <= 0) break
            used += n
        }
        val head = String(prefix, 0, used, headerCharset)
        val split = endOfHead.find(head)?.range?.first
        if (split == null || complexHeader.containsMatchIn(head.substring(0, split)))
            return SequenceInputStream(ByteArrayInputStream(prefix, 0, used), source)
        val style = "<style id=\"foliocue-page-style\">$css</style>".toByteArray(Charsets.US_ASCII)
        val styled = prefix.copyOf(split) + style + prefix.copyOfRange(split, used)
        return SequenceInputStream(ByteArrayInputStream(styled), source)
    } catch (e: Exception) {
        source.close()
        throw e
    }
}
