"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { HttpError, readJson, requireMethod, sendError, sendJson } = require("../lib/http");

function response() {
  return {
    headers: {},
    setHeader(name, value) { this.headers[name] = value; },
    end(value) { this.body = value; },
  };
}

test("JSON body parser enforces the byte ceiling for parsed and raw bodies", async () => {
  assert.deepEqual(await readJson({ body: { hello: "world" } }, 100), { hello: "world" });
  await assert.rejects(readJson({ body: { text: "a".repeat(100) } }, 20), { statusCode: 413 });
  await assert.rejects(readJson({ body: "not json" }, 100), { statusCode: 400 });
  await assert.rejects(readJson({ body: "{\"x\":\"" + "a".repeat(100) + "\"}" }, 20), { statusCode: 413 });
});

test("method and response helpers consistently set status, JSON, and cache control", () => {
  assert.throws(() => requireMethod({ method: "GET" }, "POST"), HttpError);
  const res = response();
  sendJson(res, 201, { ok: true });
  assert.equal(res.statusCode, 201);
  assert.equal(res.headers["Cache-Control"], "no-store");
  assert.deepEqual(JSON.parse(res.body), { ok: true });

  const errorResponse = response();
  sendError(errorResponse, new HttpError(409, "conflict"));
  assert.equal(errorResponse.statusCode, 409);
  assert.deepEqual(JSON.parse(errorResponse.body), { error: "conflict" });
});
