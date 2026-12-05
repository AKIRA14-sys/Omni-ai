"use strict";

const { createPrivateKey } = require("node:crypto");

const REQUIRED = [
  "GITHUB_APP_ID",
  "GITHUB_APP_PRIVATE_KEY",
  "GITHUB_APP_CLIENT_ID",
  "GITHUB_APP_CLIENT_SECRET",
  "GITHUB_APP_SLUG",
  "COORDINATOR_PUBLIC_URL",
  "SESSION_SIGNING_SECRET",
  "STATE_SIGNING_SECRET",
  "JOB_SIGNING_SECRET",
  "APPROVAL_SIGNING_SECRET",
  "AGENT_RUNNER_REPOSITORY",
  "AGENT_RUNNER_SHARED_SECRET",
];
const SIGNING_SECRETS = [
  "SESSION_SIGNING_SECRET",
  "STATE_SIGNING_SECRET",
  "JOB_SIGNING_SECRET",
  "APPROVAL_SIGNING_SECRET",
  "AGENT_RUNNER_SHARED_SECRET",
];

function configurationIssues() {
  const issues = [];
  for (const name of REQUIRED) {
    if (!process.env[name]) issues.push(name);
  }
  for (const name of SIGNING_SECRETS) {
    if (process.env[name] && Buffer.byteLength(process.env[name], "utf8") < 32) {
      issues.push(`${name} (minimum 32 bytes)`);
    }
  }
  if (process.env.GITHUB_APP_ID && !/^\d+$/.test(process.env.GITHUB_APP_ID)) {
    issues.push("GITHUB_APP_ID (must be numeric)");
  }
  if (process.env.GITHUB_APP_SLUG && !/^[A-Za-z0-9-]+$/.test(process.env.GITHUB_APP_SLUG)) {
    issues.push("GITHUB_APP_SLUG (invalid slug)");
  }
  if (process.env.GITHUB_APP_PRIVATE_KEY) {
    try {
      createPrivateKey(process.env.GITHUB_APP_PRIVATE_KEY.replace(/\\n/g, "\n"));
    } catch (_) {
      issues.push("GITHUB_APP_PRIVATE_KEY (invalid PEM)");
    }
  }
  if (process.env.COORDINATOR_PUBLIC_URL) {
    try {
      const url = new URL(process.env.COORDINATOR_PUBLIC_URL);
      if (url.protocol !== "https:" || url.host === "" ||
          (url.pathname !== "/" && url.pathname !== "") ||
          url.search || url.hash || url.username || url.password) {
        issues.push("COORDINATOR_PUBLIC_URL (must be an HTTPS origin)");
      }
    } catch (_) {
      issues.push("COORDINATOR_PUBLIC_URL (invalid URL)");
    }
  }
  if (process.env.AGENT_RUNNER_REPOSITORY &&
      !/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(process.env.AGENT_RUNNER_REPOSITORY)) {
    issues.push("AGENT_RUNNER_REPOSITORY (must be owner/name)");
  }
  return Array.from(new Set(issues));
}

module.exports = { configurationIssues };
