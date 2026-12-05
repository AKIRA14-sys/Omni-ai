"use strict";

const { HttpError, readJson, sendError, sendJson, requireMethod } = require("../../coordinator/lib/http");
const {
  createInstallationToken,
  ensurePrivateRunnerRepository,
  getWorkflowRun,
  listRunArtifacts,
  runnerRepository,
  installationForRepo,
} = require("../../coordinator/lib/github");
const { secretFromEnv, verifyRunnerSecret, verifyToken } = require("../../coordinator/lib/security");

module.exports = async function issueApprovedPublisherToken(req, res) {
  try {
    requireMethod(req, "POST");
    if (!verifyRunnerSecret(req)) throw new HttpError(403, "Runner authentication failed.");
    const body = await readJson(req, 60000);

    let job;
    let approval;
    try {
      job = verifyToken(body.job_ticket, secretFromEnv("JOB_SIGNING_SECRET"), "job");
      approval = verifyToken(body.approval_ticket, secretFromEnv("APPROVAL_SIGNING_SECRET"), "approval");
    } catch (_) {
      throw new HttpError(403, "Publisher approval is invalid or expired.");
    }

    if (approval.job_id !== job.job_id ||
        approval.sub !== job.sub ||
        approval.installation_id !== job.installation_id ||
        approval.repository !== job.repository ||
        String(approval.source_run_id) !== String(body.source_run_id) ||
        approval.job_ticket !== body.job_ticket ||
        !Number.isSafeInteger(approval.runner_installation_id)) {
      throw new HttpError(403, "Publisher approval does not match this patch job.");
    }

    const centralOwner = runnerRepository().split("/")[0];
    const runnerSession = {
      installations: [{
        id: approval.runner_installation_id,
        accountLogin: centralOwner,
      }],
    };
    const runner = await ensurePrivateRunnerRepository(runnerSession);
    const sourceRun = await getWorkflowRun(
      runnerSession,
      process.env.AGENT_PATCH_WORKFLOW || "agent-patch.yml",
      job.job_id,
      "Agent patch"
    );
    if (!sourceRun || String(sourceRun.id) !== String(approval.source_run_id) ||
        sourceRun.status !== "completed" || sourceRun.conclusion !== "success") {
      throw new HttpError(409, "The source patch workflow is not successful.");
    }

    const artifacts = await listRunArtifacts(runnerSession, sourceRun.id);
    const artifact = artifacts.find((item) =>
      item.name === approval.artifact_name && !item.expired
    );
    if (!artifact) throw new HttpError(410, "The approved patch artifact is unavailable.");

    const targetSession = {
      installations: [{
        id: job.installation_id,
        accountLogin: job.repository_owner,
      }],
    };
    const { name } = installationForRepo(targetSession, job.repository);
    const token = await createInstallationToken(
      job.installation_id,
      { contents: "write", pull_requests: "write" },
      name
    );
    sendJson(res, 200, {
      repository: job.repository,
      base_ref: job.base_ref,
      base_sha: job.base_sha,
      job_id: job.job_id,
      repository_write_token: token,
      permissions: { contents: "write", pull_requests: "write" },
      runner_repository: runner.repo,
    });
  } catch (error) {
    sendError(res, error);
  }
};
