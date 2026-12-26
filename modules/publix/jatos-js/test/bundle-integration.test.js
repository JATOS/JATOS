import assert from "node:assert/strict";
import test from "node:test";
import {fileURLToPath} from "node:url";
import {build} from "esbuild";
import {JSDOM} from "jsdom";
import {commonOptions, jatosVersion} from "../build-options.mjs";


async function startBundle(t, minify, slim, inHead = false) {
    const result = await build({
        entryPoints: [fileURLToPath(new URL(slim ? "../src/index.js" : "../src/with-jquery.js", import.meta.url))],
        ...commonOptions,
        minify, write: false, banner: {js: "var jatos;"}, logLevel: "silent"
    });
    const dom = new JSDOM("<!doctype html><html><head></head><body></body></html>", {
        url: "https://example.test/publix/run-uuid/component-uuid/start", runScripts: "outside-only"
    });
    t.after(() => dom.window.close());
    const {window} = dom;
    const workers = [];
    const sockets = [];
    window.Worker = class {
        messages = [];
        terminated = false;
        constructor(url) { this.url = url; workers.push(this); }
        addEventListener(type, handler) { assert.equal(type, "message"); this.handler = handler; }
        postMessage(message) { this.messages.push(message); }
        respond(request, status = 200) {
            this.handler({data: {requestId: request.id, status, statusText: status === 200 ? "OK" : "failure"}});
        }
        terminate() { this.terminated = true; }
    };
    window.WebSocket = class {
        OPEN = 1;
        CLOSED = 3;
        readyState = 0;
        sent = [];
        constructor(url) {
            this.url = url;
            sockets.push(this);
            window.setTimeout(() => {
                this.readyState = this.OPEN;
                this.onopen();
                this.receive(url.endsWith("/batch/open")
                    ? {action: "OPENED", version: 1, data: {}}
                    : {action: "OPENED", sessionVersion: 1, sessionData: {}, groupResultId: 8,
                        memberId: "self", members: ["self"], channels: ["self"], groupState: "STARTED"});
            });
        }
        send(message) { this.sent.push(JSON.parse(message)); }
        receive(message) { this.onmessage({data: JSON.stringify(message)}); }
        close() { this.readyState = this.CLOSED; this.onclose(); }
    };
    if (inHead) {
        const {document} = window;
        document.body.remove();
        document.addEventListener("DOMContentLoaded", () => {
            document.documentElement.appendChild(document.createElement("body"));
        }, {once: true});
    }
    const workerType = inHead ? "Jatos" : "GeneralMultiple";
    window.document.cookie = `JATOS_ID=studyResultUuid=run-uuid&componentPos=1&studyId=5&studyResultId=self&urlBasePath=%2F&workerType=${workerType}`;
    const pageJquery = {page: true};
    window.$ = window.jQuery = pageJquery;
    const beforeGlobals = new Set(Object.getOwnPropertyNames(window));
    window.eval(result.outputFiles[0].text);
    assert.deepEqual(Object.getOwnPropertyNames(window).filter(name => !beforeGlobals.has(name)), ["jatos"]);
    assert.equal(window.jQuery, pageJquery);
    assert.equal(window.$, pageJquery);
    assert.equal(window.Deferred, undefined);
    const {jatos} = window;
    assert.equal(jatos.version, jatosVersion);
    const publicMethods = [
        "showBeforeUnloadWarning", "showOverlay", "removeOverlay", "removeOverlays", "addAbortButton",
        "onConnected", "onDisconnected", "isConnected", "onBatchSession", "joinGroup",
        "getGroupState", "isGroupFixed", "setGroupFixed", "hasJoinedGroup", "hasOpenGroupChannel",
        "isMaxActiveMemberReached", "isMaxActiveMemberOpen", "isGroupOpen", "sendGroupMsg",
        "sendGroupMsgTo", "reassignGroup", "leaveGroup", "onLoad", "onload", "setHeartbeatPeriod",
        "submitResultData", "appendResultData", "uploadResultFile", "downloadResultFile",
        "setStudySessionData", "startComponent", "startComponentByPos", "startComponentByTitle",
        "startNextComponent", "startLastComponent", "abortStudyWithoutRedirect", "abortStudyAjax",
        "abortStudyAndRedirect", "abortStudy", "endStudyWithoutRedirect", "endStudyAjax",
        "endStudyAndRedirect", "endStudy", "getHttpLoopCounter", "onError", "logError", "log",
        "catchAndLogErrors", "convertToCSV", "addJatosIds"
    ];
    assert.deepEqual(Object.keys(jatos).filter(name => typeof jatos[name] === "function" && name !== "jQuery").sort(),
        publicMethods.sort());
    assert.equal(jatos.onload, jatos.onLoad);
    assert.equal(jatos.convertToCSV([{score: 42}]), "score\r\n42");
    const loaded = new Promise((resolve, reject) => jatos.onLoad(resolve, reject));
    const jquery = jatos.jQuery;
    if (slim) {
        assert.equal(Object.hasOwn(jatos, "jQuery"), false);
    } else {
        assert.equal(jquery.fn.jquery, "3.7.1");
        assert.equal(jquery.ajaxSettings.cache, true);
        assert.notEqual(jquery, pageJquery);
        for (const method of ["getScript", "when", "parseJSON", "param", "ajax"]) {
            jquery[method] = () => assert.fail(`internal code must not use jQuery.${method}`);
        }
    }
    window.XMLHttpRequest = class {
        status = 200;
        statusText = "OK";
        responseText = JSON.stringify({
            batchProperties: {}, studySessionData: '{"score":1}', studyProperties: {uuid: "study-uuid"},
            componentList: [{id: 1, uuid: "component-uuid", position: 1, active: true}],
            componentProperties: {reloadable: true, uuid: "component-uuid"}, urlQueryParameters: {}, studyCode: "code"
        });
        open(method, url) { assert.equal(method, "GET"); assert.ok(url.endsWith("/initData")); }
        setRequestHeader() {}
        getResponseHeader() { return "application/json"; }
        send() { window.setTimeout(() => this.onload()); }
    };
    await loaded;
    const ids = jatos.addJatosIds();
    assert.equal(ids.studyUuid, "study-uuid");
    assert.equal(ids.componentUuid, "component-uuid");
    assert.equal(ids.studyResultUuid, "run-uuid");
    assert.equal(ids.workerType, workerType);
    assert.equal(window.jQuery, pageJquery);
    assert.equal(window.$, pageJquery);
    assert.equal(jatos.jQuery, jquery);
    assert.equal(window.jsonpatch, undefined);
    assert.equal(window.document.querySelectorAll("script").length, 0);
    assert.equal(jatos.isConnected(), true);
    assert.equal(jatos.studySessionData.score, 1);
    const httpWorker = workers.find(worker => worker.url.endsWith("http-loop-worker.js"));
    assert.ok(httpWorker);
    return {jatos, workers, sockets, httpWorker, window};
}

