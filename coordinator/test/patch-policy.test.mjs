"use strict";

import test from "node:test";
import assert from "node:assert/strict";
const {
  appearsToContainCredential,
  diffLines,
  getCandidateFiles,
  nvidiaChat,
  safePath,
  validateChanges,
} = await import("../../runner-template/coordinator/runner/patch-runner.mjs");

test("patch path policy excludes traversal, workflow, environment, and credential paths", () => {
  assert.equal(safePath("app/src/Main.java"), true);
  assert.equal(safePath("../secret.txt"), false);
  assert.equal(safePath(".github/workflows/deploy.yml"), false);
  assert.equal(safePath("config/.env.local"), false);
  assert.equal(safePath("src/ApiTokenManager.java"), false);
});

test("credential scanner blocks common private key and token patterns", () => {
  assert.equal(appearsToContainCredential("-----BEGIN PRIVATE KEY-----"), true);
  assert.equal(appearsToContainCredential("ghp_abcdefghijklmnopqrstuvwxyz1234567890"), true);
  assert.equal(appearsToContainCredential("password = 'correct-horse-battery-staple'"), true);
  assert.equal(appearsToContainCredential("public class Greeting { String message = \"hello\"; }"), false);
});

test("change validation accepts only selected files and safe new text files", () => {
  const available = [{ path: "src/Main.java" }];
  const selected = [{ path: "src/Main.java", content: "class Main {\\n  void oldMethod() {}\\n}\\n" }];
  const allPaths = new Set(["src/Main.java"]);
  const result = validateChanges({
    summary: "Update method",
    changes: [{ path: "src/Main.java", action: "update", content: "class Main {\\n  void newMethod() {}\\n}\\n" }],
  }, available, selected, allPaths);
  assert.equal(result.changes[0].action, "update");
  assert.throws(() => validateChanges({
    changes: [{ path: "README.md", action: "update", content: "changed" }],
  }, available, selected, allPaths), /outside the safe repository file list/);
  assert.throws(() => validateChanges({
    changes: [{ path: "new/evil.bin", action: "create", content: "x" }],
  }, available, selected, allPaths), /outside the safe repository file list/);
});

test("delete diffs include original source lines", () => {
  const oldContent = "before\nremove me\nafter\n";
  const result = validateChanges({
    changes: [{ path: "src/Main.java", action: "delete" }],
  }, [{ path: "src/Main.java" }], [{ path: "src/Main.java", content: oldContent }], new Set(["src/Main.java"]));
  assert.equal(result.changes[0].old_content, oldContent);
  assert.match(diffLines(oldContent, ""), /-remove me/);
});

test("repository tree inspection stops above the 300-file per-job ceiling", async () => {
  const previousFetch = global.fetch;
  let calls = 0;
  global.fetch = async (url) => {
    calls++;
    if (String(url).includes("/git/commits/")) {
      return new Response(JSON.stringify({ tree: { sha: "tree-sha" } }), { status: 200 });
    }
    const files = Array.from({ length: 300 }, (_, index) => ({
      path: `src/File${index}.java`, type: "blob", mode: "100644", size: 100, sha: "blob-sha",
    }));
    files.push({ path: "assets/image.png", type: "blob", mode: "100644", size: 20000, sha: "image-sha" });
    return new Response(JSON.stringify({ truncated: false, tree: files }), { status: 200 });
  };
  try {
    await assert.rejects(() => getCandidateFiles("octo/repo", "base-sha", "read-token"), /more than 300 tracked files/);
    assert.equal(calls, 2);
  } finally {
    global.fetch = previousFetch;
  }
});

test("model requests stop at the combined 512 KB prompt-input cap without retry", async () => {
  const previousKey = process.env.NVIDIA_API_KEY;
  const previousFetch = global.fetch;
  let calls = 0;
  process.env.NVIDIA_API_KEY = "test-api-key";
  global.fetch = async () => {
    calls++;
    return new Response(JSON.stringify({ choices: [{ message: { content: "ok" } }] }), { status: 200 });
  };
  try {
    const first = await nvidiaChat("test/model", [
      { role: "user", content: "a".repeat(450 * 1024) },
    ], 1);
    assert.equal(first, "ok");
    await assert.rejects(() => nvidiaChat("test/model", [
      { role: "user", content: "b".repeat(64 * 1024) },
    ], 1), /512 KB cap/);
    assert.equal(calls, 1);
  } finally {
    global.fetch = previousFetch;
    if (previousKey === undefined) delete process.env.NVIDIA_API_KEY;
    else process.env.NVIDIA_API_KEY = previousKey;
  }
});
