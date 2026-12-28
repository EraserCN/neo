// Run with node --test app/src/test/js/webext_bridge.test.js
const assert = require("node:assert/strict");
const test = require("node:test");
const vm = require("node:vm");
const fs = require("node:fs");
const path = require("node:path");
const source = fs.readFileSync(path.join(__dirname, "../../main/assets/webext_bridge.js"), "utf8");

function fixture() {
    const calls = [];
    const window = { addEventListener() {} };
    const native = { callAsync(id, token, ext, type, tab, method, args) {
        calls.push({ id, method, args: JSON.parse(args) });
    }};
    vm.runInNewContext(source, { window });
    function api(contextType = "content") {
        return window.__neoCreateWebExtApi({ extId: "test", extUuid: "x", contextType, tabId: 7 }, native, "key");
    }
    return { api, calls, window };
}

test("matching rules share pending callbacks and listeners in one document", async () => {
    const { api, calls, window } = fixture();
    assert.equal(window.__neoBeginContentRule("x:0"), true);
    assert.equal(window.__neoBeginContentRule("x:0"), false);
    assert.equal(window.__neoBeginContentRule("x:1"), true);
    const first = api();
    const a = first.storage.local.get("a");
    const second = api();
    const b = second.storage.local.get("b");
    assert.equal(first, second);
    assert.deepEqual(calls.map(c => c.id), [1, 2]);
    window.__neoExtCallback("test:content", 2, '{"b":2}', null);
    window.__neoExtCallback("test:content", 1, '{"a":1}', null);
    assert.equal((await a).a, 1);
    assert.equal((await b).b, 2);
});

test("background startup and update events have separate listeners", () => {
    const { api, window } = fixture();
    const background = api("background");
    const events = [];
    background.runtime.onStartup.addListener((...args) => events.push(args.length));
    background.runtime.onInstalled.addListener(d => events.push(d.reason, d.previousVersion));
    window.__neoExtEmit("test:background", "runtime.onStartup", "{}");
    window.__neoExtEmit("test:background", "runtime.onInstalled", '{"reason":"update","previousVersion":"1.0"}');
    assert.deepEqual(events, [0, "update", "1.0"]);
});

test("scripting.executeScript transmits functions and JSON arguments without mutating the injection", async () => {
    for (const func of [(x) => x, function (x) { return x; }, {func(x) { return x; }}.func]) {
        const { api, calls, window } = fixture();
        const value = 'a "quoted" argument\nline two';
        const injection = { target: {tabId: 7}, func, args: [value] };
        const pending = api().scripting.executeScript(injection);
        assert.equal(injection.code, undefined);
        assert.equal(calls[0].method, "scripting.executeScript");
        assert.equal(calls[0].args.target.tabId, 7);
        assert.equal(vm.runInNewContext(calls[0].args.code), value);
        window.__neoExtCallback("test:content", 1, '[{"frameId":0,"result":"ok"}]', null);
        assert.equal((await pending)[0].result, "ok");
    }
});
