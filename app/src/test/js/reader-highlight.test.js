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
    for (const name of ['reader-sync-core','reader-highlight']) {
        runInNewContext(readFileSync(require.resolve('../../main/assets/' + name + '.js'), 'utf8'), {window, document});
    }
    window.audilegeSetTimeline([['a1',0,0,100],['a3',0,100,200],['b2',0,200,300]]);
    assert.equal(queries, 0);
    window.audilegeClock(0, 0, 0, 'word', false);
    assert.deepEqual([...marked].sort(), ['a0','a1','a2']);
    window.audilegeClock(1, 100, 0, 'word', false);
    assert.deepEqual([...marked].sort(), ['a3','a4']);
    assert.equal(queries, 1);
    window.audilegeSetTimeline([['a2',0,0,100],['b2',0,100,200]]);
    window.audilegeClock(0, 0, 0, 'word', false);
    assert.deepEqual([...marked].sort(), ['a0','a1','a2','a3','a4']);
    assert.equal(queries, 2);
});
