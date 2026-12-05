"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const startJob = require("../../api/jobs/start.js");

function fakeResponse() {
  return {
    headers: {},
    setHeader(name, value) { this.headers[name] = value; },
    end(body) { this.body = body; },
  };
}

test("job creation is closed unless an administrator explicitly enables it", async () => {
  const old = process.env.AGENT_JOBS_ENABLED;
  delete process.env.AGENT_JOBS_ENABLED;
  try {
    const res = fakeResponse();
    await startJob({ method: "POST", headers: {}, body: {} }, res);
    assert.equal(res.statusCode, 503);
    assert.match(JSON.parse(res.body).error, /disabled/);
  } finally {
    if (old === undefined) delete process.env.AGENT_JOBS_ENABLED;
    else process.env.AGENT_JOBS_ENABLED = old;
  }
});
