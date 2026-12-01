// The original EPUB nodes stay in place so that bookmarks and server CFIs remain valid.
(() => {
    if (window.audilegePages) return;
    let index = 0;
    let pageCount = 1;
    let anchor = null;
    let viewportTag = null;
    let originalViewport = null;
    let addedViewport = false;
    const active = () => document.documentElement.hasAttribute('data-audilege-pages');
    const stride = () => Math.max(1, document.body.offsetWidth);
    const firstText = () => {
        const viewport = window.visualViewport;
        const height = viewport ? viewport.height : innerHeight;
        const x = parseFloat(getComputedStyle(document.body).paddingLeft) + 2;
        for (let y = 12; y < height; y += 8) {
            const range = document.caretRangeFromPoint(x, y);
            if (range && range.startContainer.nodeType === Node.TEXT_NODE && range.startContainer.textContent.trim()) {
                const rect = range.getBoundingClientRect();
                if (rect.left >= 0 && rect.left < stride() && Math.abs(rect.top - y) < 24) return range;
            }
        }
        const element = document.elementFromPoint((viewport ? viewport.width : innerWidth) / 2, height / 2);
        return element && element !== document.body && document.body.contains(element) ? element : null;
    };
    function moveTo(page) {
        index = Math.max(0, Math.min(pageCount - 1, page));
        document.body.style.setProperty('--audilege-page-x', (-index * stride()) + 'px');
        window.scrollTo(0, 0);
    }
    function show(page) {
        moveTo(page);
        anchor = firstText();
    }
    function reveal(target) {
        if (!target) return;
        const rect = target.getClientRects()[0];
        if (rect) {
            moveTo(index + Math.floor((rect.left + 1) / stride()));
            anchor = target;
        }
    }
    function readingRange() {
        if (!active() || !anchor || !anchor.startContainer || !anchor.startContainer.isConnected) return null;
        return anchor;
    }
    function reflow() {
        if (!active()) return;
        // In quirks mode scrollWidth shrinks as the body is translated to later columns.
        // Measure the whole chapter at its origin, then keep the result while turning.
        const previous = index;
        index = 0;
        document.body.style.setProperty('--audilege-page-x', '0px');
        pageCount = Math.max(1, Math.ceil((document.body.scrollWidth - 1) / stride()));
        const node = anchor && (anchor.startContainer || anchor);
        if (node && node.isConnected) reveal(anchor);
        else show(previous);
    }
    function setPaged(enabled) {
        if (enabled && !viewportTag) {
            viewportTag = document.querySelector('meta[name="viewport" i]');
            addedViewport = !viewportTag;
            if (addedViewport) {
                viewportTag = document.createElement('meta');
                viewportTag.name = 'viewport';
            }
            originalViewport = viewportTag.getAttribute('content');
            viewportTag.content = 'width=device-width, initial-scale=1, maximum-scale=1';
            if (addedViewport) document.head.appendChild(viewportTag);
        } else if (!enabled && viewportTag) {
            if (addedViewport) viewportTag.remove();
            else if (originalViewport === null) viewportTag.removeAttribute('content');
            else viewportTag.content = originalViewport;
            viewportTag = null;
        }
        if (enabled) document.documentElement.setAttribute('data-audilege-pages', '');
        else document.documentElement.removeAttribute('data-audilege-pages');
    }
    window.audilegePages = {
        active, setPaged, show, reveal, reflow, readingRange,
        beforeStyle() { if (!active() || !anchor) anchor = firstText(); },
        restoreScroll() {
            if (anchor) window.scrollBy(0, anchor.getBoundingClientRect().top - 12);
            index = 0;
        },
        state: () => [index, pageCount],
        turn(direction) {
            const next = index + direction;
            if (next < 0 || next >= pageCount) return false;
            show(next);
            return true;
        }
    };
    // ReaderPage reflows after supplying the measured WebView width and height together.
    if (document.fonts) document.fonts.addEventListener('loadingdone', reflow);
    let pendingImageLayout = false;
    document.addEventListener('load', event => {
        if (event.target.tagName !== 'IMG' || !active() || pendingImageLayout) return;
        pendingImageLayout = true;
        requestAnimationFrame(() => { pendingImageLayout = false; reflow(); });
    }, true);
})();
