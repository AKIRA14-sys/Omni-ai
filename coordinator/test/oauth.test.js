"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { createHash, randomBytes } = require("node:crypto");
const startConnect = require("../../api/github/connect/start.js");
const oauthRoute = require("../../api/github/oauth/callback.js");
const { callback: oauthCallback, exchange: exchangeOAuth } = oauthRoute;
const { signToken, verifyToken } = require("../lib/security");

const secret = "oauth-test-secret-" + randomBytes(32).toString("hex");

function response() {
  return {
    headers: {},
    setHeader(name, value) { this.headers[name] = value; },
    end(body) { this.body = body; },
  };
}

function setEnv(values) {
  const prior = new Map(Object.keys(values).map((key) => [key, process.env[key]]));
  Object.assign(process.env, values);
  return () => {
    for (const [key, value] of prior) {
      if (value === undefined) delete process.env[key];
      else process.env[key] = value;
    }
  };
}

test("OAuth start binds a GitHub authorization URL to an S256 PKCE challenge", async () => {
  const restore = setEnv({
    GITHUB_APP_CLIENT_ID: "Iv1.test-client",
    COORDINATOR_PUBLIC_URL: "https://coordinator.example",
    STATE_SIGNING_SECRET: secret,
  });
  try {
    const res = response();
    const challenge = Buffer.from("x".repeat(32)).toString("base64url");
    await startConnect({ method: "POST", headers: {}, body: { code_challenge: challenge } }, res);
    assert.equal(res.statusCode, 200);
    const body = JSON.parse(res.body);
    const authorize = new URL(body.authorization_url);
    assert.equal(authorize.origin, "https://github.com");
    assert.equal(authorize.searchParams.get("code_challenge"), challenge);
    assert.equal(authorize.searchParams.get("code_challenge_method"), "S256");
    assert.equal(authorize.searchParams.get("redirect_uri"), "https://coordinator.example/api/github/oauth/callback");
    assert.equal(verifyToken(body.state, secret, "oauth").code_challenge, challenge);
  } finally { restore(); }
});

test("OAuth callback returns only one-time code and signed state, never a session token", async () => {
  const restore = setEnv({ STATE_SIGNING_SECRET: secret });
  try {
    const challenge = Buffer.from("y".repeat(32)).toString("base64url");
    const state = signToken({ typ: "oauth", code_challenge: challenge }, secret, 600);
    const res = response();
    await oauthCallback({ method: "GET", query: { code: "one-time-code", state }, headers: {} }, res);
    assert.equal(res.statusCode, 302);
    assert.equal(res.headers["Cache-Control"], "no-store");
    const redirect = new URL(res.headers.Location);
    assert.equal(redirect.protocol, "com.aicodingagent.app:");
    assert.equal(redirect.searchParams.get("code"), "one-time-code");
    assert.equal(redirect.searchParams.get("state"), state);
    assert.equal(redirect.searchParams.has("session"), false);
  } finally { restore(); }
});

test("OAuth exchange rejects a mismatched PKCE verifier before contacting GitHub", async () => {
  const restore = setEnv({ STATE_SIGNING_SECRET: secret });
  const previousFetch = global.fetch;
  let calls = 0;
  global.fetch = async () => { calls++; throw new Error("fetch should not run"); };
  try {
    const verifier = randomBytes(32).toString("base64url");
    const wrongChallenge = createHash("sha256").update("different-verifier", "ascii").digest("base64url");
    const state = signToken({ typ: "oauth", code_challenge: wrongChallenge }, secret, 600);
    const res = response();
    await exchangeOAuth({
      method: "POST",
      headers: {},
      body: { code: "one-time-code", state, code_verifier: verifier },
    }, res);
    assert.equal(res.statusCode, 403);
    assert.equal(calls, 0);
  } finally {
    global.fetch = previousFetch;
    restore();
  }
});

