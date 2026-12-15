package app.yourneeds.foliocue

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioRouting
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.view.GestureDetector
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File
import java.util.UUID
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import org.json.JSONObject

private const val SELECTION_ACTION = 0x415544

internal enum class HighlightUnit(val wire: String, val label: Int) {
    Word("word", R.string.highlight_word),
    Phrase("phrase", R.string.highlight_phrase),
    Sentence("sentence", R.string.highlight_sentence),
}

internal class ReaderPage(
    context: Context,
    publication: Publication,
    private val chapter: Item,
    private val fragment: String?,
    private val previousScroll: Int,
    private val startingCfi: String?,
    initialStyle: ReaderStyle,
    initialReadAlong: Boolean,
    private val measurement: ReaderMeasurement? = null,
    private val chapterLink: (String, String?) -> Unit,
    private val position: (Int) -> Unit,
) : WebView(context) {
    private val host = "${UUID.randomUUID()}.$BOOK_HOST"
    private var documentReady = false
    private var restoreOnLayout = false
    private var initialized = false
    private var touchScrolling = false
    private var followAudio = true
    private var paged = false
    private var pageIndex = 0
    val readingOffset get() = if (paged) -1 - pageIndex else scrollY
    var onPages: (Int, Int) -> Unit = { _, _ -> }
    val chapterPath get() = chapter.path
    val isReady get() = initialized
    var onReadingActivity: () -> Unit = {}
    var onPageTap: () -> Unit = {}
    var onBrowse: () -> Unit = {}
    var onPassage: (PagePassage) -> Unit = {}
    var selectionStart: PagePassage? = null
    var onTurnAtEdge: (Int) -> Unit = {}
    var onPageError: () -> Unit = {}
    private var css = ""
    private var appliedStyle: ReaderStyle? = null
    private var deferredParagraphs = false
    private data class Mark(val index: Int, val positionMs: Int, val delayMs: Int, val unit: HighlightUnit)
    private var currentMark = Mark(-1, 0, 0, HighlightUnit.Word)
    private var submittedMark: Mark? = null
    private var nextMarkMs = 0L
    private var markInFlight = false
    private var timelineRows: String? = null
    private var closed = false
    private var pageDrawPending = false
    private var markPreparing = false
    private var markDrawPending = false
    private var measuredMark = false
    private var documentFailed = false
    private var readyToShow: (() -> Unit)? = null
    private var selectionMode: android.view.ActionMode? = null
    private var savedNotes = "[]"
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true
        override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
            selectionStart?.let { start ->
                val density=resources.displayMetrics.density
                extendPassage(start,event.x/density,event.y/density,onPassage)
                return true
            }
            val x = event.x / width.coerceAtLeast(1)
            if (paged && (x < 0.20f || x > 0.80f)) turn(if (x < 0.20f) -1 else 1)
            else onPageTap()
            return true
        }
        override fun onScroll(first: MotionEvent?, current: MotionEvent, dx: Float, dy: Float): Boolean {
            if (kotlin.math.abs(dy) > kotlin.math.abs(dx)) {
                touchScrolling = true
                if (followAudio) onBrowse()
            }
            return false
        }
        override fun onLongPress(event: MotionEvent) {
            val density = resources.displayMetrics.density
            val x = event.x / density
            val y = event.y / density
            postDelayed({ if (!closed && selectionMode == null && isAttachedToWindow) passageAt(x,y,null,onPassage) }, 250)
        }
    })

    init {
        setBackgroundColor(Color.WHITE)
        @Suppress("SetJavaScriptEnabled")
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.domStorageEnabled = false
        settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        appearance(initialStyle, initialReadAlong)
        val initialCss = css
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (request.isForMainFrame && uri.scheme == "https" && uri.host == host) {
                    chapterLink(uri.path.orEmpty().removePrefix("/"), uri.fragment)
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val uri = request.url
                val path = uri.path.orEmpty().removePrefix("/")
                val type = publication.mime[path]
                val stream = if (uri.scheme == "https" && uri.host == host && uri.port == -1 &&
                    type != null && (!request.isForMainFrame || path == chapter.path)) {
                    runCatching { publication.open(path) }.getOrNull()
                } else null
                if (stream == null) return WebResourceResponse("text/plain", "utf-8", 404,
                    "Not Found", emptyMap(), null)
                if (request.isForMainFrame) measurement?.mark("xhtml")
                return WebResourceResponse(
                    if (type == "application/xhtml+xml") "text/html" else type,
                    null, 200, "OK",
                    mapOf("Content-Security-Policy" to "default-src 'none'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; base-uri 'none'; form-action 'none'"),
                    if (request.isForMainFrame && (type == "application/xhtml+xml" || type == "text/html"))
                        readerDocument(stream, initialCss) else stream,
                )
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) {
                    documentFailed = true
                    measurement?.mark("error")
                    onPageError()
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (!documentFailed) measurement?.mark("document")
                evaluateJavascript(context.assets.open("reader-selection.js").bufferedReader().use { it.readText() }, null)
                evaluateJavascript(context.assets.open("reader-pages.js").bufferedReader().use { it.readText() }, null)
                evaluateJavascript(context.assets.open("reader-sync-core.js").bufferedReader().use { it.readText() }, null)
                evaluateJavascript(context.assets.open("reader-highlight.js").bufferedReader().use { it.readText() }, null)
                submittedMark = null
                documentReady = true
                restoreOnLayout = true
                applyAppearance()
                layoutPage()
            }
        }
        loadUrl(Uri.Builder().scheme("https").authority(host).path("/${chapter.path}").build().toString())
    }

    fun whenReady(action: () -> Unit) {
        if (initialized) action() else readyToShow = action
    }

    override fun startActionMode(callback: android.view.ActionMode.Callback, type: Int): android.view.ActionMode? {
        val wrapper = object : android.view.ActionMode.Callback2() {
            override fun onCreateActionMode(mode: android.view.ActionMode, menu: android.view.Menu): Boolean {
                if (!callback.onCreateActionMode(mode,menu)) return false
                selectionMode = mode
                menu.add(0, SELECTION_ACTION, 0, R.string.reader_passage).setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
                return true
            }
            override fun onPrepareActionMode(mode: android.view.ActionMode, menu: android.view.Menu) = callback.onPrepareActionMode(mode,menu)
            override fun onActionItemClicked(mode: android.view.ActionMode, item: android.view.MenuItem): Boolean {
                if (item.itemId != SELECTION_ACTION) return callback.onActionItemClicked(mode,item)
                passageAt(0f,0f,null) { passage -> mode.finish(); onPassage(passage) }
                return true
            }
            override fun onDestroyActionMode(mode: android.view.ActionMode) {
                if (selectionMode === mode) selectionMode = null
                callback.onDestroyActionMode(mode)
            }
            override fun onGetContentRect(mode: android.view.ActionMode, view: android.view.View, outRect: android.graphics.Rect) {
                if (callback is android.view.ActionMode.Callback2) callback.onGetContentRect(mode,view,outRect)
                else super.onGetContentRect(mode,view,outRect)
            }
        }
        return super.startActionMode(wrapper,type)
    }

    fun paintNotes(marks: List<ReaderTarget>) {
        val rows = org.json.JSONArray()
        marks.filter { it.endCfi != null }.forEach { rows.put(org.json.JSONArray(listOf(it.cfi,it.endCfi,it.quote))) }
        savedNotes = rows.toString()
        if (initialized) evaluateJavascript("window.audilegeSelection && window.audilegeSelection.paint($savedNotes)",null)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = event.x
            downY = event.y
            onReadingActivity()
        }
        gestures.onTouchEvent(event)
        if (paged && event.actionMasked == MotionEvent.ACTION_UP) {
            val dx = event.x - downX
            if (kotlin.math.abs(dx) >= 40 * resources.displayMetrics.density &&
                kotlin.math.abs(dx) > kotlin.math.abs(event.y - downY) * 1.5f) {
                turn(if (dx < 0) 1 else -1)
            }
        }
        return super.onTouchEvent(event)
    }
    private var downX = 0f
    private var downY = 0f

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
            action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
            if (paged) {
                turn(if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1)
                return true
            }
            touchScrolling = true
            onReadingActivity()
            if (followAudio) onBrowse()
        }
        return super.performAccessibilityAction(action, arguments)
    }

    fun setFollowing(enabled: Boolean) {
        followAudio = enabled
        if (enabled) touchScrolling = false
    }

    fun turn(direction: Int) {
        onReadingActivity()
        onBrowse()
        touchScrolling = true
        if (paged) {
            evaluateJavascript("window.audilegePages && window.audilegePages.turn($direction)") { moved ->
                if (closed) return@evaluateJavascript
                if (moved == "false") onTurnAtEdge(direction)
                if (moved == "true") refreshPages(save = true)
            }
        } else if (!canScrollVertically(direction)) onTurnAtEdge(direction)
        else scrollBy(0, (height * 0.90f).toInt() * direction)
    }

    private fun refreshPages(save: Boolean = false) {
        if (!paged || closed) return
        evaluateJavascript("window.audilegePages && window.audilegePages.state()") { raw ->
            val state = runCatching { org.json.JSONArray(raw) }.getOrNull()
            if (!closed && paged && state != null) {
                pageIndex = state.getInt(0)
                onPages(pageIndex, state.getInt(1))
                if (save) position(readingOffset)
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutPage()
    }

    private fun layoutPage() {
        if (!documentReady || closed || width <= 0 || height <= 0) return
        val density = resources.displayMetrics.density
        evaluateJavascript("""
            document.documentElement.style.setProperty('--audilege-width', '${width / density}px');
            document.documentElement.style.setProperty('--audilege-height', '${height / density}px');
            if (window.audilegePages) window.audilegePages.reflow();
        """.trimIndent()) { if (initialized) refreshPages() }
        if (!restoreOnLayout) return
        restoreOnLayout = false
        postVisualStateCallback(0, object : VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                if (closed) return
                navigateToStart()
                initialized = true
                if (measurement != null && !documentFailed) {
                    pageDrawPending = true
                    invalidate()
                }
                if (savedNotes != "[]") evaluateJavascript("window.audilegeSelection && window.audilegeSelection.paint($savedNotes)", null)
                timelineRows?.let(::installTimeline)
                onReadingActivity()
                flushHighlight()
                readyToShow?.invoke()
                readyToShow = null
            }
        })
    }

    fun appearance(style: ReaderStyle, readAlong: Boolean) {
        val defer = readAlong && !style.paged && (previousScroll <= 0 || fragment != null || startingCfi != null)
        if (appliedStyle == style && deferredParagraphs == defer) return
        appliedStyle = style
        deferredParagraphs = defer
        val background = style.paper.bg
        val ink = style.paper.ink
        val font = style.font.css
        val mark = "#%06x".format(style.highlight and 0xFFFFFF)
        val markInk = "#%06x".format(style.highlightInk and 0xFFFFFF)
        paged = style.paged
        val paint = if (style.underline)
            "text-decoration: underline 0.14em $markInk !important; text-underline-offset: 0.13em;"
        else "background: $mark !important; color: $markInk !important;"
        setBackgroundColor(background.toInt())
        val foreground = "#%06x".format(ink and 0xFFFFFF)
        val paper = "#%06x".format(background and 0xFFFFFF)
        val face = if (font.isEmpty()) "" else "body, body * { font-family: $font !important; }"
        // Keep the original text nodes and ids available for selections, bookmarks and
        // narration. The WebView may skip layout/painting of distant paragraphs while
        // following audio. Paged layout and pixel-offset restoration need exact heights.
        val flow = if (defer) """
            :where(body, section, article, [role="doc-chapter"]) > p:nth-of-type(n+10) {
                content-visibility: auto; contain-intrinsic-block-size: auto 5em;
            }
        """ else ""
        css = """
            html, body { background: $paper !important; color: $foreground !important; }
            body { padding: 12px ${style.margin}px !important; margin: 0 auto !important; max-width: 44rem; }
            body, body p, body li, body blockquote { line-height: ${style.lineSpacing} !important; }
            body p, body span, body div, body section, body h1, body h2, body h3, body h4,
            body li, body blockquote { color: inherit !important; }
            img { max-width: 100%; height: auto; }
            $flow
            html[data-audilege-pages], html[data-audilege-pages] body {
                box-sizing: border-box !important; width: var(--audilege-width, 100vw) !important;
                height: var(--audilege-height, 100vh) !important; min-height: 0 !important;
                max-width: none !important; max-height: none !important; margin: 0 !important;
            }
            html[data-audilege-pages] { overflow: hidden !important; overflow: clip !important; padding: 0 !important; }
            html[data-audilege-pages] body {
                --page-inset: ${style.margin}px;
                padding: 12px var(--page-inset) !important;
                column-count: 1 !important; column-fill: auto !important;
                column-gap: calc(2 * var(--page-inset)) !important;
                transform: translateX(var(--audilege-page-x, 0px)) !important;
                overflow: visible !important; touch-action: pan-y;
            }
            @supports (padding-left: max(1px, 2px)) {
                html[data-audilege-pages] body {
                    --page-inset: max(${style.margin}px, calc((var(--audilege-width, 100vw) - 44rem) / 2));
                }
            }
            html[data-audilege-pages] img, html[data-audilege-pages] svg, html[data-audilege-pages] video {
                max-height: calc(var(--audilege-height, 100vh) - 24px) !important; object-fit: contain;
            }
            .foliocue-current {
                $paint border-radius: 0.16em;
                box-decoration-break: clone; -webkit-box-decoration-break: clone;
            }
            ::highlight(audilege-sentence) {
                ${if (style.underline) "text-decoration: underline 0.14em $markInk;" else "background-color: $mark; color: $markInk;"}
            }
            ::highlight(audilege-note) { background-color: #f2cd72; color: #24211a; }
            $face
        """.trimIndent()
        settings.textZoom = (style.size * resources.configuration.fontScale).toInt().coerceIn(50, 500)
        if (documentReady) applyAppearance()
    }

    private fun applyAppearance() {
        evaluateJavascript("""
            (() => {
                if (!document.head) return;
                let style = document.getElementById('foliocue-page-style');
                if (!style) {
                    style = document.createElement('style');
                    style.id = 'foliocue-page-style';
                    document.head.appendChild(style);
                }
                const pages = window.audilegePages;
                const wasPaged = pages && pages.active();
                if (pages && (wasPaged || $paged)) pages.beforeStyle();
                const css = ${JSONObject.quote(css)};
                if (style.textContent !== css) style.textContent = css;
                if (pages) {
                    pages.setPaged($paged);
                    if ($paged) pages.reflow();
                    else if (wasPaged) pages.restoreScroll();
                }
            })()
        """.trimIndent()) { refreshPages() }
    }

    override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
        super.onScrollChanged(left, top, oldLeft, oldTop)
        if (initialized && touchScrolling && !paged) position(top)
    }

    private fun restoreOffset() {
        if (paged) {
            val page = when {
                previousScroll == Int.MAX_VALUE -> Int.MAX_VALUE
                previousScroll < 0 -> -(previousScroll + 1)
                else -> previousScroll / height.coerceAtLeast(1)
            }
            evaluateJavascript("window.audilegePages && window.audilegePages.show($page)") { refreshPages() }
        } else scrollTo(0, previousScroll.coerceAtLeast(0))
    }

    private fun navigateToStart() {
        if (fragment != null) {
            jump(fragment)
        } else if (startingCfi == null) {
            restoreOffset()
        } else {
            evaluateJavascript("""
                (() => {
                    const cfi = ${JSONObject.quote(startingCfi)};
                    const parts = cfi.replace(/\[(?:\^.|[^\]])*\]/g, '').split(',');
                    const steps = (parts[0] + (parts[1] || '')).match(/\/\d+(?::\d+)?/g) || [];
                    let node = document.documentElement;
                    let offset = 0;
                    for (const part of steps) {
                        const [rawStep, at] = part.slice(1).split(':');
                        const step = Number(rawStep);
                        offset = Number(at || 0);
                        if (step % 2 === 0) node = node.children[step / 2 - 1];
                        else {
                            let seen = 0;
                            let found = null;
                            for (const child of node.childNodes) {
                                if (child.nodeType === 1) seen++;
                                if (child.nodeType !== 3 || seen !== (step - 1) / 2) continue;
                                found = child;
                                if (offset <= child.length) break;
                                offset -= child.length;
                            }
                            node = found;
                        }
                        if (!node) return false;
                    }
                    if (node.nodeType === 3) {
                        const range = document.createRange();
                        range.setStart(node, Math.min(offset, node.length));
                        range.collapse(true);
                        if ($paged) window.audilegePages.reveal(range);
                        else window.scrollBy(0, range.getBoundingClientRect().top - 22);
                    } else if ($paged) window.audilegePages.reveal(node);
                    else node.scrollIntoView();
                    return true;
                })()
            """.trimIndent()) { found -> if (found != "true") restoreOffset() else refreshPages() }
        }
    }

    fun capturePosition(anchor: String?, excerpt: ((String) -> Unit)? = null, countEnd: Boolean = false, result: (String?, Double) -> Unit) {
        if (!initialized) { result(null, 0.0); return }
        val marker = anchor?.let(JSONObject::quote) ?: "null"
        evaluateJavascript("""
            (() => {
                const marker = document.getElementById($marker);
                const content = document.body.getBoundingClientRect();
                let range = !marker && $paged && window.audilegePages && window.audilegePages.readingRange();
                const left = Math.max(5, ($paged ? 0 : content.left) + parseFloat(getComputedStyle(document.body).paddingLeft || '0') + 6);
                for (let y = 20; !marker && !range && y < Math.min(innerHeight, 180); y += 9) {
                    for (const x of [left, left + 40, left + 100, innerWidth / 2]) {
                        const point = document.caretRangeFromPoint && document.caretRangeFromPoint(Math.min(x, innerWidth-2), y);
                        if (point && point.startContainer.nodeType === 3 && point.startContainer.textContent.trim() &&
                            Math.abs(point.getBoundingClientRect().top - y) < 36) {range = point; break;}
                    }
                }
                let node = marker || (range && range.startContainer) ||
                    document.elementFromPoint(Math.max(5, content.left + 30), 25);
                if (!node || !document.body.contains(node)) return null;
                const el = node.nodeType === 3 ? node.parentElement : node;
                const snippet = ${excerpt != null} ? (el.closest('p,li,h1,h2,h3,blockquote') || el).textContent
                    .slice(0,300).trim().replace(/\s+/g,' ').slice(0,110) : '';
                const steps = [];
                while (node !== document.documentElement) {
                    const parent = node.parentNode;
                    if (!parent) return null;
                    let elements = 0;
                    const offset = range ? range.startOffset : 0;
                    let text = 0;
                    for (const sibling of parent.childNodes) {
                        if (sibling === node) break;
                        if (sibling.nodeType === 1) { elements++; text = 0; }
                        if (sibling.nodeType === 3) text += sibling.length;
                    }
                    steps.unshift(node.nodeType === 3 ? '/' + (elements * 2 + 1) + ':' + (text + offset)
                        : '/' + ((elements + 1) * 2));
                    node = parent;
                }
                const limit = Math.max(1, document.documentElement.scrollHeight);
                const pages = $paged && window.audilegePages && window.audilegePages.state();
                const atEnd = $countEnd && (pages ? pages[0] + 1 >= pages[1] : scrollY + innerHeight >= limit - 2);
                return {cfi: steps.join(''), fraction: atEnd ? 1 : pages ? pages[0] / pages[1] : (scrollY + 25) / limit, snippet};
            })()
        """.trimIndent()) { raw ->
            val parsed = runCatching { JSONObject(raw) }.getOrNull()
            if (parsed == null) { result(null, 0.0); return@evaluateJavascript }
            excerpt?.invoke(parsed.optString("snippet"))
            val cfi = parsed.optString("cfi").takeIf { it.startsWith("/") && it.length <= 1800 }
            result(cfi, parsed.optDouble("fraction", 0.0).coerceIn(0.0, 1.0))
        }
    }

    fun jump(id: String) {
        val target = "document.getElementById(${JSONObject.quote(id)})"
        evaluateJavascript(if (paged) "window.audilegePages && window.audilegePages.reveal($target)"
            else "(() => { const element = $target; if (element) element.scrollIntoView(); })()") { refreshPages() }
    }

    fun installTimeline(rows: String) {
        timelineRows = rows
        if (!closed && initialized) {
            evaluateJavascript("window.audilegeSetTimeline($rows)", null)
            submittedMark = null
            flushHighlight()
        }
    }

    fun highlight(index: Int = -1, positionMs: Int = 0, delayMs: Int = 0, unit: HighlightUnit = HighlightUnit.Word) {
        currentMark = Mark(index, positionMs, delayMs, unit)
        flushHighlight()
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        if (pageDrawPending) {
            pageDrawPending = false
            measurement?.mark("draw")
        }
        if (markDrawPending) {
            markDrawPending = false
            measurement?.mark("mark")
        }
    }

    private fun flushHighlight() {
        if (closed || !initialized || timelineRows == null || markInFlight) return
        val mark = currentMark
        val previous = submittedMark
        if (mark == previous || (previous != null && mark.index == previous.index && mark.unit == previous.unit &&
                mark.delayMs == previous.delayMs && mark.positionMs >= previous.positionMs && mark.positionMs < nextMarkMs)) return
        submittedMark = mark
        markInFlight = true
        val script = "window.audilegeClock(${mark.index},${mark.positionMs},${mark.delayMs},${JSONObject.quote(mark.unit.wire)},$followAudio)"
        evaluateJavascript(script) { result ->
            markInFlight = false
            if (closed) return@evaluateJavascript
            // Both the clock boundary and the selected anchor come from the shared JavaScript module.
            val reply = runCatching { org.json.JSONArray(result) }.getOrNull()
            nextMarkMs = reply?.optLong(1, Long.MAX_VALUE) ?: 0L
            if (submittedMark === mark && measurement != null && reply != null && !reply.isNull(0) && !measuredMark && !markPreparing) {
                markPreparing = true
                postVisualStateCallback(1, object : VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (closed) return
                        measuredMark = true
                        markDrawPending = true
                        invalidate()
                    }
                })
            }
            flushHighlight()
        }
    }

    fun dispose() {
        closed = true
        readyToShow = null
        stopLoading()
        destroy()
    }
}

