"use strict";

const { requireJob, requireSession } = require("../../../coordinator/lib/auth");
const { HttpError, sendError, sendJson, requireMethod } = require("../../../coordinator/lib/http");
const { cancelWorkflowRun, deleteArtifact, getWorkflowRun, listRunArtifacts } = require("../../../coordinator/lib/github");

module.exports = async function rejectAgentJob(req, res) {
  try {
    requireMethod(req, "POST");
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
    if (!run) {
      return sendJson(res, 200, { job_id: id, status: "rejected", artifact_deleted: false });
    }

    let artifactDeleted = false;
    if (run.status !== "completed") {
      await cancelWorkflowRun(session, run.id);
    }
    const artifacts = await listRunArtifacts(session, run.id);
    const artifact = artifacts.find((item) => item.name === `agent-result-${id}`);
    if (artifact && !artifact.expired) {
      await deleteArtifact(session, artifact.id);
      artifactDeleted = true;
    }
    sendJson(res, 200, { job_id: id, status: "rejected", artifact_deleted: artifactDeleted });
  } catch (error) {
    sendError(res, error);
  }
};
