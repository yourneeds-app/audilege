const test = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { runInNewContext } = require('node:vm');

const script = readFileSync(require.resolve('../../main/assets/reader-pages.js'), 'utf8');

// Android WebView can expose a layout viewport four times the width of the visible EPUB page.
for (const width of [360, 640]) {
    test(`turns one ${width}px text column at a time`, () => {
        let shift = 0;
        const body = {
            offsetWidth: width,
            // In a quirks-mode EPUB the body reports only the unshifted remainder.
            get scrollWidth() { return Math.max(width, width * 10 + 64 + shift); },
            style: { setProperty: (_, value) => { shift = parseFloat(value); } },
        };
        const window = { visualViewport: { width, height: 360 }, scrollTo() {}, addEventListener() {} };
        const document = {
            body,
            documentElement: { clientWidth: width * 4, hasAttribute: () => true },
            addEventListener() {},
            caretRangeFromPoint: () => null,
            elementFromPoint: () => null,
        };
        runInNewContext(script, {
            window, document, innerWidth: width * 4, innerHeight: 360, getComputedStyle: () => ({ paddingLeft: '16px' }),
            Node: { TEXT_NODE: 3 },
        });
        const pages = window.audilegePages;
        pages.reflow();
        assert.equal(pages.state()[1], 11);
        for (let page = 1; page <= 10; page++) {
            assert.equal(pages.turn(1), true);
            assert.equal(shift, -page * width);
            assert.equal(pages.state()[1], 11);
        }
        assert.equal(pages.turn(1), false);
        assert.equal(pages.turn(-1), true);
        assert.equal(shift, -9 * width);

        // Showing the toolbars changes page geometry in several steps. A saved word
        // must still identify the same passage after every intermediate layout.
        let wordPage = 7;
        const bookmark = {
            startContainer: { isConnected: true },
            getClientRects: () => [{ left: wordPage * width + shift + 20 }],
        };
        pages.reveal(bookmark);
        for (const nextPage of [8, 9, 7]) {
            wordPage = nextPage;
            pages.beforeStyle();
            pages.reflow();
            assert.equal(shift, -wordPage * width);
            assert.equal(pages.readingRange(), bookmark);
        }
    });
}
