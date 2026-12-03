const test = require('node:test');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { runInNewContext } = require('node:vm');

test('indexes unsounded words only in the active sentence and honors updated timing', () => {
    const window = {}, body = {}, byId = new Map(), marked = new Set();
    let queries = 0;
    function sentence(name) {
        const words = [];
        const parent = { id: name, parentElement: body, getAttribute: () => 'storyteller:sentence-span',
            querySelectorAll: () => { queries++; return words; } };
        for (let i=0; i<5; i++) {
            const id = name + i;
            const word = { id, parentElement: parent, getAttribute: () => 'storyteller:word-span',
                classList: { add: () => marked.add(id), remove: () => marked.delete(id) } };
            words.push(word);
            byId.set(id, word);
        }
    }
    sentence('a'); sentence('b');
    const document = { body, getElementById: id => byId.get(id) };
    runInNewContext(readFileSync(require.resolve('../../main/assets/reader-highlight.js'), 'utf8'), {window, document});
    window.audilegeTimedWords(['a1','a3','b2']);
    assert.equal(queries, 0);
    window.audilegeHighlight('a1', 'word', false);
    assert.deepEqual([...marked].sort(), ['a0','a1','a2']);
    window.audilegeHighlight('a3', 'word', false);
    assert.deepEqual([...marked].sort(), ['a3','a4']);
    assert.equal(queries, 1);
    window.audilegeTimedWords(['a2','b2']);
    window.audilegeHighlight('a2', 'word', false);
    assert.deepEqual([...marked].sort(), ['a0','a1','a2','a3','a4']);
    assert.equal(queries, 2);
});
