"use strict";

class HttpError extends Error {
  constructor(statusCode, message) {
    super(message);
    this.name = "HttpError";
    this.statusCode = statusCode;
  }
}

function sendJson(res, statusCode, value) {
  res.setHeader("Cache-Control", "no-store");
  res.setHeader("Content-Type", "application/json; charset=utf-8");
  res.statusCode = statusCode;
  res.end(JSON.stringify(value));
}

function sendError(res, error) {
  const status = error instanceof HttpError ? error.statusCode : 500;
  const message = error instanceof HttpError
    ? error.message
    : "Coordinator request failed. Check server configuration and logs.";
  return sendJson(res, status, { error: message });
}

function requireMethod(req, method) {
  if (req.method !== method) {
    throw new HttpError(405, `Use ${method} for this endpoint.`);
  }
}

async function readJson(req, maximumBytes = 32768) {
  if (req.body && typeof req.body === "object") {
    let size;
    try {
      size = Buffer.byteLength(JSON.stringify(req.body), "utf8");
    } catch (_) {
      throw new HttpError(400, "Request body must be valid JSON.");
    }
    if (size > maximumBytes) throw new HttpError(413, "Request body is too large.");
    return req.body;
  }
  if (typeof req.body === "string") {
    if (Buffer.byteLength(req.body, "utf8") > maximumBytes) {
      throw new HttpError(413, "Request body is too large.");
    }
    try {
      return JSON.parse(req.body);
    } catch (_) {
      throw new HttpError(400, "Request body must be valid JSON.");
    }
  }

  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > maximumBytes) {
      throw new HttpError(413, "Request body is too large.");
    }
    chunks.push(chunk);
  }
  if (size === 0) return {};
  try {
    return JSON.parse(Buffer.concat(chunks).toString("utf8"));
  } catch (_) {
    throw new HttpError(400, "Request body must be valid JSON.");
  }
}

function requireString(value, name, maximumLength) {
  if (typeof value !== "string" || !value.trim() || value.length > maximumLength) {
    throw new HttpError(400, `${name} is required and must be at most ${maximumLength} characters.`);
  }
  return value.trim();
}

function requireInstallationId(value) {
  if (!Number.isSafeInteger(value) || value <= 0) {
    throw new HttpError(400, "A valid GitHub App installation is required.");
  }
  return value;
}

module.exports = {
  HttpError,
  readJson,
  requireInstallationId,
  requireMethod,
  requireString,
  sendError,
  sendJson,
};