test("OAuth exchange signs a server session after GitHub confirms the user and App installation", async () => {
  const restore = setEnv({
    GITHUB_APP_ID: "12345",
    GITHUB_APP_PRIVATE_KEY: "placeholder-used-only-for-config-in-this-test",
    GITHUB_APP_CLIENT_ID: "Iv1.test-client",
    GITHUB_APP_CLIENT_SECRET: "test-client-secret",
    COORDINATOR_PUBLIC_URL: "https://coordinator.example",
    STATE_SIGNING_SECRET: secret,
    SESSION_SIGNING_SECRET: secret + "session",
  });
  const previousFetch = global.fetch;
  const seenRequests = [];
  global.fetch = async (url, options = {}) => {
    seenRequests.push({ url: String(url), options });
    if (String(url) === "https://github.com/login/oauth/access_token") {
      const body = JSON.parse(options.body);
      assert.equal(body.code_verifier, "v".repeat(43));
      assert.equal(body.redirect_uri, "https://coordinator.example/api/github/oauth/callback");
      return new Response(JSON.stringify({ access_token: "gho_test_user_token_1234567890" }), { status: 200 });
    }
    if (String(url).endsWith("/user")) {
      return new Response(JSON.stringify({ id: 8123, login: "octo" }), { status: 200 });
    }
    if (String(url).includes("/user/installations")) {
      return new Response(JSON.stringify({ installations: [{
        id: 456,
        app_id: 12345,
        target_type: "User",
        account: { id: 8123, login: "octo" },
      }] }), { status: 200 });
    }
    throw new Error(`Unexpected request: ${url}`);
  };

  try {
    const verifier = "v".repeat(43);
    const challenge = createHash("sha256").update(verifier, "ascii").digest("base64url");
    const state = signToken({ typ: "oauth", code_challenge: challenge }, secret, 600);
    const res = response();
    await exchangeOAuth({
      method: "POST",
      headers: {},
      body: { code: "one-time-code", state, code_verifier: verifier },
    }, res);
    assert.equal(res.statusCode, 200);
    const body = JSON.parse(res.body);
    const claims = verifyToken(body.session, process.env.SESSION_SIGNING_SECRET, "session");
    assert.equal(claims.sub, 8123);
    assert.equal(claims.installations[0].id, 456);
    assert.equal(body.login, "octo");
    assert.equal(seenRequests.length, 3);
  } finally {
    global.fetch = previousFetch;
    restore();
  }
});

test("missing GitHub App installation never returns or stores the user OAuth token", async () => {
  const restore = setEnv({
    GITHUB_APP_ID: "12345",
    GITHUB_APP_PRIVATE_KEY: "placeholder-used-only-for-config-in-this-test",
    GITHUB_APP_CLIENT_ID: "Iv1.test-client",
    GITHUB_APP_CLIENT_SECRET: "test-client-secret",
    GITHUB_APP_SLUG: "omni-agent",
    COORDINATOR_PUBLIC_URL: "https://coordinator.example",
    STATE_SIGNING_SECRET: secret,
  });
  const previousFetch = global.fetch;
  global.fetch = async (url) => {
    if (String(url) === "https://github.com/login/oauth/access_token") {
      return new Response(JSON.stringify({ access_token: "gho_private_token_that_must_not_leave_server" }), { status: 200 });
    }
    if (String(url).endsWith("/user")) {
      return new Response(JSON.stringify({ id: 8123, login: "octo" }), { status: 200 });
    }
    if (String(url).includes("/user/installations")) {
      return new Response(JSON.stringify({ installations: [] }), { status: 200 });
    }
    throw new Error(`Unexpected request: ${url}`);
  };
  try {
    const verifier = "w".repeat(43);
    const challenge = createHash("sha256").update(verifier, "ascii").digest("base64url");
    const state = signToken({ typ: "oauth", code_challenge: challenge }, secret, 600);
    const res = response();
    await exchangeOAuth({
      method: "POST",
      headers: {},
      body: { code: "one-time-code", state, code_verifier: verifier },
    }, res);
    const body = JSON.parse(res.body);
    assert.equal(res.statusCode, 409);
    assert.equal(body.needs_installation, true);
    assert.equal(body.installation_url, "https://github.com/apps/omni-agent/installations/new");
    assert.equal(Object.hasOwn(body, "oauth_token"), false);
  } finally {
    global.fetch = previousFetch;
    restore();
  }
});

test("combined OAuth route preserves per-URL method checks and rewrite dispatch", async () => {
  const restore = setEnv({ STATE_SIGNING_SECRET: secret });
  try {
    const challenge = Buffer.from("z".repeat(32)).toString("base64url");
    const state = signToken({ typ: "oauth", code_challenge: challenge }, secret, 600);

    const callbackRes = response();
    await oauthRoute({ method: "GET", query: { code: "one-time-code", state }, headers: {} }, callbackRes);
    assert.equal(callbackRes.statusCode, 302);
    assert.equal(new URL(callbackRes.headers.Location).searchParams.get("code"), "one-time-code");

    const postCallbackRes = response();
    await oauthRoute({ method: "POST", query: {}, headers: {}, body: {} }, postCallbackRes);
    assert.equal(postCallbackRes.statusCode, 405);
    assert.deepEqual(JSON.parse(postCallbackRes.body), { error: "Use GET for this endpoint." });

    const getExchangeRes = response();
    await oauthRoute({ method: "GET", query: { operation: "exchange", code: "one-time-code", state }, headers: {} }, getExchangeRes);
    assert.equal(getExchangeRes.statusCode, 405);
    assert.deepEqual(JSON.parse(getExchangeRes.body), { error: "Use POST for this endpoint." });

    const postExchangeRes = response();
    await oauthRoute({ method: "POST", query: { operation: "exchange" }, headers: {}, body: {} }, postExchangeRes);
    assert.equal(postExchangeRes.statusCode, 400);
    assert.deepEqual(JSON.parse(postExchangeRes.body), { error: "OAuth exchange request is incomplete." });
  } finally { restore(); }
});
