"use strict";

const { requireJob, requireSession } = require("../../../coordinator/lib/auth");
const { HttpError, sendError, sendJson, requireMethod } = require("../../../coordinator/lib/http");
const { getArtifactDownloadUrl, getWorkflowRun, listRunArtifacts } = require("../../../coordinator/lib/github");

module.exports = async function getAgentJobResult(req, res) {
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
      process.env.AGENT_PATCH_WORKFLOW || "agent-patch.yml",
      id,
      "Agent patch"
    );
    if (!run || run.status !== "completed" || run.conclusion !== "success") {
      throw new HttpError(409, "Patch artifact is not ready yet.");
    }
    const artifacts = await listRunArtifacts(session, run.id);
    const artifact = artifacts.find((item) =>
      item.name === `agent-result-${id}` && !item.expired
    );
    if (!artifact) throw new HttpError(410, "Patch artifact has expired or was deleted.");

    const downloadUrl = await getArtifactDownloadUrl(session, artifact.id);
    sendJson(res, 200, {
      job_id: id,
      artifact_name: artifact.name,
      expires_at: artifact.expires_at || "",
      download_url: downloadUrl,
      tests: "not-run",
    });
  } catch (error) {
    sendError(res, error);
  }
};
