"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { MODELS, validateModels } = require("../lib/models");

test("model role allowlists have the requested defaults available", () => {
  assert.equal(MODELS.planner[0], "nvidia/nemotron-3-ultra-550b-a55b");
  assert.equal(MODELS.coder[0], "nvidia/nemotron-3.5-bolt-e4b");
  assert.equal(MODELS.reviewer[0], "moonshotai/kimi-k3.1-pro");
  assert.deepEqual(validateModels({
    planner: MODELS.planner[0],
    coder: MODELS.coder[0],
    reviewer: MODELS.reviewer[0],
  }), {
    planner: "nvidia/nemotron-3-ultra-550b-a55b",
    coder: "nvidia/nemotron-3.5-bolt-e4b",
    reviewer: "moonshotai/kimi-k3.1-pro",
  });
});

test("model selection rejects unknown IDs with a client error", () => {
  assert.throws(() => validateModels({ planner: "unknown", coder: MODELS.coder[0], reviewer: MODELS.reviewer[0] }), {
    statusCode: 400,
  });
  assert.throws(() => validateModels(null), { statusCode: 400 });
});
