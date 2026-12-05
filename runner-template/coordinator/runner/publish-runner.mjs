import { readFile, readdir, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";

const API = "https://api.github.com";
const RESULT_DIR = join(process.cwd(), "agent-publication");
const MAX_RESULT_BYTES = 750000;
const MAX_PATCH_BYTES = 144 * 1024;
const MAX_CHANGES = 12;

const SAFE_EXTENSIONS = new Set([
  ".c", ".cc", ".cpp", ".cs", ".css", ".go", ".gradle", ".h", ".hpp",
  ".html", ".java", ".js", ".json", ".kt", ".kts", ".md", ".mjs",
  ".php", ".py", ".rb", ".rs", ".scss", ".sh", ".sql", ".swift",
  ".toml", ".ts", ".tsx", ".txt", ".xml", ".yaml", ".yml",
]);
const OMIT_DIRS = new Set([
  ".git", ".gradle", ".idea", ".next", ".nuxt", ".venv", "build",
  "coverage", "dist", "node_modules", "out", "target", "vendor",
]);
const OMIT_FILES = new Set([
  ".env", ".npmrc", "local.properties", "secrets.properties",
  "keystore.properties", "id_rsa", "id_ed25519",
]);

function safePath(path) {
  if (typeof path !== "string" || !path || path.length > 240 ||
      path.startsWith("/") || path.includes("\\") || path.includes("\0")) return false;
  const parts = path.split("/");
  if (parts.some((part) => !part || part === "." || part === ".." || !/^[A-Za-z0-9_@+.-]+$/.test(part))) return false;
  if (parts.some((part) => OMIT_DIRS.has(part.toLowerCase()))) return false;
  if (path.startsWith(".github/workflows/") || path.startsWith(".github/actions/")) return false;
  const filename = parts[parts.length - 1].toLowerCase();
  if (OMIT_FILES.has(filename) || filename.startsWith(".env.")) return false;
  if (/(secret|credential|token|private.?key)/i.test(filename)) return false;
  if (/\.(pem|key|p12|pfx|jks|keystore|sqlite|db|png|jpe?g|gif|webp|zip|jar|class|dex)$/i.test(filename)) return false;
  return SAFE_EXTENSIONS.has(filename.includes(".") ? `.${filename.split(".").pop()}` : "");
}

function assertBranch(value) {
  if (typeof value !== "string" || !/^[A-Za-z0-9._/-]+$/.test(value) ||
      value.length > 120 || value.startsWith("/") || value.endsWith("/") ||
      value.includes("..") || value.includes("//")) {
    throw new Error("Approved base branch is invalid.");
  }
  return value;
}

function assertRepo(value) {
  if (typeof value !== "string" || !/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(value)) {
    throw new Error("Approved repository name is invalid.");
  }
  return value;
}

async function githubJson(repo, token, path, options = {}) {
  const response = await fetch(`${API}/repos/${repo}${path}`, {
    method: options.method || "GET",
    headers: {
      Accept: "application/vnd.github+json",
      Authorization: `Bearer ${token}`,
      "X-GitHub-Api-Version": "2022-11-28",
      "User-Agent": "Omni-AI-Approved-Publisher",
      ...(options.body ? { "Content-Type": "application/json" } : {}),
    },
    signal: AbortSignal.timeout(15000),
    body: options.body ? JSON.stringify(options.body) : undefined,
  });
  const text = await response.text();
  let result = {};
  try { result = text ? JSON.parse(text) : {}; } catch (_) { result = {}; }
  if (!response.ok) {
    throw new Error(`GitHub API ${response.status}: ${String(result.message || "request failed").slice(0, 240)}`);
  }
  return result;
}

async function coordinatorPublishToken() {
  const coordinatorUrl = (process.env.AGENT_COORDINATOR_URL || "").replace(/\/$/, "");
  const response = await fetch(`${coordinatorUrl}/api/runner/publish-token`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "X-Agent-Runner-Secret": process.env.AGENT_RUNNER_SHARED_SECRET || "",
    },
    signal: AbortSignal.timeout(15000),
    body: JSON.stringify({
      job_ticket: process.env.AGENT_JOB_TICKET,
      approval_ticket: process.env.AGENT_APPROVAL_TICKET,
      source_run_id: process.env.AGENT_SOURCE_RUN_ID,
    }),
  });
  const text = await response.text();
  let body = {};
  try { body = text ? JSON.parse(text) : {}; } catch (_) { body = {}; }
  if (!response.ok) {
    throw new Error(`Coordinator rejected publisher credentials (${response.status}): ${String(body.error || "request denied").slice(0, 300)}`);
  }
  return body;
}

