"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { createHmac, randomBytes } = require("node:crypto");
const {
  assertSessionMatches,
  decryptString,
  encryptString,
  parseBearer,
  parseJobTicket,
  signToken,
  verifyRunnerSecret,
  verifyToken,
} = require("../lib/security");
const { requireJob, requireRunnerJob, requireSession } = require("../lib/auth");

const secret = "test-secret-material-" + randomBytes(32).toString("hex");

test("signed tokens preserve claims and enforce expected purpose", () => {
  const token = signToken({ typ: "session", sub: 123, login: "octo" }, secret, 60);
  const claims = verifyToken(token, secret, "session");
  assert.equal(claims.sub, 123);
  assert.equal(claims.login, "octo");
  assert.throws(() => verifyToken(token, secret, "job"), /wrong purpose/);
  assert.throws(() => verifyToken(token + "x", secret, "session"), /Invalid signed token/);
});

test("token verifier rejects expiry and malformed claims", () => {
  const encoded = Buffer.from(JSON.stringify({ typ: "job", exp: 1 })).toString("base64url");
  const signature = createHmac("sha256", secret).update(encoded).digest("base64url");
  assert.throws(() => verifyToken(`${encoded}.${signature}`, secret, "job"), /expired/);
  assert.throws(() => verifyToken("not-a-token", secret, "job"), /Invalid signed token/);
});

test("AES-GCM state encryption authenticates ciphertext", () => {
  const key = randomBytes(32);
  const encrypted = encryptString("opaque-oauth-token", key);
  assert.equal(decryptString(encrypted, key), "opaque-oauth-token");
  const parts = encrypted.split(".");
  parts[2] = Buffer.from("tampered").toString("base64url");
  assert.throws(() => decryptString(parts.join("."), key));
});

test("bearer, job-ticket, and runner-secret helpers use expected headers", () => {
  process.env.AGENT_RUNNER_SHARED_SECRET = "r".repeat(48);
  const req = { headers: {
    authorization: "Bearer session-token",
    "x-agent-job-ticket": "job-token",
    "x-agent-runner-secret": process.env.AGENT_RUNNER_SHARED_SECRET,
  } };
  assert.equal(parseBearer(req), "session-token");
  assert.equal(parseJobTicket(req), "job-token");
  assert.equal(verifyRunnerSecret(req), true);
  assert.equal(verifyRunnerSecret({ headers: { "x-agent-runner-secret": "wrong" } }), false);
  delete process.env.AGENT_RUNNER_SHARED_SECRET;
});

test("session and job authorizations are bound to the connected GitHub user and installation", () => {
  process.env.SESSION_SIGNING_SECRET = secret;
  process.env.JOB_SIGNING_SECRET = secret + "job";
  const session = signToken({
    typ: "session",
    sub: 77,
    installations: [{ id: 9001, accountLogin: "owner" }],
  }, process.env.SESSION_SIGNING_SECRET, 600);
  const job = signToken({ typ: "job", job_id: "abc", sub: 77, installation_id: 9001 }, process.env.JOB_SIGNING_SECRET, 600);
  const req = { headers: { authorization: `Bearer ${session}`, "x-agent-job-ticket": job } };
  const verifiedSession = requireSession(req);
  assert.equal(verifiedSession.sub, 77);
  assert.equal(requireJob(req, verifiedSession, "abc").job_id, "abc");
  assert.throws(() => requireJob(req, verifiedSession, "different"), /does not match/);
  assert.throws(() => assertSessionMatches(verifiedSession, { sub: 99, installation_id: 9001 }), /does not belong/);
  delete process.env.SESSION_SIGNING_SECRET;
  delete process.env.JOB_SIGNING_SECRET;
});

test("runner authorization requires both a signed ticket and shared secret", () => {
  process.env.JOB_SIGNING_SECRET = secret;
  process.env.AGENT_RUNNER_SHARED_SECRET = "s".repeat(48);
  const ticket = signToken({ typ: "job", job_id: "abc", sub: 1 }, secret, 60);
  const req = { headers: {
    authorization: `Bearer ${ticket}`,
    "x-agent-runner-secret": process.env.AGENT_RUNNER_SHARED_SECRET,
  } };
  assert.equal(requireRunnerJob(req).ticket.job_id, "abc");
  assert.throws(() => requireRunnerJob({ headers: { authorization: `Bearer ${ticket}` } }), /Runner authentication/);
  delete process.env.JOB_SIGNING_SECRET;
  delete process.env.AGENT_RUNNER_SHARED_SECRET;
});
