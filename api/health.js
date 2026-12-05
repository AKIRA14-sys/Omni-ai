"use strict";

const { configurationIssues } = require("../coordinator/lib/config");
const { sendError, sendJson, requireMethod } = require("../coordinator/lib/http");

module.exports = async function health(req, res) {
  try {
    requireMethod(req, "GET");
    const issues = configurationIssues();
    sendJson(res, 200, {
      ok: true,
      ready: issues.length === 0,
      mode: "patch-only",
      tests: "not-run",
      configuration_issues: issues,
      requires_private_runner_repo: true,
      jobs_enabled: process.env.AGENT_JOBS_ENABLED === "true",
      max_output_tokens_per_job: 12992,
      max_model_input_bytes_per_job: 524288,
      max_runner_minutes_per_job: 20,
      retention_hours: 24,
    });
  } catch (error) {
    sendError(res, error);
  }
};
