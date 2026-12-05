"use strict";

const { HttpError, readJson, sendError, sendJson, requireMethod } = require("../../../coordinator/lib/http");
const { signToken, secretFromEnv } = require("../../../coordinator/lib/security");

module.exports = async function startGitHubConnect(req, res) {
  try {
    requireMethod(req, "POST");
    const body = await readJson(req, 2048);
    const challenge = typeof body.code_challenge === "string" ? body.code_challenge : "";
    if (!/^[A-Za-z0-9_-]{43}$/.test(challenge)) {
      throw new HttpError(400, "A valid PKCE S256 challenge is required.");
    }
    const clientId = process.env.GITHUB_APP_CLIENT_ID;
    const publicUrl = process.env.COORDINATOR_PUBLIC_URL;
    if (!clientId || !publicUrl) {
      throw new HttpError(503, "GitHub connection is not configured on the coordinator.");
    }
    const base = new URL(publicUrl);
    if (base.protocol !== "https:" || base.pathname !== "/" || base.search || base.hash) {
      throw new HttpError(503, "Coordinator URL must be an HTTPS origin.");
    }
    const callback = new URL("/api/github/oauth/callback", base).toString();
    const state = signToken({
      typ: "oauth",
      code_challenge: challenge,
    }, secretFromEnv("STATE_SIGNING_SECRET"), 600);
    const authorize = new URL("https://github.com/login/oauth/authorize");
    authorize.searchParams.set("client_id", clientId);
    authorize.searchParams.set("redirect_uri", callback);
    authorize.searchParams.set("state", state);
    authorize.searchParams.set("code_challenge", challenge);
    authorize.searchParams.set("code_challenge_method", "S256");
    authorize.searchParams.set("allow_signup", "false");
    sendJson(res, 200, {
      authorization_url: authorize.toString(),
      state,
      expires_in_seconds: 600,
      pkce: "S256",
    });
  } catch (error) {
    sendError(res, error);
  }
};
