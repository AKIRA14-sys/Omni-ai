import { mkdir, writeFile } from "node:fs/promises";
import { join, posix as pathPosix, resolve } from "node:path";
import { pathToFileURL } from "node:url";

const GITHUB_API = "https://api.github.com";
const NVIDIA_ENDPOINT = "https://integrate.api.nvidia.com/v1/chat/completions";
const OUT = join(process.cwd(), "agent-result");
const MAX_TREE_FILES = 300;
const MAX_MANIFEST_BYTES = 48 * 1024;
const MAX_SELECTED_FILES = 12;
const MAX_SOURCE_BYTES = 96 * 1024;
const MAX_PATCH_BYTES = 144 * 1024;
const MAX_TOTAL_MODEL_INPUT_BYTES = 512 * 1024;
const MAX_CHANGES = 12;
let totalModelInputBytes = 0;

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
  return true;
}

function sourceCandidate(entry) {
  if (!entry || entry.type !== "blob" || !["100644", "100755"].includes(entry.mode) || !safePath(entry.path)) return false;
  const filename = entry.path.split("/").pop();
  const extension = pathPosix.extname(filename).toLowerCase();
  return SAFE_EXTENSIONS.has(extension) && Number(entry.size || 0) <= 16000;
}

async function githubJson(path, token, options = {}) {
  const response = await fetch(`${GITHUB_API}${path}`, {
    method: options.method || "GET",
    headers: {
      Accept: "application/vnd.github+json",
      Authorization: `Bearer ${token}`,
      "X-GitHub-Api-Version": "2022-11-28",
      "User-Agent": "Omni-AI-Patch-Runner",
      ...(options.body ? { "Content-Type": "application/json" } : {}),
    },
    signal: AbortSignal.timeout(15000),
    body: options.body ? JSON.stringify(options.body) : undefined,
  });
  const text = await response.text();
  let body = {};
  try { body = text ? JSON.parse(text) : {}; } catch (_) { body = {}; }
  if (!response.ok) {
    throw new Error(`GitHub API ${response.status}: ${String(body.message || "request failed").slice(0, 240)}`);
  }
  return body;
}

