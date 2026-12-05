"use strict";

const { requireJob, requireSession } = require("../../coordinator/lib/auth");
const { HttpError, sendError, sendJson, requireMethod } = require("../../coordinator/lib/http");
const { getWorkflowRun, listRunArtifacts } = require("../../coordinator/lib/github");

function jobIdFrom(req) {
  const id = req.query && req.query.id;
  if (typeof id !== "string" || !/^[0-9a-f-]{36}$/i.test(id)) {
    throw new HttpError(400, "Job ID is invalid.");
  }
  return id;
}

module.exports = async function getAgentJob(req, res) {
  try {
    requireMethod(req, "GET");
    const session = requireSession(req);
    const id = jobIdFrom(req);
    requireJob(req, session, id);

    const run = await getWorkflowRun(
      session,
      process.env.AGENT_PATCH_WORKFLOW || "agent-patch.yml",
      id,
      "Agent patch"
    );
    if (!run) {
      return sendJson(res, 200, { job_id: id, status: "queued", tests: "not-run" });
    }

    const status = run.status === "completed"
      ? (run.conclusion === "success" ? "review-ready" : "failed")
      : run.status;
    let artifactReady = false;
    if (status === "review-ready") {
      const artifacts = await listRunArtifacts(session, run.id);
      artifactReady = artifacts.some((item) =>
        item.name === `agent-result-${id}` && !item.expired
      );
    }

    sendJson(res, 200, {
      job_id: id,
      run_id: run.id,
      status: artifactReady ? "review-ready" : status,
      conclusion: run.conclusion || null,
      html_url: run.html_url || "",
      updated_at: run.updated_at || "",
      artifact_ready: artifactReady,
      tests: "not-run",
    });
  } catch (error) {
    sendError(res, error);
  }
};
