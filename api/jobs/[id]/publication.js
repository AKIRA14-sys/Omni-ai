"use strict";

const { requireJob, requireSession } = require("../../../coordinator/lib/auth");
const { HttpError, sendError, sendJson, requireMethod } = require("../../../coordinator/lib/http");
const { getArtifactDownloadUrl, getWorkflowRun, listRunArtifacts } = require("../../../coordinator/lib/github");

module.exports = async function getAgentPublication(req, res) {
  try {
    requireMethod(req, "GET");
    const session = requireSession(req);
    const id = req.query && req.query.id;
    if (typeof id !== "string" || !/^[0-9a-f-]{36}$/i.test(id)) {
      throw new HttpError(400, "Job ID is invalid.");
    }
    requireJob(req, session, id);

    const run = await getWorkflowRun(
      session,
      process.env.AGENT_PUBLISH_WORKFLOW || "agent-publish.yml",
      id,
      "Agent publish"
    );
    if (!run) return sendJson(res, 200, { job_id: id, status: "not-started", tests: "not-run" });
    if (run.status !== "completed") {
      return sendJson(res, 200, { job_id: id, status: run.status, tests: "not-run" });
    }
    const artifacts = await listRunArtifacts(session, run.id);
    const artifact = artifacts.find((item) =>
      item.name === `agent-publication-${id}` && !item.expired
    );
    if (!artifact) {
      return sendJson(res, 200, {
        job_id: id,
        status: run.conclusion === "success" ? "completed" : "failed",
        workflow_url: run.html_url || "",
        tests: "not-run",
      });
    }
    const downloadUrl = await getArtifactDownloadUrl(session, artifact.id);
    sendJson(res, 200, {
      job_id: id,
      status: "completed",
      conclusion: run.conclusion || null,
      workflow_url: run.html_url || "",
      artifact_name: artifact.name,
      expires_at: artifact.expires_at || "",
      download_url: downloadUrl,
      tests: "not-run",
    });
  } catch (error) {
    sendError(res, error);
  }
};