async function nvidiaChat(model, messages, maxTokens) {
  const key = process.env.NVIDIA_API_KEY;
  if (!key) throw new Error("NVIDIA_API_KEY is not configured in the private runner repository.");
  const body = {
    model,
    messages,
    temperature: 0.2,
    max_tokens: maxTokens,
    stream: false,
  };
  if (model === "nvidia/nemotron-3-ultra-550b-a55b") {
    body.reasoning_effort = "high";
    body.reasoning_budget = Math.min(4096, Math.max(256, Math.floor(maxTokens / 2)));
    body.chat_template_kwargs = { force_nonempty_content: true };
  } else if (model === "nvidia/nemotron-3.5-bolt-e4b") {
    body.top_p = 0.95;
    body.seed = 42;
    body.chat_template_kwargs = { enable_thinking: true };
    body.skip_special_tokens = false;
  } else if (model === "moonshotai/kimi-k3.1-pro") {
    body.seed = 0;
    body.reasoning_effort = "low";
  } else if (model === "poolside/laguna-xs-2.1") {
    body.top_p = 0.95;
  } else if (model === "minimaxai/minimax-m3.1-flash") {
    body.seed = 0;
    body.top_p = 0.95;
  }

  const inputBytes = Buffer.byteLength(JSON.stringify(messages), "utf8");
  if (totalModelInputBytes + inputBytes > MAX_TOTAL_MODEL_INPUT_BYTES) {
    throw new Error("Per-job NVIDIA prompt input exceeded the 512 KB cap; no additional model request was sent.");
  }
  totalModelInputBytes += inputBytes;
  const response = await fetch(NVIDIA_ENDPOINT, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${key}`,
      Accept: "application/json",
      "Content-Type": "application/json",
    },
    signal: AbortSignal.timeout(120000),
    body: JSON.stringify(body),
  });
  const text = await response.text();
  let payload = {};
  try { payload = text ? JSON.parse(text) : {}; } catch (_) { payload = {}; }
  if (!response.ok) {
    throw new Error(`NVIDIA API HTTP ${response.status}: ${String(payload?.error?.message || "request failed").slice(0, 400)}`);
  }
  const content = payload?.choices?.[0]?.message?.content;
  if (typeof content !== "string" || !content.trim()) {
    throw new Error("NVIDIA returned no visible response text.");
  }
  return content.trim();
}

function parseModelJson(text) {
  let candidate = text.trim();
  candidate = candidate.replace(/^```(?:json)?\s*/i, "").replace(/\s*```$/, "");
  const first = candidate.indexOf("{");
  const last = candidate.lastIndexOf("}");
  if (first >= 0 && last > first) candidate = candidate.slice(first, last + 1);
  return JSON.parse(candidate);
}

function boundedString(value, max) {
  return typeof value === "string" ? value.trim().slice(0, max) : "";
}

function appearsToContainCredential(text) {
  const patterns = [
    /-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----/i,
    /\b(?:gh[pousr]_[A-Za-z0-9_]{20,}|github_pat_[A-Za-z0-9_]{20,})\b/,
    /\bAKIA[0-9A-Z]{16}\b/,
    /\bBearer\s+[A-Za-z0-9._~+/-]{24,}/i,
    /(?:api[_-]?key|access[_-]?token|client[_-]?secret|password|passwd)\s*[:=]\s*['"][^'"\r\n]{12,}['"]/i,
  ];
  return patterns.some((pattern) => pattern.test(text));
}

async function getCandidateFiles(repo, baseSha, token) {
  const commit = await githubJson(
    `/repos/${repo}/git/commits/${encodeURIComponent(baseSha)}`,
    token
  );
  const tree = await githubJson(
    `/repos/${repo}/git/trees/${encodeURIComponent(commit.tree.sha)}?recursive=1`,
    token
  );
  if (tree.truncated) {
    throw new Error("Repository tree is too large for this patch-only runner; no files were sent to the model.");
  }
  const entries = Array.isArray(tree.tree) ? tree.tree : [];
  const files = entries.filter((entry) => entry.type === "blob" && typeof entry.path === "string");
  if (files.length > MAX_TREE_FILES) {
    throw new Error(`Repository has more than ${MAX_TREE_FILES} tracked files; narrow the repository before using this runner.`);
  }
  const allPaths = new Set(files.map((entry) => entry.path));
  const candidates = files
    .filter(sourceCandidate)
    .sort((a, b) => a.path.localeCompare(b.path));
  if (!candidates.length) throw new Error("No eligible text/code files were found in the selected repository.");
  return { candidates, allPaths };
}

async function readBlob(repo, entry, token) {
  const blob = await githubJson(`/repos/${repo}/git/blobs/${entry.sha}`, token);
  if (blob.encoding !== "base64" || typeof blob.content !== "string") {
    throw new Error(`Could not read text file ${entry.path}.`);
  }
  const bytes = Buffer.from(blob.content.replace(/\n/g, ""), "base64");
  if (bytes.length > 16000) throw new Error(`File ${entry.path} exceeds the per-file context limit.`);
  const content = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
  if (content.includes("\0")) throw new Error(`File ${entry.path} is not plain text.`);
  if (appearsToContainCredential(content)) {
    throw new Error(`Selected file ${entry.path} appears to contain a credential; no repository source was sent to NVIDIA. Remove or rotate the credential before retrying.`);
  }
  return content;
}

function validatePlan(value, available) {
  if (!value || !Array.isArray(value.files)) throw new Error("Planner returned an invalid file-selection response.");
  const candidates = new Map(available.map((entry) => [entry.path, entry]));
  const selected = [];
  for (const path of value.files) {
    if (typeof path !== "string" || !candidates.has(path) || !safePath(path)) continue;
    if (!selected.some((entry) => entry.path === path)) selected.push(candidates.get(path));
    if (selected.length >= MAX_SELECTED_FILES) break;
  }
  if (!selected.length) throw new Error("Planner did not select any eligible files.");
  return {
    files: selected,
    summary: boundedString(value.summary, 1200),
  };
}

function validateChanges(value, available, selected, allPaths) {
  if (!value || !Array.isArray(value.changes) || value.changes.length < 1) {
    throw new Error("Coder returned no file changes.");
  }
  if (value.changes.length > MAX_CHANGES) throw new Error(`Patch exceeds the ${MAX_CHANGES}-file limit.`);
  const availablePaths = new Set(available.map((entry) => entry.path));
  const selectedMap = new Map(selected.map((item) => [item.path, item]));
  const seen = new Set();
  const changes = [];
  let totalBytes = 0;

  for (const item of value.changes) {
    const filePath = typeof item?.path === "string" ? item.path : "";
    const action = item?.action;
    if (!safePath(filePath) ||
        (action === "create" && (allPaths.has(filePath) || !SAFE_EXTENSIONS.has(pathPosix.extname(filePath).toLowerCase()))) ||
        (action !== "create" && !availablePaths.has(filePath))) {
      throw new Error("Coder proposed a path outside the safe repository file list.");
    }
    if (seen.has(filePath)) throw new Error(`Patch contains duplicate changes for ${filePath}.`);
    seen.add(filePath);
    if (!selectedMap.has(filePath) && action !== "create") {
      throw new Error(`Coder tried to edit unselected file ${filePath}.`);
    }
    if (!new Set(["create", "update", "delete"]).has(action)) {
      throw new Error(`Unsupported patch action for ${filePath}.`);
    }
    const existing = selectedMap.get(filePath);
    if (action === "create" && existing) throw new Error(`Coder tried to create existing file ${filePath}.`);
    if (action !== "create" && !existing) throw new Error(`Coder tried to change unknown file ${filePath}.`);
    if (action === "delete") {
      changes.push({ path: filePath, action, old_content: existing.content, new_content: null });
      continue;
    }
    if (typeof item.content !== "string" || item.content.length > 32000) {
      throw new Error(`Proposed file ${filePath} is missing text or exceeds 32 KB.`);
    }
    totalBytes += Buffer.byteLength(item.content, "utf8");
    if (totalBytes > MAX_PATCH_BYTES) throw new Error("Patch exceeds the 144 KB output limit.");
    changes.push({
      path: filePath,
      action,
      old_content: existing ? existing.content : "",
      new_content: item.content,
    });
  }
  return {
    summary: boundedString(value.summary, 1200),
    changes,
  };
}

function diffLines(before, after) {
  const oldLines = before ? before.replace(/\r\n/g, "\n").split("\n") : [];
  const newLines = after ? after.replace(/\r\n/g, "\n").split("\n") : [];
  if (oldLines.length * newLines.length > 250000) {
    return ["@@ full-file replacement @@", ...oldLines.map((line) => `-${line}`), ...newLines.map((line) => `+${line}`)].join("\n");
  }
  const rows = Array.from({ length: oldLines.length + 1 }, () => new Uint32Array(newLines.length + 1));
  for (let i = oldLines.length - 1; i >= 0; i--) {
    for (let j = newLines.length - 1; j >= 0; j--) {
      rows[i][j] = oldLines[i] === newLines[j]
        ? rows[i + 1][j + 1] + 1
        : Math.max(rows[i + 1][j], rows[i][j + 1]);
    }
  }
  const output = [];
  let i = 0;
  let j = 0;
  while (i < oldLines.length || j < newLines.length) {
    if (i < oldLines.length && j < newLines.length && oldLines[i] === newLines[j]) {
      output.push(` ${oldLines[i]}`);
      i++;
      j++;
    } else if (j < newLines.length &&
               (i === oldLines.length || rows[i][j + 1] >= rows[i + 1][j])) {
      output.push(`+${newLines[j++]}`);
    } else {
      output.push(`-${oldLines[i++]}`);
    }
  }
  return output.join("\n");
}

function validateReviewer(value) {
  if (!value || typeof value !== "object") return {
    summary: "Reviewer returned an invalid response.",
    findings: [{ severity: "warning", title: "Review unavailable", details: "Please inspect the patch manually." }],
  };
  const findings = Array.isArray(value.findings) ? value.findings.slice(0, 12) : [];
  return {
    summary: boundedString(value.summary, 1600) || "No reviewer summary was returned.",
    findings: findings.map((finding) => ({
      severity: ["blocker", "warning", "info"].includes(finding?.severity) ? finding.severity : "info",
      title: boundedString(finding?.title, 120),
      details: boundedString(finding?.details, 700),
      file: safePath(finding?.file) ? finding.file : "",
    })),
  };
}

async function writeResult(value) {
  await mkdir(OUT, { recursive: true });
  const serialized = JSON.stringify(value, null, 2);
  if (Buffer.byteLength(serialized, "utf8") > 750000) {
    throw new Error("Agent result exceeded the 750 KB artifact limit.");
  }
  await writeFile(join(OUT, "agent-result.json"), serialized, { mode: 0o600 });
}

async function run() {
  const ticket = process.env.AGENT_JOB_TICKET || "";
  const coordinatorUrl = (process.env.AGENT_COORDINATOR_URL || "").replace(/\/$/, "");
  const runnerSecret = process.env.AGENT_RUNNER_SHARED_SECRET || "";
  let jobId = "unknown";
  try {
    if (!ticket || !coordinatorUrl.startsWith("https://") || !runnerSecret) {
      throw new Error("Runner configuration is incomplete.");
    }
    jobId = process.env.AGENT_JOB_ID || "unknown";
    console.log(`::add-mask::${ticket}`);
    if (process.env.NVIDIA_API_KEY) console.log(`::add-mask::${process.env.NVIDIA_API_KEY}`);

    const leaseResponse = await fetch(`${coordinatorUrl}/api/runner/lease`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${ticket}`,
        "X-Agent-Runner-Secret": runnerSecret,
        "Content-Type": "application/json",
      },
      signal: AbortSignal.timeout(15000),
      body: "{}",
    });
    const leaseText = await leaseResponse.text();
    let lease = {};
    try { lease = leaseText ? JSON.parse(leaseText) : {}; } catch (_) { lease = {}; }
    if (!leaseResponse.ok) throw new Error(`Coordinator lease failed (${leaseResponse.status}): ${String(lease.error || "request denied").slice(0, 300)}`);
    jobId = lease.job_id;
    if (lease.consent_code !== true || lease.execute_commands !== false || lease.tests !== "not-run") {
      throw new Error("This request does not satisfy the patch-only execution policy.");
    }

    const repo = lease.repository;
    const { candidates, allPaths } = await getCandidateFiles(repo, lease.base_sha, lease.repository_read_token);
    const treeManifest = candidates.map(({ path, size }) => ({ path, bytes: size }));
    if (Buffer.byteLength(JSON.stringify(treeManifest), "utf8") > MAX_MANIFEST_BYTES) {
      throw new Error("Repository path manifest exceeds the 48 KB planner-context limit; no repository code was sent to NVIDIA.");
    }

    const planText = await nvidiaChat(lease.models.planner, [
      { role: "system", content: "You are the planning role in a patch-only coding agent. Inspect only the supplied repository path manifest. Choose up to twelve relevant safe text/code files for the task. Never request secrets, binaries, workflow files, build execution, tests, or shell commands. Return only JSON: {\"summary\":\"brief plan\",\"files\":[\"path\"]}." },
      { role: "user", content: JSON.stringify({ task: lease.task, repository: repo, base_ref: lease.base_ref, files: treeManifest }) },
    ], 1800);
    const plan = validatePlan(parseModelJson(planText), candidates);

    const sourceFiles = [];
    let totalSourceBytes = 0;
    for (const entry of plan.files) {
      const content = await readBlob(repo, entry, lease.repository_read_token);
      totalSourceBytes += Buffer.byteLength(content, "utf8");
      if (totalSourceBytes > MAX_SOURCE_BYTES) throw new Error("Selected source exceeds the 96 KB context limit.");
      sourceFiles.push({ path: entry.path, sha: entry.sha, content });
    }

    const coderText = await nvidiaChat(lease.models.coder, [
      { role: "system", content: "You are the coding role in a patch-only agent. Return only valid JSON with shape {\"summary\":\"brief change summary\",\"changes\":[{\"path\":\"relative/path\",\"action\":\"update|create|delete\",\"content\":\"complete UTF-8 file content for create/update; omit for delete\"}]}. Do not output Markdown fences. Only change files included in the supplied source list; create only safe text/code files within the listed repository paths. Do not touch secrets, credentials, binary files, .github/workflows, or .github/actions. Do not claim tests were run. No shell commands or tools are available." },
      { role: "user", content: JSON.stringify({ task: lease.task, plan: plan.summary, files: sourceFiles }) },
    ], 8192);
    const coded = validateChanges(parseModelJson(coderText), candidates, sourceFiles, allPaths);
    const patch = coded.changes.map((change) => ({
      ...change,
      diff: `--- a/${change.path}\n+++ b/${change.path}\n${diffLines(change.old_content, change.new_content || "")}`,
    }));

    const reviewText = await nvidiaChat(lease.models.reviewer, [
      { role: "system", content: "You are the reviewer role. Review the requested task and proposed patch only; do not rewrite it. Return only JSON with shape {\"summary\":\"brief review\",\"findings\":[{\"severity\":\"blocker|warning|info\",\"title\":\"short title\",\"details\":\"specific concern or validation\",\"file\":\"relative path or empty\"}]}. Never claim tests or builds ran; they were not run." },
      { role: "user", content: JSON.stringify({ task: lease.task, summary: coded.summary, changes: patch.map(({ path, action, diff }) => ({ path, action, diff })) }) },
    ], 3000);
    const review = validateReviewer(parseModelJson(reviewText));

    await writeResult({
      schema: 1,
      job_id: jobId,
      status: "review-ready",
      summary: coded.summary || plan.summary || "Proposed source changes.",
      plan: plan.summary,
      review,
      changes: patch.map(({ path, action, new_content, diff }) => ({ path, action, content: new_content, diff })),
      tests: "not-run",
      execution_policy: "No repository commands, scripts, builds, or tests were executed.",
      created_at: new Date().toISOString(),
    });
    console.log(`Prepared a patch for ${patch.length} file(s). Repository tests/builds were not run.`);
  } catch (error) {
    const message = String(error?.message || "Patch generation failed.").slice(0, 1000);
    await writeResult({
      schema: 1,
      job_id: jobId,
      status: "failed",
      error: message,
      summary: "No reviewable patch was produced.",
      review: { summary: "Reviewer not run because patch generation failed.", findings: [] },
      changes: [],
      tests: "not-run",
      created_at: new Date().toISOString(),
    }).catch(() => {});
    console.error(`Patch job failed: ${message}`);
    process.exitCode = 1;
  }
}

export { appearsToContainCredential, diffLines, getCandidateFiles, nvidiaChat, safePath, validateChanges };

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  await run();
}
