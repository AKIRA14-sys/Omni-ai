"use strict";

const { requireSession } = require("../../coordinator/lib/auth");
const { HttpError, sendError, sendJson, requireMethod } = require("../../coordinator/lib/http");
const { listInstallationRepositories } = require("../../coordinator/lib/github");

module.exports = async function listGitHubRepositories(req, res) {
  try {
    requireMethod(req, "GET");
    const session = requireSession(req);
    if (session.installations.length > 20) {
      throw new HttpError(429, "Too many GitHub App installations are linked for one session.");
    }

    const collected = new Map();
    for (const installation of session.installations) {
      const repositories = await listInstallationRepositories(installation.id);
      for (const repo of repositories) {
        collected.set(repo.full_name.toLowerCase(), repo);
        if (collected.size >= 500) break;
      }
      if (collected.size >= 500) break;
    }

    sendJson(res, 200, {
      repositories: Array.from(collected.values()).sort((a, b) =>
        a.full_name.localeCompare(b.full_name)
      ),
      truncated: collected.size >= 500,
    });
  } catch (error) {
    sendError(res, error);
  }
};
