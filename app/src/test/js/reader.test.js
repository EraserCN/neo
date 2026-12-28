const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '../../main/assets/reader/reader.js'), 'utf8');
const prose = '窗外湖水泛起涟漪，小船从岸边慢慢划向湖心。'.repeat(3);

function reader(document, Readability) {
    const location = {origin: 'https://example.test'};
    return vm.runInNewContext(source + '\nneoReadArticle', { document, Readability, URL, TextEncoder, location });
}

test('probe measures the displayed page without cloning it and excludes link directories', () => {
    const p = {
        textContent: prose, closest: () => null, querySelector: () => null,
        getClientRects: () => [{}], querySelectorAll: () => []
    };
    const body = {
        innerText: prose + ' \n ' + prose,
        querySelectorAll: sel => sel === 'article' ? [] : [p, p]
    };
    const images = [59, 60, 70].map(width => ({ getBoundingClientRect: () => ({width, height: 60}) }));
    const probe = reader({body, images});
    assert.deepEqual({...probe(false)}, {textLen: prose.length * 2, imgCount: 2, readable: true});
    p.querySelectorAll = () => [p];
    assert.equal(probe(false).readable, false);
    p.querySelectorAll = () => [];
    p.getClientRects = () => [];
    assert.equal(probe(false).readable, false);
});

function element(tagName, nodes, attrs = {}) {
    const childNodes = nodes.map(n => typeof n === 'string' ? {nodeType: 3, nodeValue: n, textContent: n} : n);
    const el = {
        nodeType: 1, tagName, childNodes, children: childNodes.filter(n => n.nodeType === 1),
        textContent: childNodes.map(n => n.textContent).join(''), start: 1,
        getAttribute: key => attrs[key], hasAttribute: key => key in attrs,
    };
    for (const child of childNodes) child.parentElement = el;
    return el;
}

// Stub only the parser boundary. The bridge consumes plain data after serialization.
function extract(content, images = [], createElement) {
    const clone = { images: [], body: {querySelectorAll: () => []}, querySelectorAll: () => [], querySelector: () => null };
    let parsed;
    const page = {
        baseURI: 'https://example.test/articles/', images, createElement, body: clone.body,
        getElementsByTagName: () => [], cloneNode: deep => deep && clone
    };
    class Parser {
        constructor(doc, options) { parsed = doc; this.options = options; }
        parse() {
            return {title: '山水', byline: '作者', publishedTime: '2026-01-02', content: this.options.serializer(content)};
        }
    }
    const data = reader(page, Parser)(true);
    assert.equal(parsed, clone);
    return JSON.parse(JSON.stringify(data));
}

test('preserves paragraphs, list numbering, UTF-16 links, quotations, pre and captions as inert data', () => {
    const article = extract(element('ARTICLE', [
        element('H1', ['山水']), element('H2', ['第一章']), element('P', [prose, prose]),
        element('OL', [element('LI', ['🌊 ', element('A', ['远方'], {href: '../lake'})])]),
        element('BLOCKQUOTE', [element('P', [element('A', ['原文'], {href: 'javascript:void(0)'})])]),
        element('PRE', ['one\n  two']), element('SCRIPT', ['ignore']), element('FIGCAPTION', ['湖景'])
    ]));
    assert.equal(article.title, '山水');
    assert.equal(article.byline, '作者');
    assert.equal(article.published, '2026-01-02');
    assert.deepEqual(article.blocks.map(b => b.kind), ['heading', 'paragraph', 'list', 'quote', 'code', 'caption']);
    const item = article.blocks[2];
    assert.equal(item.text, '1. 🌊 远方');
    assert.deepEqual(item.links, [{start: 6, end: 8, url: 'https://example.test/lake'}]);
    assert.deepEqual(article.blocks[3].links, []);
    assert.equal(article.blocks[4].text, 'one\n  two');
});

test('rejects empty or link-only results and caps multibyte JSON size', () => {
    assert.equal(extract(element('P', ['短句'])), null);
    assert.equal(extract(element('A', [prose, prose], {href: '/menu'})), null);
    const article = extract(element('DIV', Array.from({length: 600}, () => element('P', [prose.repeat(16)]))));
    assert.ok(article.blocks.length > 100 && article.blocks.length < 600);
    assert.ok(Buffer.byteLength(JSON.stringify(article)) < 1_000_000);
});

test('only thumbnails already loaded, locally readable images', () => {
    const loaded = { complete: true, naturalWidth: 1920, naturalHeight: 1080 };
    const images = [
        { ...loaded, src: '/visible.png' },
        { ...loaded, src: '/pending.png', complete: false },
        { ...loaded, src: 'https://other.test/tracker.png' }
    ];
    const seen = [];
    const createElement = () => ({
        getContext: () => ({ drawImage: (img, x, y, w, h) => seen.push([img.src, w, h]) }),
        toDataURL: mime => 'data:' + mime + ';base64,AA=='
    });
    const content = element('ARTICLE', [element('P', [prose, prose]),
        ...images.map((_, i) => element('IMG', [], {'data-neo-index': String(i)}))]);
    const {blocks} = extract(content, images, createElement);
    assert.deepEqual(seen, [['/visible.png', 960, 540]]);
    assert.deepEqual(blocks.map(b => b.kind), ['paragraph', 'image']);
    assert.equal(blocks[1].image, 'data:image/jpeg;base64,AA==');
});

test('Gecko reader only responds for its own URL and reconnects after history restores', () => {
    const events = {};
    const ports = [];
    const bridge = fs.readFileSync(path.join(__dirname, '../../main/assets/reader/bridge.js'), 'utf8');
    const url = 'https://山野.example/中文';
    const context = {
        URL,
        location: { href: new URL(url).href },
        window: { addEventListener: (name, handler) => { events[name] = handler; } },
        neoReadArticle: extract => extract ? { title: '山野' } : { readable: true },
        browser: { runtime: {
            connectNative(channel) {
                assert.equal(channel, 'neoReader');
                const port = {
                    replies: [],
                    onMessage: { addListener: fn => { port.receive = fn; } },
                    onDisconnect: { addListener: fn => { port.disconnect = fn; } },
                    postMessage: message => port.replies.push(message)
                };
                ports.push(port);
                return port;
            }
        } }
    };
    vm.runInNewContext(bridge, context);
    events.pageshow();
    assert.equal(ports.length, 1);
    ports[0].receive({ id: 1, url, extract: false });
    ports[0].receive({ id: 2, url: url + '/different', extract: true });
    assert.equal(JSON.parse(ports[0].replies[0].result).readable, true);
    assert.equal(ports[0].replies[1].result, null);
    events.pagehide();
    events.pageshow();
    ports[0].receive({ id: 3, url, extract: true });
    assert.equal(ports[0].replies.length, 2);
    ports[1].receive({ id: 4, url, extract: true });
    assert.equal(ports[1].replies[0].id, 4);
    assert.equal(JSON.parse(ports[1].replies[0].result).title, '山野');
});