async function locatePatchArtifact() {
  const found = [];
  const stack = [{ path: join(process.cwd(), "approved-patch"), depth: 0 }];
  while (stack.length) {
    const current = stack.pop();
    if (current.depth > 4) continue;
    let entries;
    try { entries = await readdir(current.path, { withFileTypes: true }); }
    catch (error) { if (error.code === "ENOENT") continue; throw error; }
    for (const entry of entries) {
      const fullPath = join(current.path, entry.name);
      if (entry.isDirectory()) stack.push({ path: fullPath, depth: current.depth + 1 });
      else if (entry.isFile() && entry.name === "agent-result.json") found.push(fullPath);
    }
  }
  if (found.length !== 1) throw new Error("Expected exactly one agent-result.json in the approved artifact.");
  return found[0];
}

async function readAndValidateArtifact(jobId) {
  const raw = await readFile(await locatePatchArtifact());
  if (raw.length > MAX_RESULT_BYTES) throw new Error("Approved patch artifact exceeds the configured size limit.");
  const result = JSON.parse(raw.toString("utf8"));
  if (result.schema !== 1 || result.job_id !== jobId || result.status !== "review-ready" ||
      result.tests !== "not-run" || !Array.isArray(result.changes) ||
      result.changes.length < 1 || result.changes.length > MAX_CHANGES) {
    throw new Error("Approved patch artifact is invalid or does not match this job.");
  }

  let totalBytes = 0;
  const seen = new Set();
  for (const change of result.changes) {
    if (!safePath(change?.path) || !["create", "update", "delete"].includes(change.action) ||
        seen.has(change.path)) {
      throw new Error("Approved patch contains an unsafe or duplicate file path.");
    }
    seen.add(change.path);
    if (change.action === "delete") {
      if (change.content !== null) throw new Error(`Delete patch for ${change.path} is malformed.`);
      continue;
    }
    if (typeof change.content !== "string" || Buffer.byteLength(change.content, "utf8") > 32000) {
      throw new Error(`Approved file ${change.path} is missing text or exceeds 32 KB.`);
    }
    totalBytes += Buffer.byteLength(change.content, "utf8");
    if (totalBytes > MAX_PATCH_BYTES) throw new Error("Approved patch exceeds the 144 KB output limit.");
  }
  return result;
}

function makeBranchName(jobId) {
  const suffix = jobId.replace(/[^a-z0-9-]/gi, "").slice(0, 24).toLowerCase();
  return `omni-ai-agent-${suffix}`;
}