internal class Narration(
    private val context: Context,
    private val cues: List<Cue>,
    startIndex: Int,
    private val onClock: (Int, Int) -> Unit,
    private val onFailure: () -> Unit,
    private val senderGeneration: Long? = null,
    private val nextSectionUsesAudio: suspend (String) -> Boolean,
    onEqualizerUnavailable: (Boolean) -> Unit = {},
) {
    private val timeline = CueTimeline(cues, startIndex)
    private val clock = ChapterClock(cues)
    val index get() = timeline.index
    val audio get() = timeline.cue.audio
    val fraction get() = fractionAt(progress())
    val anchor get() = timeline.cue.fragment
    private var player: MediaPlayer? = null
    private var buffered: StreamingBuffer? = null
    private var remote: AirPlayTrack? = null
    private val tonePrefs = context.getSharedPreferences("reader", Context.MODE_PRIVATE)
    private var tone = AudiobookTone.read(tonePrefs)
    private val equalizer = LocalPlaybackEqualizer(onEqualizerUnavailable)
    private val toneListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == AudiobookTone.KEY) {
            tone = AudiobookTone.read(tonePrefs)
            remote?.setTone(tone)
            buffered?.let { if (prepared) equalizer.apply(it.sessionId, tone) }
            val current = player
            if (current != null && prepared) equalizer.apply(current, tone)
        }
    }
    private val routed = AudioRouting.OnRoutingChangedListener { route ->
        val current = player
        if (current != null && current === route && prepared) equalizer.apply(current, tone)
    }
    val retainsAudioFile get() = senderGeneration != null
    private var prepared = false
    private var seeking = false
    private var ended = false
    private var waitForTrackEndAt: Int? = null
    private var startMs = timeline.cue.start
    private var tempo = 1f
    private var wantsPlayback = true
    var finished = false
        private set
    private var highlightPositionMs = 0

    init { tonePrefs.registerOnSharedPreferenceChangeListener(toneListener) }

    fun progress(): TrackProgress {
        if (finished) return TrackProgress(clock.duration, clock.duration)
        val ms = if (prepared && !seeking) {
            val current = buffered?.position ?: remote?.currentPosition ?: player?.currentPosition
            stableMediaPosition(current, startMs, highlightPositionMs)
        } else startMs
        return TrackProgress(clock.elapsed(index, ms), clock.duration)
    }

    fun fractionAt(position: TrackProgress): Double =
        if (finished) 1.0 else (position.elapsedMs.toDouble() / position.durationMs).coerceIn(0.0, 1.0)

    suspend fun attach(file: File) {
        val generation = senderGeneration
        if (generation != null) attachRemote { AirPlayTrack.local(context, generation, file, onFailure) }
        else attach { current -> file.inputStream().use { current.setDataSource(it.fd) } }
    }

    suspend fun attach(stream: AudioStream, refresh: () -> AudioStream) {
        val generation = senderGeneration
        if (generation != null) attachRemote { AirPlayTrack.online(context, generation, stream, refresh, onFailure) }
        else attach { current -> current.setDataSource(context, Uri.parse(stream.url.toString()), stream.headers) }
    }

    suspend fun attach(buffer: StreamingBuffer) {
        closePlayer()
        buffered = buffer
        buffer.open(audio, startMs)
        val tail = timeline.unmarkedTrackTail(buffer.duration)
        if (tail != null && !nextSectionUsesAudio(audio)) waitForTrackEndAt = tail
        buffer.onError = onFailure
        buffer.onSession = { id -> equalizer.close(); equalizer.apply(id, tone) }
        equalizer.apply(buffer.sessionId, tone)
        prepared = true
        buffer.play(wantsPlayback, tempo)
    }

    private suspend fun attachRemote(create: () -> AirPlayTrack) {
        closePlayer()
        val last = timeline.lastUniqueAudioCue()
        remote = create()
        if (last != null && !nextSectionUsesAudio(audio)) {
            remote?.verifyTail = true
            waitForTrackEndAt = last
        }
        remote?.setTone(tone)
        prepared = true
        remote?.seek(startMs, clock.mediaEnd(index), wantsPlayback, tempo)
    }

    private suspend fun attach(source: (MediaPlayer) -> Unit) {
        closePlayer()
        val current = MediaPlayer()
        player = current
        try {
            current.setWakeMode(context, android.os.PowerManager.PARTIAL_WAKE_LOCK)
            current.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            source(current)
            current.setOnCompletionListener { if (it === player) ended = true }
            current.setOnSeekCompleteListener {
                if (it === player) {
                    seeking = false
                    if (wantsPlayback) resumePlayer()
                }
            }
            suspendCancellableCoroutine<Unit> { ready ->
                current.setOnPreparedListener { if (ready.isActive) ready.resume(Unit) }
                current.setOnErrorListener { _, what, extra ->
                    if (ready.isActive) {
                        val failure = when (extra) {
                            MediaPlayer.MEDIA_ERROR_IO, MediaPlayer.MEDIA_ERROR_TIMED_OUT ->
                                java.io.IOException("Audio $what/$extra")
                            else -> IllegalStateException("Audio $what/$extra")
                        }
                        ready.resumeWithException(failure)
                    }
                    true
                }
                current.prepareAsync()
            }
            val tail = timeline.unmarkedTrackTail(current.duration)
            if (tail != null && !nextSectionUsesAudio(audio)) waitForTrackEndAt = tail
            prepared = true
            try { current.addOnRoutingChangedListener(routed, null) } catch (_: RuntimeException) { }
            equalizer.apply(current, tone)
            current.setOnErrorListener { failed, _, _ ->
                if (failed === player) onFailure()
                true
            }
            seekPlayer()
        } catch (failure: Exception) {
            if (current === player) closePlayer()
            throw failure
        }
    }

    fun setPlaying(playing: Boolean, speed: Float) {
        wantsPlayback = playing
        tempo = speed
        buffered?.let { if (prepared) it.play(playing, speed); return }
        remote?.let { it.setPlaying(playing, speed); return }
        val current = player ?: return
        if (!prepared) return
        if (playing && !seeking) resumePlayer()
        else if (!playing && current.isPlaying) current.pause()
    }

    private fun resumePlayer() {
        val current = player ?: return
        try {
            if (!current.isPlaying || current.playbackParams.speed != tempo) {
                current.playbackParams = PlaybackParams().allowDefaults().setSpeed(tempo)
                current.start()
            }
        } catch (_: IllegalStateException) {
            onFailure()
        }
    }

    private fun seekPlayer() {
        buffered?.let { it.seek(startMs); it.play(wantsPlayback, tempo); return }
        remote?.let { it.seek(startMs, clock.mediaEnd(index), wantsPlayback, tempo); return }
        val current = player ?: return
        ended = false
        if (current.currentPosition == startMs && !seeking) {
            if (wantsPlayback) resumePlayer()
        } else {
            if (current.isPlaying) current.pause()
            seeking = true
            current.seekTo(startMs.toLong(), MediaPlayer.SEEK_CLOSEST)
        }
    }

    fun timeForAnchor(anchor: String): Int? {
        val at = cues.indexOfFirst { it.fragment == anchor }
        return if (at < 0) null else clock.elapsed(at, cues[at].start)
    }

    fun offsetInCueMs(at: TrackProgress): Int =
        (at.elapsedMs - clock.elapsed(index, timeline.cue.start)).coerceIn(0, timeline.cue.end - timeline.cue.start)

    fun sentenceStart(positionMs: Int, groups: Map<String, String>): Int? {
        var index = clock.point(positionMs).index
        val group = groups[cues[index].fragment] ?: return null
        while (index > 0 && groups[cues[index - 1].fragment] == group) index--
        return clock.elapsed(index, cues[index].start)
    }

    /** Returns true when the new chapter time needs another media source. */
    fun seek(elapsedMs: Int): Boolean {
        val point = clock.point(elapsedMs)
        val oldAudio = audio
        timeline.seek(point.index)
        startMs = point.mediaMs
        finished = false
        highlightPositionMs = 0
        onClock(index, startMs)
        if (audio != oldAudio) {
            closePlayer()
            return true
        }
        if (prepared) seekPlayer()
        return false
    }

    fun tick(): Boolean {
        if (!prepared || seeking) return false
        // MediaPlayer's timestamp is an anchor in the past, while currentPosition follows its media clock.
        val position = buffered?.position ?: remote?.currentPosition ?: player?.currentPosition ?: return false
        val completed = buffered?.ended ?: remote?.ended ?: ended
        ended = false
        val waitAt = if (remote != null && remote?.keepTail != true) null else waitForTrackEndAt
        when (timeline.advance(position, completed, waitAt)) {
            CueAdvance.FINISHED -> {
                finished = true
                setPlaying(false, tempo)
                onClock(-1, 0)
            }
            CueAdvance.NEXT_TRACK -> {
                startMs = timeline.cue.start
                onClock(-1, 0)
                closePlayer()
                return true
            }
            CueAdvance.SEEK -> {
                startMs = timeline.cue.start
                highlightPositionMs = 0
                onClock(-1, 0)
                seekPlayer()
            }
            CueAdvance.CONTINUE -> {
                // The platform media clock can briefly report a backwards step between polls.
                highlightPositionMs = maxOf(highlightPositionMs, position)
                onClock(index, highlightPositionMs)
            }
        }
        return false
    }

    private fun closePlayer() {
        buffered?.detach()
        buffered = null
        remote?.close()
        remote = null
        val current = player
        player = null
        equalizer.close()
        if (current != null) {
            try { current.removeOnRoutingChangedListener(routed) } catch (_: RuntimeException) { }
        }
        current?.release()
        highlightPositionMs = 0
        ended = false
        waitForTrackEndAt = null
        prepared = false
        seeking = false
    }

    fun close() {
        tonePrefs.unregisterOnSharedPreferenceChangeListener(toneListener)
        closePlayer()
    }
}
