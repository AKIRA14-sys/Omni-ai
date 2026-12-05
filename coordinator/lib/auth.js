"use strict";

const { HttpError } = require("./http");
const {
  assertSessionMatches,
  parseBearer,
  parseJobTicket,
  secretFromEnv,
  verifyRunnerSecret,
  verifyToken,
} = require("./security");

function verified(token, secretName, type, statusCode = 401) {
  if (!token) throw new HttpError(statusCode, "Authorization is required.");
  try {
    return verifyToken(token, secretFromEnv(secretName), type);
  } catch (error) {
    throw new HttpError(statusCode, error.message || "Authorization expired. Connect again.");
  }
}

function requireSession(req) {
  const session = verified(
    parseBearer(req),
    "SESSION_SIGNING_SECRET",
    "session"
  );
  if (!Number.isSafeInteger(session.sub) || !Array.isArray(session.installations)) {
    throw new HttpError(401, "GitHub session is invalid. Connect again.");
  }
  return session;
}

function requireJob(req, session, expectedJobId) {
  const ticket = verified(
    parseJobTicket(req),
    "JOB_SIGNING_SECRET",
    "job",
    403
  );
  if (expectedJobId && ticket.job_id !== expectedJobId) {
    throw new HttpError(403, "Job ticket does not match this job.");
  }
  try {
    assertSessionMatches(session, ticket);
  } catch (error) {
    throw new HttpError(403, error.message);
  }
  return ticket;
}

function requireRunnerJob(req) {
  if (!verifyRunnerSecret(req)) {
    throw new HttpError(403, "Runner authentication failed.");
  }
  const token = parseBearer(req);
  const ticket = verified(token, "JOB_SIGNING_SECRET", "job", 403);
  return { token, ticket };
}

function requireApproval(req) {
  const token = parseBearer(req);
  const approval = verified(token, "APPROVAL_SIGNING_SECRET", "approval", 403);
  return { token, approval };
}

module.exports = {
  requireApproval,
  requireJob,
  requireRunnerJob,
  requireSession,
};
