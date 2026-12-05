"use strict";

const { requireJob, requireSession } = require("../../../coordinator/lib/auth");
const { HttpError, sendError, sendJson, requireMethod } = require("../../../coordinator/lib/http");
const { centralInstallation, dispatchWorkflow, getWorkflowRun, listRunArtifacts } = require("../../../coordinator/lib/github");
const { secretFromEnv, signToken } = require("../../../coordinator/lib/security");

module.exports = async function approveAgentJob(req, res) {
  try {
    requireMethod(req, "POST");
    const session = requireSession(req);
    const id = req.query && req.query.id;
    if (typeof id !== "string" || !/^[0-9a-f-]{36}$/i.test(id)) {
      throw new HttpError(400, "Job ID is invalid.");
    }
    const ticket = requireJob(req, session, id);

    const run = await getWorkflowRun(
      session,
      process.env.AGENT_PATCH_WORKFLOW || "agent-patch.yml",
      id,
      "Agent patch"
    );
    if (!run || run.status !== "completed" || run.conclusion !== "success") {
      throw new HttpError(409, "Only a completed patch job can be approved.");
    }
    const artifacts = await listRunArtifacts(session, run.id);
    const artifact = artifacts.find((item) =>
      item.name === `agent-result-${id}` && !item.expired
    );
    if (!artifact) throw new HttpError(410, "Patch artifact has expired or was deleted.");

    const approvalTicket = signToken({
      typ: "approval",
      sub: session.sub,
      job_id: id,
      installation_id: ticket.installation_id,
      runner_installation_id: centralInstallation(session).id,
      repository: ticket.repository,
      base_ref: ticket.base_ref,
      base_sha: ticket.base_sha,
      source_run_id: run.id,
      artifact_name: artifact.name,
      job_ticket: req.headers["x-agent-job-ticket"],
    }, secretFromEnv("APPROVAL_SIGNING_SECRET"), 15 * 60);

    await dispatchWorkflow(
      session,
      process.env.AGENT_PUBLISH_WORKFLOW || "agent-publish.yml",
      {
        job_id: id,
        source_run_id: String(run.id),
        job_ticket: req.headers["x-agent-job-ticket"],
        approval_ticket: approvalTicket,
        coordinator_url: process.env.COORDINATOR_PUBLIC_URL,
      }
    );

    sendJson(res, 202, {
      job_id: id,
      status: "publishing",
      tests: "not-run",
      message: "Approval accepted. A scoped publisher job will create a branch and pull request.",
    });
  } catch (error) {
    sendError(res, error);
  }
};
