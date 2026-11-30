import { test } from "node:test";
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { mkdtemp, rm, readFile } from "node:fs/promises";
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
        SKYLENS_PROFILE: "local",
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
  let cookie = "";
  const post = (url, body) =>
    fetch(base + url, {
      method: "POST",
      headers: { "Content-Type": "application/json", Cookie: cookie },
      body: JSON.stringify(body),
    });
  async function login(role) {
    const credentials = JSON.parse(
      await readFile(path.join(runtime, "demo-accounts.json"), "utf8"),
    );
    const account = credentials.find((a) => a.role === role);
    const response = await post("/api/auth/login", account);
    assert.equal(response.status, 200);
    const header = response.headers.getSetCookie().at(-1);
    assert.match(header, /HttpOnly/);
    assert.match(header, /SameSite=Strict/);
    cookie = header.split(";")[0];
    return cookie;
  }
  try {
    await boot();
    for (const endpoint of [
      "/api/state",
      "/api/events",
      "/api/connect",
      "/media/private.jpg",
    ])
      assert.equal((await fetch(base + endpoint)).status, 401);
    assert.equal(
      (
        await post("/api/auth/login", {
          username: "mechanic",
          password: "incorrect",
          role: "field",
        })
      ).status,
      401,
    );
    await login("field");
    const fieldCookie = cookie;
    assert.equal(
      (
        await post("/api/actions", {
          type: "assign",
          taskId: "SL-2401",
          assignee: "박서연",
        })
      ).status,
      403,
    );
    assert.equal(
      (
        await post("/api/actions", {
          type: "submit",
          taskId: "SL-2402",
          note: "denied",
          requestId: "denied",
        })
      ).status,
      403,
    );
    const abort = new AbortController();
    const stream = await fetch(base + "/api/events", {
      signal: abort.signal,
      headers: { Cookie: cookie },
    });
    const reader = stream.body.getReader();
    await reader.read();
    const upload = await fetch(base + "/api/media", {
      method: "POST",
      headers: { "Content-Type": "image/jpeg", Cookie: cookie },
      body: new Uint8Array([255, 216, 255, 217]),
    });
    assert.equal(upload.status, 200);
    const { url } = await upload.json();
    assert.equal(
      (await fetch(base + url, { headers: { Cookie: cookie } })).status,
      200,
    );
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
    const second = await (
      await fetch(base + "/api/state", { headers: { Cookie: cookie } })
    ).json();
    assert.equal(second.records.length, 1);
    assert.equal(second.tasks[0].progress, 80);
    assert.equal(
      (
        await post("/api/actions", {
          type: "review",
          taskId: "SL-2401",
          recordId: second.records[0].id,
          decision: "검토 완료",
        })
      ).status,
      403,
    );
    await login("lead");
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
    assert.equal(
      (await fetch(base + "/api/state", { headers: { Cookie: fieldCookie } }))
        .status,
      401,
    );
    await login("admin");
    const restored = await (
      await fetch(base + "/api/state", { headers: { Cookie: cookie } })
    ).json();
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
    const saved = cookie;
    await post("/api/auth/logout", {});
    assert.equal(
      (await fetch(base + "/api/state", { headers: { Cookie: saved } })).status,
      401,
    );
    assert.equal(
      (
        await (
          await fetch(base + "/api/auth/me", { headers: { Cookie: saved } })
        ).json()
      ).user,
      null,
    );
  } finally {
    server?.kill();
    await rm(runtime, { recursive: true, force: true });
  }
});
