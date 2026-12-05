"use strict";

const { HttpError, sendError } = require("../../../coordinator/lib/http");
const { secretFromEnv, verifyToken } = require("../../../coordinator/lib/security");

const APP_CALLBACK = "com.aicodingagent.app://agent/github/callback";

function redirect(res, url) {
  res.statusCode = 302;
  res.setHeader("Cache-Control", "no-store");
  res.setHeader("Referrer-Policy", "no-referrer");
  res.setHeader("Location", url.toString());
  res.end();
}

module.exports = async function githubOAuthCallback(req, res) {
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
};
