import assert from "node:assert/strict";
import test from "node:test";
import {JSDOM} from "jsdom";
import {createDataQuality} from "../src/data-quality.js";

test("lifecycle, duration accounting, counters and cleanup", () => {
    const {window} = new JSDOM("<input>");
    const doc = window.document;
    let time = 0;
    Object.defineProperty(window.performance, "now", {value: () => time});
    for (const [key, value] of Object.entries({hidden: false, fullscreenElement: null, oncopy: null, onpaste: null})) {
        Object.defineProperty(doc, key, {value, writable: true});
    }
    doc.hasFocus = () => true;
    const event = (name, target = doc) => target.dispatchEvent(new window.Event(name));
    const collector = createDataQuality(window);
    assert.equal(collector.stop(), null);
    event("copy");
    collector.start();
    event("copy");
    collector.start();
    event("paste");
    time = 10;
    doc.hidden = true;
    event("visibilitychange");
    event("blur", window);
    event("blur", window);
    time = 30;
    assert.equal(collector.getSnapshot().hiddenDurationMs, 20);
    assert.equal(collector.getSnapshot().hiddenDurationMs, 20);
    event("focus", doc.querySelector("input"));
    assert.equal(collector.getSnapshot().unfocusedDurationMs, 20);
    doc.hidden = false;
    event("visibilitychange");
    event("focus", window);
    doc.fullscreenElement = doc.body;
    event("fullscreenchange");
    doc.fullscreenElement = null;
    event("fullscreenchange");
    event("fullscreenchange");
    time = 40;
    const snapshot = collector.getSnapshot();
    snapshot.copyCount = 99;
    const final = collector.stop();
    assert.equal(final.copyCount, 1);
    assert.equal(final.pasteCount, 1);
    assert.equal(final.hiddenCount, 1);
    assert.equal(final.focusLostCount, 1);
    assert.equal(final.hiddenDurationMs, 20);
    assert.equal(final.unfocusedDurationMs, 20);
    assert.equal(final.fullscreenExitCount, 1);
    event("copy");
    time = 50;
    assert.deepEqual(collector.stop(), final);
    doc.hidden = true;
    doc.hasFocus = () => false;
    collector.start();
    time = 75;
    const fresh = collector.stop();
    assert.equal(fresh.copyCount, 0);
    assert.equal(fresh.hiddenCount, 0);
    assert.equal(fresh.hiddenDurationMs, 25);
    assert.equal(fresh.unfocusedDurationMs, 25);
    window.close();
});

test("unsupported metrics are null", () => {
    const collector = createDataQuality({document: new EventTarget(), performance: {now: () => 0}, navigator: {}});
    collector.start();
    const snapshot = collector.stop();
    for (const key of ["hiddenCount", "hiddenDurationMs", "focusLostCount", "unfocusedDurationMs",
        "copyCount", "pasteCount", "fullscreenExitCount", "webdriver"]) assert.equal(snapshot[key], null);
});
