(() => {
    const core = window.AudilegeReadAlong;
    let rows = [], timeline = core.createTimeline(rows);
    let boundaries = new WeakMap(), companions = new WeakMap();
    const key = 'audilege-sentence';
    let activeRange = null;
    let marked = new Set();
    window.audilegeSetTimeline = chapterRows => {
        rows = chapterRows;
        timeline = core.createTimeline(rows);
        boundaries = new WeakMap();
        companions = new WeakMap();
    };

    // Missing word-level marks belong to the neighboring timed word in the same
    // sentence. Compute only sentences the user actually listens to.
    function neighboringWords(target) {
        const sentence = sourceSentence(target);
        if (!sentence || timeline.timedAnchors.has(sentence.id)) return [];
        let groups = companions.get(sentence);
        if (!groups) {
            groups = new Map();
            const words = Array.from(sentence.querySelectorAll('[epub\\:type~="storyteller:word-span"]'));
            const owners = core.wordOwners(words.map(word => word.id), timeline.timedAnchors);
            for (let i = 0; i < words.length; i++) {
                const owner = owners[i];
                if (owner == null || owner === words[i].id) continue;
                if (!groups.has(owner)) groups.set(owner, []);
                groups.get(owner).push(words[i]);
            }
            companions.set(sentence, groups);
        }
        return groups.get(target.id) || [];
    }

    function sentenceRanges(block) {
        if (boundaries.has(block)) return boundaries.get(block);
        const nodes = [], walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT);
        let node, length = 0;
        while ((node = walker.nextNode())) {
            if (node.length) {
                nodes.push({node, from: length, to: length + node.length});
                length += node.length;
            }
        }
        const text = nodes.map(n => n.node.data).join('');
        const segments = typeof Intl.Segmenter === 'function' ?
            new Intl.Segmenter(document.documentElement.lang || undefined, {granularity: 'sentence'}).segment(text) : null;
        const cuts = new Map();
        const pauseIds = timeline.pauseAnchors;
        if (pauseIds.size) for (const part of nodes) {
            for (let parent = part.node.parentElement; parent && parent !== block; parent = parent.parentElement) {
                if (pauseIds.has(parent.id) && !cuts.has(parent.id)) cuts.set(parent.id, part.from);
            }
        }
        const result = {nodes, segments, text, cuts: [...cuts.values()]};
        boundaries.set(block, result);
        return result;
    }

    function sourceSentence(word) {
        for (let n = word; n && n !== document.body; n = n.parentElement) {
            if ((n.getAttribute('epub:type') || '').split(/\s+/).includes('storyteller:sentence-span')) return n;
        }
        return null;
    }

    function markRange(word, phrase, sentence) {
        if (!window.CSS || !CSS.highlights || !window.Highlight) return false;
        const block = phrase && sentence ? sentence :
            word.closest('p,li,h1,h2,h3,h4,h5,h6,blockquote,figcaption') || word.parentElement;
        if (!block || (phrase && sentence === word)) return false;
        const {nodes, segments, text, cuts} = sentenceRanges(block);
        const hit = nodes.find(n => word.contains(n.node) && /\S/u.test(n.node.data));
        if (!hit) return false;
        const offset = hit.from + hit.node.data.search(/\S/u);
        const part = phrase && sentence ? {index: 0, segment: text} : segments && segments.containing(offset);
        if (!part) return false;
        let from = part.index, to = from + part.segment.length;
        if (phrase) [from, to] = core.phraseBounds(text, from, to, offset, cuts);
        if (activeRange && activeRange.block === block && activeRange.start === from && activeRange.end === to) return true;
        const first = nodes.find(n => n.to > from), last = nodes.find(n => n.to >= to);
        if (!first || !last) return false;
        const range = new Range();
        range.setStart(first.node, from - first.from);
        range.setEnd(last.node, to - last.from);
        CSS.highlights.set(key, new Highlight(range));
        activeRange = {block, start: from, end: to};
        return true;
    }

    window.audilegeClock = (from, positionMs, delayMs, unit, follow) => {
        const at = timeline.cueAt(from, positionMs, delayMs, unit);
        const id = at < 0 ? null : rows[at][0];
        const word = id == null ? null : document.getElementById(id);
        const phrase = unit === 'phrase';
        const sentence = word && (phrase || unit === 'sentence' || unit === true) ? sourceSentence(word) : null;
        const usesRange = word && (phrase || ((unit === 'sentence' || unit === true) && !sentence)) && markRange(word, phrase, sentence);
        if (!usesRange && activeRange) {
            CSS.highlights.delete(key);
            activeRange = null;
        }
        const next = new Set();
        if (!usesRange && word) next.add(sentence || word);
        if ((unit === "word" || unit === false) && word) for (const node of neighboringWords(word)) next.add(node);
        for (const node of marked) if (!next.has(node)) node.classList.remove('foliocue-current');
        for (const node of next) if (!marked.has(node)) node.classList.add('foliocue-current');
        marked = next;
        if (word && follow) {
            const box = word.getBoundingClientRect(), margin = Math.min(60, innerHeight * 0.18);
            if (box.top < margin || box.bottom > innerHeight - margin) {
                word.scrollIntoView({behavior: 'instant', block: 'center', inline: 'nearest'});
            }
        }
        return [word ? id : null, timeline.nextBoundary(from, positionMs, delayMs)];
    };
})();
