"use strict";

const {
  createCipheriv,
  createDecipheriv,
  createHmac,
  randomBytes,
  timingSafeEqual,
} = require("node:crypto");

function base64url(value) {
  return Buffer.from(value).toString("base64url");
}

function decodeBase64url(value) {
  return Buffer.from(value, "base64url");
}

function secretFromEnv(name, minimumBytes = 32) {
  const value = process.env[name];
  if (!value || Buffer.byteLength(value, "utf8") < minimumBytes) {
    throw new Error(`${name} is missing or too short.`);
  }
  return value;
}

function signToken(payload, secret, ttlSeconds) {
  if (!secret || Buffer.byteLength(secret, "utf8") < 32) {
    throw new Error("Signing secret must contain at least 32 bytes.");
  }
  const now = Math.floor(Date.now() / 1000);
  const claims = {
    ...payload,
    iat: now,
    exp: now + Math.max(1, Math.floor(ttlSeconds)),
  };
  const encoded = base64url(JSON.stringify(claims));
  const signature = createHmac("sha256", secret)
    .update(encoded)
    .digest("base64url");
  return `${encoded}.${signature}`;
}

function verifyToken(token, secret, expectedType) {
  if (typeof token !== "string" || token.length > 60000 || !secret) {
    throw new Error("Invalid signed token.");
  }
  const pieces = token.split(".");
  if (pieces.length !== 2) throw new Error("Invalid signed token.");

  const expected = createHmac("sha256", secret)
    .update(pieces[0])
    .digest();
  let actual;
  try {
    actual = decodeBase64url(pieces[1]);
  } catch (_) {
    throw new Error("Invalid signed token.");
  }
  if (actual.length !== expected.length || !timingSafeEqual(actual, expected)) {
    throw new Error("Invalid signed token.");
  }

  let claims;
  try {
    claims = JSON.parse(decodeBase64url(pieces[0]).toString("utf8"));
  } catch (_) {
    throw new Error("Invalid signed token.");
  }
  const now = Math.floor(Date.now() / 1000);
  if (!claims || !Number.isFinite(claims.exp) || claims.exp <= now) {
    throw new Error("Signed token has expired.");
  }
  if (expectedType && claims.typ !== expectedType) {
    throw new Error("Signed token has the wrong purpose.");
  }
  return claims;
}

function encryptionKeyFromEnv(name) {
  const value = process.env[name];
  if (!value) throw new Error(`${name} is not configured.`);
  let key;
  if (/^[0-9a-f]{64}$/i.test(value)) {
    key = Buffer.from(value, "hex");
  } else {
    key = Buffer.from(value, "base64");
  }
  if (key.length !== 32) {
    throw new Error(`${name} must encode exactly 32 random bytes as hex or base64.`);
  }
  return key;
}

function encryptString(plaintext, key) {
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, iv);
  const ciphertext = Buffer.concat([
    cipher.update(String(plaintext), "utf8"),
    cipher.final(),
  ]);
  const tag = cipher.getAuthTag();
  return [iv, tag, ciphertext].map(base64url).join(".");
}

function decryptString(value, key) {
  const parts = typeof value === "string" ? value.split(".") : [];
  if (parts.length !== 3) throw new Error("Invalid encrypted state.");
  const [iv, tag, ciphertext] = parts.map(decodeBase64url);
  if (iv.length !== 12 || tag.length !== 16) {
    throw new Error("Invalid encrypted state.");
  }
  const decipher = createDecipheriv("aes-256-gcm", key, iv);
  decipher.setAuthTag(tag);
  return Buffer.concat([
    decipher.update(ciphertext),
    decipher.final(),
  ]).toString("utf8");
}

function parseBearer(req) {
  const header = req.headers && req.headers.authorization;
  if (typeof header !== "string" || !header.startsWith("Bearer ")) return "";
  return header.slice(7).trim();
}

function parseJobTicket(req) {
  const header = req.headers && req.headers["x-agent-job-ticket"];
  if (typeof header === "string" && header.trim()) return header.trim();
  return "";
}

function verifyRunnerSecret(req) {
  const expectedValue = process.env.AGENT_RUNNER_SHARED_SECRET || "";
  const actualValue = req.headers && req.headers["x-agent-runner-secret"];
  if (Buffer.byteLength(expectedValue, "utf8") < 32 || typeof actualValue !== "string") return false;
  const expected = Buffer.from(expectedValue, "utf8");
  const actual = Buffer.from(actualValue, "utf8");
  return expected.length === actual.length && timingSafeEqual(expected, actual);
}

function assertSessionMatches(session, ticket) {
  if (!session || !ticket || session.sub !== ticket.sub ||
      !Number.isInteger(ticket.installation_id) ||
      !Array.isArray(session.installations) ||
      !session.installations.some((item) => item.id === ticket.installation_id)) {
    throw new Error("This job does not belong to the connected GitHub session.");
  }
}

module.exports = {
  base64url,
  decryptString,
  encryptString,
  encryptionKeyFromEnv,
  parseBearer,
  parseJobTicket,
  secretFromEnv,
  signToken,
  verifyToken,
  verifyRunnerSecret,
  assertSessionMatches,
};
