"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { configurationIssues } = require("../lib/config");

const CONFIG_KEYS = [
  "GITHUB_APP_ID", "GITHUB_APP_PRIVATE_KEY", "GITHUB_APP_CLIENT_ID",
  "GITHUB_APP_CLIENT_SECRET", "GITHUB_APP_SLUG", "COORDINATOR_PUBLIC_URL",
  "SESSION_SIGNING_SECRET", "STATE_SIGNING_SECRET",
  "JOB_SIGNING_SECRET", "APPROVAL_SIGNING_SECRET", "AGENT_RUNNER_REPOSITORY",
  "AGENT_RUNNER_SHARED_SECRET",
];

function withCleanConfig(run) {
  const previous = new Map(CONFIG_KEYS.map((key) => [key, process.env[key]]));
  for (const key of CONFIG_KEYS) delete process.env[key];
  try { run(); }
  finally {
    for (const [key, value] of previous) {
      if (value === undefined) delete process.env[key];
      else process.env[key] = value;
    }
  }
}

test("configuration readiness never reports an empty deployment as ready", () => {
  withCleanConfig(() => {
    const issues = configurationIssues();
    assert.ok(issues.includes("GITHUB_APP_ID"));
    assert.ok(issues.includes("SESSION_SIGNING_SECRET"));
    assert.ok(issues.includes("AGENT_RUNNER_SHARED_SECRET"));
  });
});

test("configuration validation flags weak secrets, invalid keys, and non-HTTPS origins", () => {
  withCleanConfig(() => {
    process.env.SESSION_SIGNING_SECRET = "too-short";
    process.env.GITHUB_APP_PRIVATE_KEY = "not-a-private-key";
    process.env.COORDINATOR_PUBLIC_URL = "http://localhost:3000/path";
    process.env.AGENT_RUNNER_REPOSITORY = "owner/repo";
    const issues = configurationIssues();
    assert.ok(issues.some((item) => item.startsWith("SESSION_SIGNING_SECRET")));
    assert.ok(issues.some((item) => item.startsWith("GITHUB_APP_PRIVATE_KEY")));
    assert.ok(issues.some((item) => item.startsWith("COORDINATOR_PUBLIC_URL")));
    assert.ok(!issues.some((item) => item.startsWith("AGENT_RUNNER_REPOSITORY")));
  });
});
