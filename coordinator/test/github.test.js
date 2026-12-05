"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { centralInstallation, installationForRepo, runnerRepository } = require("../lib/github");

test("repository selection is owner-bound to the signed GitHub installations", () => {
  const session = { installations: [{ id: 10, accountLogin: "Some-Org" }] };
  const selected = installationForRepo(session, "some-org/private-repo");
  assert.equal(selected.installation.id, 10);
  assert.equal(selected.owner, "some-org");
  assert.equal(selected.name, "private-repo");
  assert.throws(() => installationForRepo(session, "other-org/private-repo"), { statusCode: 403 });
  assert.throws(() => installationForRepo(session, "owner/repo/extra"), { statusCode: 400 });
});

test("runner repository configuration requires owner/name", () => {
  process.env.AGENT_RUNNER_REPOSITORY = "private-owner/agent-runner";
  assert.equal(runnerRepository(), "private-owner/agent-runner");
  process.env.AGENT_RUNNER_REPOSITORY = "invalid";
  assert.throws(() => runnerRepository(), { statusCode: 503 });
  delete process.env.AGENT_RUNNER_REPOSITORY;
});

test("publisher approval resolves the configured runner installation", () => {
  const previous = process.env.AGENT_RUNNER_REPOSITORY;
  process.env.AGENT_RUNNER_REPOSITORY = "private-owner/agent-runner";
  try {
    const installation = centralInstallation({
      installations: [{ id: 42, accountLogin: "private-owner" }],
    });
    assert.equal(installation.id, 42);
  } finally {
    if (previous === undefined) delete process.env.AGENT_RUNNER_REPOSITORY;
    else process.env.AGENT_RUNNER_REPOSITORY = previous;
  }
});
