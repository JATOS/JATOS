import assert from "node:assert/strict";
import test from "node:test";

globalThis.matchMedia = () => ({matches: false});
globalThis.window = {common: {locale: "en"}};
const {ajaxErrorMessage} = await import("../../app/assets/javascripts/helpers.js");

function message(status, responseText, contentType = null, responseJSON) {
    return ajaxErrorMessage({
        status,
        responseText,
        responseJSON,
        getResponseHeader: name => name === "Content-Type" ? contentType : null
    }, "An error occurred during sign-in");
}

test("replaces an Apache 503 HTML response with a short message", () => {
    const body = '<!DOCTYPE HTML PUBLIC "-//IETF//DTD HTML 2.0//EN"><html><h1>Service Unavailable</h1></html>';
    const expected = "The service is temporarily unavailable (HTTP 503). Please try again later.";
    assert.equal(message(503, body, "text/html; charset=UTF-8"), expected);
    assert.equal(message(503, body, "text/plain"), expected);
});

test("uses a fallback for other HTML error responses", () => {
    assert.equal(message(403, "<h1>Access denied</h1>"), "An error occurred during sign-in (HTTP 403).");
    assert.equal(message(500, "Internal error", "Text/HTML"), "An error occurred during sign-in (HTTP 500).");
});

test("explains an oversized request or rate limit when there is no usable message", () => {
    assert.equal(message(413, "<h1>Payload Too Large</h1>", "text/html"),
        "The request is too large (HTTP 413). If you're uploading a file, try a smaller one.");
    assert.equal(message(429, ""), "Too many requests (HTTP 429). Please wait before trying again.");
});

test("prefers JATOS messages to the 413 and 429 defaults", () => {
    assert.equal(message(413, "The study archive exceeds the upload limit.", "text/plain"),
        "The study archive exceeds the upload limit.");
    const responseJSON = {error: {message: "Please wait one minute before trying again."}};
    assert.equal(message(429, JSON.stringify(responseJSON), "application/json", responseJSON),
        "Please wait one minute before trying again.");
});

test("keeps the plain-text authentication message", () => {
    assert.equal(message(401, "Invalid username or password", "text/plain"), "Invalid username or password");
});

test("keeps a structured API error message", () => {
    const responseJSON = {error: {message: "The study is locked."}};
    assert.equal(message(409, JSON.stringify(responseJSON), "application/json", responseJSON),
        "The study is locked.");
});

test("falls back for JSON without a standalone error message", () => {
    const responseJSON = {error: {fields: {title: ["Required"]}}};
    assert.equal(message(400, JSON.stringify(responseJSON), "application/json", responseJSON),
        "An error occurred during sign-in (HTTP 400).");
    assert.equal(message(500, "Invalid JSON", "application/problem+json"),
        "An error occurred during sign-in (HTTP 500).");
});

test("handles a timeout or missing response body", () => {
    assert.equal(message(504, ""), "The server took too long to respond (HTTP 504). Please try again later.");
    assert.equal(message(0), "An error occurred during sign-in");
});
