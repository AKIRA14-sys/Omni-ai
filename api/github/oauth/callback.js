"use strict";

const { createHash } = require("node:crypto");
const { HttpError, readJson, sendError, sendJson, requireMethod } = require("../../../coordinator/lib/http");
const { exchangeOAuthCode, getAuthenticatedUser, listUserAppInstallations } = require("../../../coordinator/lib/github");
const { secretFromEnv, signToken, verifyToken } = require("../../../coordinator/lib/security");

const APP_CALLBACK = "com.aicodingagent.app://agent/github/callback";

function redirect(res, url) {
  res.statusCode = 302;
  res.setHeader("Cache-Control", "no-store");
  res.setHeader("Referrer-Policy", "no-referrer");
  res.setHeader("Location", url.toString());
  res.end();
}

function appInstallUrl() {
  const slug = process.env.GITHUB_APP_SLUG || "";
  if (!/^[A-Za-z0-9-]+$/.test(slug)) {
    throw new HttpError(503, "GitHub App slug is not configured.");
  }
  return `https://github.com/apps/${encodeURIComponent(slug)}/installations/new`;
}

function makeSession(user, installations) {
  return signToken({
    typ: "session",
    sub: user.id,
    login: user.login,
    installations,
  }, secretFromEnv("SESSION_SIGNING_SECRET"), 7 * 24 * 60 * 60);
}

async function githubOAuthCallback(req, res) {
  try {
    if (req.method !== "GET") throw new HttpError(405, "Use GET for this endpoint.");
    const state = typeof req.query.state === "string" ? req.query.state : "";
    if (!state) throw new HttpError(400, "GitHub did not return authorization state.");
    let claims;
    try {
      claims = verifyToken(state, secretFromEnv("STATE_SIGNING_SECRET"), "oauth");
    } catch (_) {
      throw new HttpError(401, "GitHub connection expired. Start again from Omni AI.");
    }
    if (!/^[A-Za-z0-9_-]{43}$/.test(claims.code_challenge || "")) {
      throw new HttpError(400, "GitHub authorization state is invalid.");
    }

    const target = new URL(APP_CALLBACK);
    target.searchParams.set("state", state);
    if (req.query && typeof req.query.error === "string") {
      target.searchParams.set("error", "authorization_denied");
    } else {
      const code = typeof req.query.code === "string" ? req.query.code : "";
      if (!code || code.length > 2048) throw new HttpError(400, "GitHub did not return a valid authorization code.");
      // The native callback carries only the one-time OAuth code and signed state.
      // PKCE keeps the code verifier on-device, so a competing custom-scheme app
      // cannot redeem an intercepted code.
      target.searchParams.set("code", code);
    }
    redirect(res, target);
  } catch (error) {
    sendError(res, error);
  }
}

async function exchangeGitHubOAuthCode(req, res) {
  try {
    requireMethod(req, "POST");
    const body = await readJson(req, 12000);
    const code = typeof body.code === "string" ? body.code : "";
    const state = typeof body.state === "string" ? body.state : "";
    const verifier = typeof body.code_verifier === "string" ? body.code_verifier : "";
    if (!code || code.length > 2048 || !state || !/^[A-Za-z0-9._~-]{43,128}$/.test(verifier)) {
      throw new HttpError(400, "OAuth exchange request is incomplete.");
    }

    let claims;
    try {
      claims = verifyToken(state, secretFromEnv("STATE_SIGNING_SECRET"), "oauth");
    } catch (_) {
      throw new HttpError(401, "GitHub authorization expired. Start the connection again.");
    }
    const challenge = createHash("sha256").update(verifier, "ascii").digest("base64url");
    if (challenge !== claims.code_challenge) {
      throw new HttpError(403, "PKCE verification failed. Start the GitHub connection again.");
    }

    const oauthToken = await exchangeOAuthCode(code, verifier);
    const user = await getAuthenticatedUser(oauthToken);
    const installations = await listUserAppInstallations(oauthToken);
    if (!installations.length) {
      return sendJson(res, 409, {
        error: "Install the GitHub App, then return to Omni AI to finish connecting.",
        needs_installation: true,
        installation_url: appInstallUrl(),
        login: user.login,
      });
    }

    sendJson(res, 200, {
      session: makeSession(user, installations),
      login: user.login,
      installation_count: installations.length,
      expires_in_seconds: 7 * 24 * 60 * 60,
    });
  } catch (error) {
    sendError(res, error);
  }
}

function isExchangeRequest(req) {
  const operation = req.query && req.query.operation;
  return operation === "exchange" || (Array.isArray(operation) && operation.includes("exchange"));
}

// Single Hobby-plan serverless function for both OAuth URLs. vercel.json rewrites
// /api/github/oauth/exchange here with operation=exchange; each handler still
// enforces its original method check and error response first.
async function githubOAuth(req, res) {
  if (isExchangeRequest(req)) {
    return exchangeGitHubOAuthCode(req, res);
  }
  return githubOAuthCallback(req, res);
}

module.exports = githubOAuth;
module.exports.callback = githubOAuthCallback;
module.exports.exchange = exchangeGitHubOAuthCode;
