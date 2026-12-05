"use strict";

const { HttpError } = require("./http");

const MODELS = Object.freeze({
  planner: [
    "nvidia/nemotron-3-ultra-550b-a55b",
    "nvidia/nemotron-3.5-bolt-e4b",
    "moonshotai/kimi-k3.1-pro",
    "poolside/laguna-xs-2.1",
    "minimaxai/minimax-m3.1-flash",
  ],
  coder: [
    "nvidia/nemotron-3.5-bolt-e4b",
    "nvidia/nemotron-3-ultra-550b-a55b",
    "moonshotai/kimi-k3.1-pro",
    "poolside/laguna-xs-2.1",
    "minimaxai/minimax-m3.1-flash",
  ],
  reviewer: [
    "moonshotai/kimi-k3.1-pro",
    "nvidia/nemotron-3-ultra-550b-a55b",
    "nvidia/nemotron-3.5-bolt-e4b",
    "poolside/laguna-xs-2.1",
    "minimaxai/minimax-m3.1-flash",
  ],
});

function validateModels(value) {
  if (!value || typeof value !== "object") {
    throw new HttpError(400, "Select models for all three agent roles.");
  }
  const chosen = {};
  for (const role of ["planner", "coder", "reviewer"]) {
    const id = value[role];
    if (typeof id !== "string" || !MODELS[role].includes(id)) {
      throw new HttpError(400, `Unsupported ${role} model ID.`);
    }
    chosen[role] = id;
  }
  return chosen;
}

module.exports = { MODELS, validateModels };