test("researcher run initializes in the head and shows IDs when the body is ready", {timeout: 5000}, async t => {
    const {window, jatos} = await startBundle(t, false, false, true);
    const {document} = window;
    jatos.addAbortButton();
    assert.equal(document.querySelectorAll(".jatosOverlay").length, 1);
    assert.match(document.body.querySelector("#idOverlay").textContent, /study result: self/);
});

for (const slim of [false, true]) {
for (const minify of [false, true]) {
    for (const ending of ["end", "abort"]) {
        test(`${slim ? "slim" : "standard"} ${minify ? "minified" : "readable"} bundle: initialization, HTTP, channel acknowledgements and ${ending} cleanup`, {timeout: 5000}, async t => {
            const {jatos, workers, sockets, httpWorker, window} = await startBundle(t, minify, slim);
            const warns = () => !window.dispatchEvent(new window.Event("beforeunload", {cancelable: true}));
            jatos.showBeforeUnloadWarning(true);
            assert.equal(warns(), true);
            const submitted = jatos.submitResultData({score: 2});
            assert.equal(submitted.resolve, undefined);
            assert.equal(submitted.state(), "pending");
            assert.equal(httpWorker.messages.at(-1).method, "PUT");
            httpWorker.respond(httpWorker.messages.at(-1));
            await submitted;

            let failureArgs;
            const failed = jatos.appendResultData("data");
            failed.fail((...args) => { failureArgs = args; });
            httpWorker.respond(httpWorker.messages.at(-1), 500);
            assert.equal(failed.state(), "rejected");
            assert.equal(failureArgs[1], 500);
            await assert.rejects(Promise.resolve(failed), error => typeof error === "string" && error.includes("500"));

            const session = jatos.setStudySessionData({score: 3});
            assert.ok(httpWorker.messages.at(-1).url.endsWith("/studySessionData"));
            assert.deepEqual(JSON.parse(httpWorker.messages.at(-1).data), {score: 3});
            httpWorker.respond(httpWorker.messages.at(-1));
            await session;

            const batch = sockets[0];
            const batchUpdate = jatos.batchSession.set("score", 4);
            const batchMessage = batch.sent.at(-1);
            batch.receive({action: "SESSION", patches: batchMessage.patches, version: 2});
            batch.receive({action: "SESSION_ACK", id: batchMessage.id});
            await batchUpdate;
            assert.equal(jatos.batchSession.get("score"), 4);

            await jatos.joinGroup();
            const group = sockets[1];
            const groupUpdate = jatos.groupSession.set("score", 5);
            const groupMessage = group.sent.at(-1);
            group.receive({action: "SESSION", sessionPatches: groupMessage.sessionPatches, sessionVersion: 2});
            group.receive({action: "SESSION_ACK", sessionActionId: groupMessage.sessionActionId});
            await groupUpdate;
            assert.equal(jatos.groupSession.get("score"), 5);

            const finished = ending === "end"
                ? jatos.endStudyWithoutRedirect(true, "finished")
                : jatos.abortStudyWithoutRedirect("cancelled");
            assert.equal(workers.some(worker => worker.terminated), false);
            assert.ok(httpWorker.messages.at(-1).url.includes(`/${ending}?`));
            httpWorker.respond(httpWorker.messages.at(-1));
            await finished;
            assert.equal(workers.every(worker => worker.terminated), true);
            assert.equal(finished.state(), "resolved");
            assert.equal(warns(), false);
        });
    }
}

}
