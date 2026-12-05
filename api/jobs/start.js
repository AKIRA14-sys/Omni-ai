"use strict";

const { randomUUID } = require("node:crypto");
const { requireSession } = require("../../coordinator/lib/auth");
const { HttpError, readJson, sendError, sendJson, requireMethod } = require("../../coordinator/lib/http");
const {
  createInstallationToken,
  dispatchWorkflow,
  ensurePrivateRunnerRepository,
  githubJson,
  installationForRepo,
} = require("../../coordinator/lib/github");
const { secretFromEnv, signToken } = require("../../coordinator/lib/security");
const { validateModels } = require("../../coordinator/lib/models");
const { configurationIssues } = require("../../coordinator/lib/config");

const JOB_TTL_SECONDS = 24 * 60 * 60;

function validateRepository(value) {
  if (typeof value !== "string" || !/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(value)) {
    throw new HttpError(400, "Choose a repository from the connected GitHub account.");
  }
  return value;
}

function validateBranch(value) {
  if (typeof value !== "string" || value.length > 120 ||
      !/^[A-Za-z0-9._/-]+$/.test(value) || value.startsWith("/") ||
      value.endsWith("/") || value.includes("..") || value.includes("//")) {
    throw new HttpError(400, "Base branch name is invalid.");
  }
  return value;
}

module.exports = async function startAgentJob(req, res) {
  try {
    requireMethod(req, "POST");
    if (process.env.AGENT_JOBS_ENABLED !== "true") {
      throw new HttpError(503, "Agent jobs are disabled until Vercel, GitHub, and NVIDIA billing/model limits are verified and enabled by the coordinator administrator.");
    }
    const configurationProblems = configurationIssues();
    if (configurationProblems.length) {
      throw new HttpError(503, `Coordinator is not ready: ${configurationProblems.join(", ")}.`);
    }
    const session = requireSession(req);
    const body = await readJson(req, 12000);
    const repository = validateRepository(body.repository);
    const baseRef = validateBranch(body.base_ref || "main");
    if (typeof body.consent_code !== "boolean" || !body.consent_code) {
      throw new HttpError(400, "Confirm the per-run consent before sending repository code to NVIDIA.");
    }
    if (body.tests !== false || body.execute_commands !== false) {
      throw new HttpError(400, "Patch-only jobs cannot execute repository commands or tests.");
    }
    if (typeof body.task !== "string" || body.task.trim().length < 8 || body.task.length > 5000) {
      throw new HttpError(400, "Task description must contain 8–5000 characters.");
    }

    const models = validateModels(body.models);
    const { installation: targetInstallation, owner, name } = installationForRepo(session, repository);
    const repositoryReadToken = await createInstallationToken(
      targetInstallation.id,
      { contents: "read" },
      name
    );
    const repoInfo = await githubJson(`/repos/${owner}/${name}`, repositoryReadToken);
    const commit = await githubJson(
      `/repos/${owner}/${name}/commits/${baseRef.split("/").map(encodeURIComponent).join("/")}`,
      repositoryReadToken
    );
    if (!repoInfo.default_branch || !commit.sha) {
      throw new HttpError(400, "Could not resolve the selected repository and base branch.");
    }

    const runner = await ensurePrivateRunnerRepository(session);
    const jobId = randomUUID();
    const jobTicket = signToken({
      typ: "job",
      job_id: jobId,
      sub: session.sub,
      installation_id: targetInstallation.id,
      repository,
      repository_owner: owner,
      base_ref: baseRef,
      base_sha: commit.sha,
      task: body.task.trim(),
      models,
      consent_code: true,
      tests: false,
    }, secretFromEnv("JOB_SIGNING_SECRET"), JOB_TTL_SECONDS);

    const inputBudget = Buffer.byteLength(jobTicket, "utf8") + 128;
    if (inputBudget > 60000) throw new HttpError(413, "Task payload is too large for a workflow_dispatch job.");

    await dispatchWorkflow(
      session,
      process.env.AGENT_PATCH_WORKFLOW || "agent-patch.yml",
      {
        job_id: jobId,
        job_ticket: jobTicket,
        coordinator_url: process.env.COORDINATOR_PUBLIC_URL,
      }
    );

    sendJson(res, 202, {
      job_id: jobId,
      job_ticket: jobTicket,
      status: "queued",
      runner_repository: runner.repo,
      tests: "not-run",
      expires_in_seconds: JOB_TTL_SECONDS,
      privacy_note: "Task and patch artifacts are kept in the configured private runner repository for up to 24 hours.",
    });
  } catch (error) {
    sendError(res, error);
  }
};
