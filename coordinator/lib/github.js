"use strict";

const { createSign } = require("node:crypto");
const { HttpError } = require("./http");

const API = "https://api.github.com";
const API_VERSION = "2022-11-28";

function getAppConfig() {
  const appId = process.env.GITHUB_APP_ID;
  const privateKey = process.env.GITHUB_APP_PRIVATE_KEY;
  if (!appId || !privateKey) {
    throw new HttpError(503, "GitHub App credentials are not configured on the coordinator.");
  }
  return {
    appId,
    privateKey: privateKey.replace(/\\n/g, "\n"),
    clientId: process.env.GITHUB_APP_CLIENT_ID || "",
    clientSecret: process.env.GITHUB_APP_CLIENT_SECRET || "",
    slug: process.env.GITHUB_APP_SLUG || "",
  };
}

function jwtPart(value) {
  return Buffer.from(JSON.stringify(value)).toString("base64url");
}

function createAppJwt() {
  const { appId, privateKey } = getAppConfig();
  const now = Math.floor(Date.now() / 1000);
  const unsigned = `${jwtPart({ alg: "RS256", typ: "JWT" })}.${jwtPart({
    iat: now - 30,
    exp: now + 540,
    iss: appId,
  })}`;
  const signer = createSign("RSA-SHA256");
  signer.update(unsigned);
  signer.end();
  return `${unsigned}.${signer.sign(privateKey, "base64url")}`;
}

async function githubRequest(pathOrUrl, token, options = {}) {
  const url = pathOrUrl.startsWith("https://") ? pathOrUrl : `${API}${pathOrUrl}`;
  const headers = {
    Accept: "application/vnd.github+json",
    "X-GitHub-Api-Version": API_VERSION,
    "User-Agent": "Omni-AI-Agent-Coordinator",
    ...options.headers,
  };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (options.body !== undefined) headers["Content-Type"] = "application/json";

  let response;
  try {
    response = await fetch(url, {
      method: options.method || "GET",
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      redirect: options.redirect || "follow",
      signal: AbortSignal.timeout(15000),
    });
  } catch (_) {
    throw new HttpError(502, "Could not reach GitHub. Try again later.");
  }

  if (options.allowRedirect && response.status >= 300 && response.status < 400) {
    return { response, location: response.headers.get("location") || "" };
  }

  const text = await response.text();
  let body = {};
  if (text) {
    try {
      body = JSON.parse(text);
    } catch (_) {
      body = { message: "GitHub returned an unreadable response." };
    }
  }
  if (!response.ok) {
    const status = response.status === 404 ? 404 : response.status === 401 || response.status === 403 ? response.status : 502;
    const githubMessage = typeof body.message === "string" ? body.message : "GitHub request failed.";
    throw new HttpError(status, `GitHub API ${response.status}: ${githubMessage.slice(0, 240)}`);
  }
  return { response, body };
}

async function githubJson(path, token, options = {}) {
  const result = await githubRequest(path, token, options);
  return result.body;
}

async function exchangeOAuthCode(code, codeVerifier) {
  const { clientId, clientSecret } = getAppConfig();
  if (!clientId || !clientSecret) {
    throw new HttpError(503, "GitHub App OAuth credentials are not configured.");
  }
  const publicUrl = process.env.COORDINATOR_PUBLIC_URL;
  if (!publicUrl) throw new HttpError(503, "Coordinator public URL is not configured.");
  const callbackUrl = new URL("/api/github/oauth/callback", publicUrl).toString();
  const response = await fetch("https://github.com/login/oauth/access_token", {
    method: "POST",
    headers: {
      Accept: "application/json",
      "Content-Type": "application/json",
      "User-Agent": "Omni-AI-Agent-Coordinator",
    },
    body: JSON.stringify({
      client_id: clientId,
      client_secret: clientSecret,
      code,
      redirect_uri: callbackUrl,
      code_verifier: codeVerifier,
    }),
    signal: AbortSignal.timeout(15000),
  });
  const body = await response.json().catch(() => ({}));
  if (!response.ok || !body.access_token) {
    throw new HttpError(401, "GitHub authorization failed. Start the connection again.");
  }
  return body.access_token;
}

async function getAuthenticatedUser(oauthToken) {
  const user = await githubJson("/user", oauthToken);
  if (!Number.isSafeInteger(user.id) || !user.login) {
    throw new HttpError(401, "GitHub did not return a valid user identity.");
  }
  return { id: user.id, login: user.login };
}

async function listUserAppInstallations(oauthToken) {
  const appId = Number(getAppConfig().appId);
  const found = [];
  for (let page = 1; page <= 10; page++) {
    const result = await githubJson(
      `/user/installations?per_page=100&page=${page}`,
      oauthToken
    );
    const rows = Array.isArray(result.installations) ? result.installations : [];
    for (const item of rows) {
      if (Number(item.app_id) !== appId || !item.account || !Number.isSafeInteger(item.id)) continue;
      found.push({
        id: item.id,
        accountLogin: item.account.login,
        accountId: item.account.id,
        targetType: item.target_type || "",
      });
    }
    if (rows.length < 100) break;
  }
  return found;
}

async function createInstallationToken(installationId, permissions, repositoryName) {
  if (!Number.isSafeInteger(installationId) || installationId <= 0) {
    throw new HttpError(400, "Invalid GitHub App installation.");
  }
  const body = { permissions };
  if (repositoryName) body.repositories = [repositoryName];
  const result = await githubJson(
    `/app/installations/${installationId}/access_tokens`,
    createAppJwt(),
    { method: "POST", body }
  );
  if (!result.token) throw new HttpError(502, "GitHub did not issue a scoped installation token.");
  return result.token;
}

