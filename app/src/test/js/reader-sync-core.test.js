const test = require("node:test");
const assert = require("node:assert/strict");
require("../../main/assets/reader-sync-core.js");
const {createTimeline, phraseBounds, wordOwners} = globalThis.AudilegeReadAlong;

test("a track change or a restarted clock starts an independent timeline", () => {
    const timeline = createTimeline([
        ["a", "t", 100, 520], ["b", "t", 400, 900],
        ["c", "u", 0, 1000], ["d", "t", 0, 1200], ["e", "t", 0, 200],
        ["f", "t", 300, 450], ["g", "t", 50, 180]
    ]);
    assert.equal(timeline.cueAt(0, 400, 0, "word"), 1);
    assert.equal(timeline.cueAt(1, 150, 0, "word"), 0);
    assert.equal(timeline.cueAt(2, 400, 0, "word"), 2);
    assert.equal(timeline.cueAt(3, 0, 0, "word"), 4);
    assert.equal(timeline.cueAt(6, 25, 0, "phrase"), -1);
    assert.equal(timeline.cueAt(5, 800, 0, "phrase"), -1);
});

test("the WebView wake-up hint does not skip any word or phrase transition", () => {
    const rows = [
        ["a", 0, 10, 40], ["b", 0, 36, 90], ["c", 0, 240, 260],
        ["d", 0, 411, 470], ["e", 0, 1970, 1980], ["f", 0, 3481, 3540]
    ];
    const timeline = createTimeline(rows);
    // At 150 ms keep the previous word. One millisecond longer releases it.
    assert.equal(timeline.cueAt(2, 239, 0, "word"), 1);
    assert.equal(timeline.cueAt(2, 410, 0, "word"), -1);
    // Phrases have their own longer hold across a spoken pause.
    assert.equal(timeline.cueAt(3, 1969, 0, "phrase"), 3);
    assert.equal(timeline.cueAt(4, 3480, 0, "phrase"), -1);
    for (const delay of [-400, 0, 400]) {
        const from = 2;
        for (let at = 0; at < 4000;) {
            const boundary = timeline.nextBoundary(from, at, delay);
            assert.ok(boundary === null || boundary > at);
            for (const unit of ["word", "phrase"]) {
                const initial = timeline.cueAt(from, at, delay, unit);
                for (let t = at + 1; t < (boundary ?? 4000); t++) {
                    assert.equal(timeline.cueAt(from, t, delay, unit), initial);
                }
            }
            at = boundary ?? 4000;
        }
    }
    assert.deepEqual([...timeline.pauseAnchors], ["e", "f"]);
    assert.equal(createTimeline([]).cueAt(0, 0, 0, "word"), -1);
});

test("unmarked words never inherit ownership across sentence boundaries", () => {
    const anchors = new Set(["b", "d"]);
    assert.deepEqual(wordOwners(["a","b","c","d","e"], anchors), ["b","b","b","d","d"]);
    assert.deepEqual(wordOwners(["f","g"], anchors), [null, null]);
});

test("pause and punctuation cuts preserve UTF-16 offsets in a larger chapter", () => {
    const text = "Vorher. 🌙 Nacht, und Licht. Danach.";
    const start = text.indexOf("🌙"), end = text.indexOf(" Danach");
    const at = text.indexOf("und"), pause = text.indexOf("Licht");
    const cuts = [0, pause, text.indexOf("Danach")];
    assert.equal(text.slice(...phraseBounds(text, start, end, at, cuts)), "und");
    assert.equal(text.slice(...phraseBounds(text, start, end, pause, cuts)), "Licht.");
});
