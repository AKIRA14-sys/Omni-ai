"use strict";

const { requireRunnerJob } = require("../../coordinator/lib/auth");
const { HttpError, sendError, sendJson, requireMethod } = require("../../coordinator/lib/http");
const { createInstallationToken } = require("../../coordinator/lib/github");

module.exports = async function leaseAgentJob(req, res) {
  try {
    requireMethod(req, "POST");
    const { ticket } = requireRunnerJob(req);
    if (ticket.consent_code !== true || ticket.tests !== false) {
      throw new HttpError(403, "This job does not satisfy the patch-only consent policy.");
    }

    const owner = ticket.repository.split("/")[0];
    const name = ticket.repository.split("/")[1];
    if (ticket.repository_owner !== owner ||
        !Number.isSafeInteger(ticket.installation_id) || ticket.installation_id <= 0) {
      throw new HttpError(403, "Job repository authorization is invalid.");
    }

    const readToken = await createInstallationToken(
      ticket.installation_id,
      { contents: "read" },
      name
    );
    sendJson(res, 200, {
      job_id: ticket.job_id,
      repository: ticket.repository,
      base_ref: ticket.base_ref,
      base_sha: ticket.base_sha,
      task: ticket.task,
      models: ticket.models,
      consent_code: true,
      execute_commands: false,
      tests: "not-run",
      repository_read_token: readToken,
    });
  } catch (error) {
    sendError(res, error);
  }
};