function installationForRepo(session, repository) {
  const match = /^([A-Za-z0-9_.-]+)\/([A-Za-z0-9_.-]+)$/.exec(repository || "");
  if (!match) throw new HttpError(400, "Repository must use owner/name format.");
  const owner = match[1].toLowerCase();
  const installation = (session.installations || []).find(
    (item) => String(item.accountLogin || "").toLowerCase() === owner
  );
  if (!installation) {
    throw new HttpError(403, "The connected GitHub App is not installed for this repository owner.");
  }
  return { installation, owner: match[1], name: match[2] };
}

function runnerRepository() {
  const value = process.env.AGENT_RUNNER_REPOSITORY || "";
  if (!/^([A-Za-z0-9_.-]+)\/([A-Za-z0-9_.-]+)$/.test(value)) {
    throw new HttpError(503, "AGENT_RUNNER_REPOSITORY must name a private owner/repository for agent workflows and artifacts.");
  }
  return value;
}

function centralInstallation(session) {
  const runnerRepo = runnerRepository();
  return installationForRepo(session, runnerRepo).installation;
}

async function ensurePrivateRunnerRepository(session) {
  const repo = runnerRepository();
  const { installation, owner, name } = installationForRepo(session, repo);
  const token = await createInstallationToken(
    installation.id,
    { contents: "read" },
    name
  );
  const details = await githubJson(`/repos/${owner}/${name}`, token);
  if (!details.private) {
    throw new HttpError(
      403,
      "The agent runner repository must be private because workflow inputs and artifacts contain task and patch data."
    );
  }
  return { repo, installation, details };
}

async function listInstallationRepositories(installationId) {
  const token = await createInstallationToken(
    installationId,
    { contents: "read" }
  );
  const repositories = [];
  for (let page = 1; page <= 10; page++) {
    const result = await githubJson(
      `/installation/repositories?per_page=100&page=${page}`,
      token
    );
    const rows = Array.isArray(result.repositories) ? result.repositories : [];
    for (const repo of rows) {
      if (!repo.full_name || repo.archived) continue;
      repositories.push({
        full_name: repo.full_name,
        private: Boolean(repo.private),
        default_branch: repo.default_branch || "main",
        description: repo.description || "",
      });
    }
    if (rows.length < 100) break;
  }
  return repositories;
}

async function dispatchWorkflow(session, workflowFile, inputs) {
  const { installation, name } = installationForRepo(session, runnerRepository());
  const token = await createInstallationToken(
    installation.id,
    { actions: "write", contents: "read" },
    name
  );
  const { owner } = installationForRepo(session, runnerRepository());
  await githubJson(
    `/repos/${owner}/${name}/actions/workflows/${encodeURIComponent(workflowFile)}/dispatches`,
    token,
    { method: "POST", body: { ref: process.env.AGENT_RUNNER_REF || "main", inputs } }
  );
}

async function listWorkflowRuns(session, workflowFile) {
  const { installation, owner, name } = installationForRepo(session, runnerRepository());
  const token = await createInstallationToken(
    installation.id,
    { actions: "read", contents: "read" },
    name
  );
  const result = await githubJson(
    `/repos/${owner}/${name}/actions/workflows/${encodeURIComponent(workflowFile)}/runs?per_page=100`,
    token
  );
  return Array.isArray(result.workflow_runs) ? result.workflow_runs : [];
}

async function getWorkflowRun(session, workflowFile, jobId, prefix) {
  const runs = await listWorkflowRuns(session, workflowFile);
  const expected = `${prefix} ${jobId}`;
  return runs.find((run) => run.display_title === expected) || null;
}

async function listRunArtifacts(session, runId) {
  const { installation, owner, name } = installationForRepo(session, runnerRepository());
  const token = await createInstallationToken(
    installation.id,
    { actions: "read", contents: "read" },
    name
  );
  const result = await githubJson(
    `/repos/${owner}/${name}/actions/runs/${runId}/artifacts?per_page=100`,
    token
  );
  return Array.isArray(result.artifacts) ? result.artifacts : [];
}

async function getArtifactDownloadUrl(session, artifactId) {
  const { installation, owner, name } = installationForRepo(session, runnerRepository());
  const token = await createInstallationToken(
    installation.id,
    { actions: "read", contents: "read" },
    name
  );
  const result = await githubRequest(
    `/repos/${owner}/${name}/actions/artifacts/${artifactId}/zip`,
    token,
    { allowRedirect: true, redirect: "manual" }
  );
  if (!result.location) throw new HttpError(502, "GitHub did not provide a temporary artifact download URL.");
  return result.location;
}

async function cancelWorkflowRun(session, runId) {
  const { installation, owner, name } = installationForRepo(session, runnerRepository());
  const token = await createInstallationToken(
    installation.id,
    { actions: "write", contents: "read" },
    name
  );
  await githubJson(`/repos/${owner}/${name}/actions/runs/${runId}/cancel`, token, { method: "POST", body: {} });
}

async function deleteArtifact(session, artifactId) {
  const { installation, owner, name } = installationForRepo(session, runnerRepository());
  const token = await createInstallationToken(
    installation.id,
    { actions: "write", contents: "read" },
    name
  );
  await githubJson(`/repos/${owner}/${name}/actions/artifacts/${artifactId}`, token, { method: "DELETE" });
}

module.exports = {
  API,
  createAppJwt,
  createInstallationToken,
  centralInstallation,
  deleteArtifact,
  dispatchWorkflow,
  ensurePrivateRunnerRepository,
  exchangeOAuthCode,
  getArtifactDownloadUrl,
  getAuthenticatedUser,
  getWorkflowRun,
  githubJson,
  githubRequest,
  installationForRepo,
  listInstallationRepositories,
  listRunArtifacts,
  listUserAppInstallations,
  runnerRepository,
  cancelWorkflowRun,
};
