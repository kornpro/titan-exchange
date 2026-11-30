import { test } from "node:test";
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { mkdtemp, rm } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { once } from "node:events";
test("real HTTP: two clients share changes through SSE, upload and persisted reload", async () => {
  const runtime = await mkdtemp(path.join(os.tmpdir(), "skylens-test-"));
  let server;
  async function boot() {
    server = spawn(process.execPath, ["server/index.mjs"], {
      cwd: new URL("..", import.meta.url),
      env: {
        ...process.env,
        PORT: "18443",
        SKYLENS_RUNTIME: runtime,
        SKYLENS_HTTP_ONLY: "1",
        SKYLENS_HTTP_PREVIEW: "0",
      },
      stdio: ["ignore", "pipe", "pipe"],
    });
    await new Promise((resolve, reject) => {
      server.stdout.once("data", resolve);
      server.once("error", reject);
      server.once("exit", (code) => reject(Error("server exit " + code)));
    });
  }
  const base = "http://127.0.0.1:18443";
  const post = (url, body) =>
    fetch(base + url, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
  try {
    await boot();
    const abort = new AbortController();
    const stream = await fetch(base + "/api/events", { signal: abort.signal });
    const reader = stream.body.getReader();
    await reader.read();
    const upload = await fetch(base + "/api/media", {
      method: "POST",
      headers: { "Content-Type": "image/jpeg" },
      body: new Uint8Array([255, 216, 255, 217]),
    });
    assert.equal(upload.status, 200);
    const { url } = await upload.json();
    assert.equal((await fetch(base + url)).status, 200);
    const response = await post("/api/actions", {
      type: "submit",
      taskId: "SL-2401",
      note: "Integration test observation",
      requestId: "integration-1",
      media: [url],
    });
    assert.equal(response.status, 200);
    const event = new TextDecoder().decode((await reader.read()).value);
    assert.match(event, /검토 대기/);
    const second = await (await fetch(base + "/api/state")).json();
    assert.equal(second.records.length, 1);
    assert.equal(second.tasks[0].progress, 80);
    const bad = await post("/api/actions", {
      type: "review",
      taskId: "SL-2401",
      recordId: second.records[0].id,
      decision: "보완 요청",
    });
    assert.equal(bad.status, 400);
    const review = await post("/api/actions", {
      type: "review",
      taskId: "SL-2401",
      recordId: second.records[0].id,
      decision: "검토 완료",
    });
    assert.equal(review.status, 200);
    abort.abort();
    server.kill();
    await once(server, "exit");
    await boot();
    const restored = await (await fetch(base + "/api/state")).json();
    assert.equal(restored.tasks[0].status, "검토 완료");
    assert.equal(restored.revision, 2);
    const cross = await fetch(base + "/api/actions", {
      method: "POST",
      headers: {
        Origin: "http://other.example",
        "Content-Type": "application/json",
      },
      body: "{}",
    });
    assert.equal(cross.status, 403);
  } finally {
    server?.kill();
    await rm(runtime, { recursive: true, force: true });
  }
});