async function main() {
  const jobId = process.env.AGENT_JOB_ID || "unknown";
  const outputPath = join(RESULT_DIR, "publication.json");
  try {
    const expectedCoordinator = process.env.AGENT_COORDINATOR_URL || "";
    if (!expectedCoordinator.startsWith("https://") ||
        !process.env.AGENT_RUNNER_SHARED_SECRET ||
        !process.env.AGENT_JOB_TICKET || !process.env.AGENT_APPROVAL_TICKET ||
        !process.env.AGENT_SOURCE_RUN_ID) {
      throw new Error("Publisher configuration is incomplete.");
    }
    console.log(`::add-mask::${process.env.AGENT_JOB_TICKET}`);
    console.log(`::add-mask::${process.env.AGENT_APPROVAL_TICKET}`);
    const credentials = await coordinatorPublishToken();
    if (credentials.job_id !== jobId ||
        (credentials.permissions?.contents !== "write") ||
        (credentials.permissions?.pull_requests !== "write")) {
      throw new Error("Coordinator returned an unexpected publisher token scope.");
    }
    console.log(`::add-mask::${credentials.repository_write_token}`);

    const repo = assertRepo(credentials.repository);
    const baseRef = assertBranch(credentials.base_ref);
    const artifact = await readAndValidateArtifact(jobId);
    const baseRefPath = baseRef.split("/").map(encodeURIComponent).join("/");
    const target = await githubJson(repo, credentials.repository_write_token, `/git/ref/heads/${baseRefPath}`);
    if (target.object?.sha !== credentials.base_sha) {
      throw new Error("The selected base branch changed after the agent patch was generated. Generate a fresh patch before approving.");
    }

    const branch = makeBranchName(jobId);
    await githubJson(repo, credentials.repository_write_token, "/git/refs", {
      method: "POST",
      body: { ref: `refs/heads/${branch}`, sha: credentials.base_sha },
    });

    const changes = artifact.changes.slice().sort((a, b) => a.path.localeCompare(b.path));
    for (const change of changes) {
      let existingSha;
      if (change.action !== "create") {
        try {
          const existing = await githubJson(
            repo,
            credentials.repository_write_token,
            `/contents/${change.path.split("/").map(encodeURIComponent).join("/")}?ref=${encodeURIComponent(branch)}`
          );
          if (Array.isArray(existing)) throw new Error(`Path ${change.path} is a directory.`);
          existingSha = existing.sha;
        } catch (error) {
          if (/GitHub API 404/.test(error.message)) {
            throw new Error(`Approved file ${change.path} no longer exists on the base branch.`);
          }
          throw error;
        }
      }
      if (change.action === "create") {
        try {
          const existing = await githubJson(
            repo,
            credentials.repository_write_token,
            `/contents/${change.path.split("/").map(encodeURIComponent).join("/")}?ref=${encodeURIComponent(branch)}`
          );
          if (existing && existing.sha) throw new Error(`Cannot create ${change.path}; it already exists.`);
        } catch (error) {
          if (!/GitHub API 404/.test(error.message)) throw error;
        }
      }

      const contentPath = `/contents/${change.path.split("/").map(encodeURIComponent).join("/")}`;
      const commitMessage = `Omni AI agent: ${artifact.summary || "propose source changes"}`.slice(0, 240);
      if (change.action === "delete") {
        await githubJson(repo, credentials.repository_write_token, contentPath, {
          method: "DELETE",
          body: { message: commitMessage, branch, sha: existingSha },
        });
      } else {
        await githubJson(repo, credentials.repository_write_token, contentPath, {
          method: "PUT",
          body: {
            message: commitMessage,
            branch,
            sha: change.action === "create" ? undefined : existingSha,
            content: Buffer.from(change.content, "utf8").toString("base64"),
          },
        });
      }
    }

    const pull = await githubJson(repo, credentials.repository_write_token, "/pulls", {
      method: "POST",
      body: {
        title: `Omni AI agent: ${String(artifact.summary || "proposed changes").slice(0, 180)}`,
        head: branch,
        base: baseRef,
        body: [
          "## Omni AI patch",
          "",
          String(artifact.summary || "Proposed source changes.").slice(0, 1200),
          "",
          "### Reviewer feedback",
          String(artifact.review?.summary || "Review feedback unavailable.").slice(0, 1600),
          "",
          "### Review findings",
          ...((Array.isArray(artifact.review?.findings) ? artifact.review.findings : []).map((finding) =>
            `- **${String(finding.severity || "info").toUpperCase()}** ${String(finding.title || "").slice(0, 120)}${finding.file ? ` (${String(finding.file).slice(0, 200)})` : ""}: ${String(finding.details || "").slice(0, 500)}`
          )),
          "",
          "**Tests: Not run.** The patch runner did not execute repository scripts, tests, or builds.",
          "",
          "This pull request was opened only after explicit in-app user approval. It was not auto-merged.",
        ].join("\n").slice(0, 6000),
        maintainer_can_modify: false,
        draft: true,
      },
    });

    const publication = {
      schema: 1,
      job_id: jobId,
      status: "pull-request-opened",
      repository: repo,
      branch,
      pull_request_url: pull.html_url || "",
      pull_request_number: pull.number || null,
      tests: "not-run",
      created_at: new Date().toISOString(),
    };
    await mkdir(RESULT_DIR, { recursive: true });
    await writeFile(outputPath, JSON.stringify(publication, null, 2), { mode: 0o600 });
    console.log(`Opened draft pull request ${publication.pull_request_url}`);
  } catch (error) {
    const publication = {
      schema: 1,
      job_id: jobId,
      status: "failed",
      error: String(error?.message || "Approved patch publication failed.").slice(0, 1000),
      tests: "not-run",
      created_at: new Date().toISOString(),
    };
    await mkdir(RESULT_DIR, { recursive: true });
    await writeFile(outputPath, JSON.stringify(publication, null, 2), { mode: 0o600 }).catch(() => {});
    console.error(`Approved patch publication failed: ${publication.error}`);
    process.exitCode = 1;
  }
}

await main();
