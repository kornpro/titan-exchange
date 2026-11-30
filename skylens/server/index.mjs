import express from "express";
import http from "node:http";
import https from "node:https";
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import { transition } from "./state.mjs";
import { createAuth, ensureLocalAccounts } from "./auth.mjs";
import { root, loadConfig } from "./config.mjs";
import { createStorage } from "./storage.mjs";
const config = loadConfig();
const storage = createStorage(config);
if (!config.cloud) ensureLocalAccounts(config.runtime);
await storage.initialize();
let state = await storage.getState();
const clients = new Map();
const auth = createAuth(storage, config);
async function broadcast(snapshot = state) {
  for (const [client, session] of clients) {
    try {
      if (await auth.active(session))
        client.write(`data: ${JSON.stringify(snapshot)}\n\n`);
      else {
        client.end();
        clients.delete(client);
      }
    } catch {
      client.end();
      clients.delete(client);
    }
  }
}
const app = express();
app.disable("x-powered-by");
if (config.cloud) app.set("trust proxy", 1);
app.use((req, res, next) => {
  res.setHeader("X-Content-Type-Options", "nosniff");
  res.setHeader("Referrer-Policy", "same-origin");
  if (
    req.method === "POST" &&
    req.headers.origin &&
    req.headers.origin !==
      (config.cloud
        ? config.publicUrl
        : `${req.protocol}://${req.headers.host}`)
  )
    return res.status(403).json({ error: "같은 주소에서 요청하세요." });
  next();
});
app.use("/api", express.json({ limit: "1mb" }));
app.post("/api/auth/login", auth.login);
app.get("/api/auth/me", async (req, res) =>
  res.json({ user: (await auth.session(req))?.user || null }),
);
app.post("/api/auth/logout", async (req, res) => {
  const id = await auth.logout(req, res);
  for (const [client, session] of clients)
    if (session.id === id) {
      client.end();
      clients.delete(client);
    }
  res.json({ ok: true });
});
app.use(["/api", "/media"], auth.requireSession);
app.get("/api/state", async (_, res) => res.json(await storage.getState()));
app.get("/api/events", async (req, res) => {
  state = await storage.getState();
  res.setHeader("Content-Type", "text/event-stream");
  res.setHeader("Cache-Control", "no-cache");
  res.flushHeaders();
  res.write(`data: ${JSON.stringify(state)}\n\n`);
  clients.set(res, req.auth);
  const timer = setInterval(async () => {
    try {
      if (!(await auth.active(req.auth))) {
        res.end();
        clients.delete(res);
      } else res.write(": keepalive\n\n");
    } catch {
      res.end();
      clients.delete(res);
    }
  }, 15000);
  req.on("close", () => {
    clients.delete(res);
    clearInterval(timer);
  });
});
app.post("/api/actions", async (req, res) => {
  try {
    const current = await storage.getState();
    const user = req.auth.user;
    const action = req.body;
    const task = current.tasks.find((t) => t.id === action.taskId);
    if (
      action.type === "submit"
        ? user.role !== "field" || task?.assignee !== user.name
        : !["lead", "admin"].includes(user.role)
    )
      return res
        .status(403)
        .json({ error: "이 작업을 처리할 권한이 없습니다." });
    const next = transition(structuredClone(current), req.body);
    for (const media of req.body.media || [])
      if (!/^\/media\/[a-f0-9-]+\.(jpg|webm|mp4|ogg)$/.test(media))
        throw Error("잘못된 첨부 파일입니다.");
    await storage.saveState(next, current.revision);
    state = next;
    await broadcast(next);
    res.json(next);
  } catch (e) {
    res
      .status(e.status || 400)
      .json({
        error:
          e.status === 503
            ? "저장소에 연결할 수 없습니다. 잠시 후 다시 시도하세요."
            : e.message,
      });
  }
});
app.post(
  "/api/media",
  auth.allow("field"),
  express.raw({
    type: ["image/jpeg", "audio/webm", "audio/mp4", "audio/ogg"],
    limit: "20mb",
  }),
  async (req, res) => {
    const ext = {
      "image/jpeg": "jpg",
      "audio/webm": "webm",
      "audio/mp4": "mp4",
      "audio/ogg": "ogg",
    }[req.headers["content-type"]?.split(";")[0]];
    if (!ext || !Buffer.isBuffer(req.body))
      return res.status(400).json({ error: "지원하지 않는 파일입니다." });
    if (!req.body.length)
      return res.status(400).json({ error: "빈 파일입니다." });
    const name = crypto.randomUUID() + "." + ext;
    await storage.putMedia(name, req.body, req.headers["content-type"]);
    res.json({ url: "/media/" + name });
  },
);
if (config.cloud)
  app.get("/media/:name", async (req, res) => {
    if (!/^[a-f0-9-]+\.(jpg|webm|mp4|ogg)$/.test(req.params.name))
      return res.sendStatus(404);
    const response = await storage.getMedia(req.params.name);
    res.setHeader(
      "Content-Type",
      response.headers.get("content-type") || "application/octet-stream",
    );
    res.setHeader("Cache-Control", "private, no-store");
    res.send(Buffer.from(await response.arrayBuffer()));
  });
else app.use("/media", express.static(path.join(config.runtime, "media")));
const port = config.port;
const certDir = path.join(root, "certs");
const tls = !config.httpOnly && fs.existsSync(path.join(certDir, "server.pem"));
app.get("/api/connect", (_, res) =>
  res.json({
    secure: config.cloud || tls,
    cloud: config.cloud,
    urls: config.cloud
      ? [config.publicUrl]
      : Object.values(os.networkInterfaces())
          .flat()
          .filter((i) => i?.family === "IPv4" && !i.internal)
          .map((i) => `${tls ? "https" : "http"}://${i.address}:${port}`),
  }),
);
if (!config.cloud)
  app.get("/demo-ca.crt", (_, res) =>
    res.download(path.join(certDir, "skylens-demo-ca.crt")),
  );
app.get("/healthz", async (_, res) => {
  await storage.getState();
  res.json({ status: "ok", profile: config.profile });
});
// Polling propagates updates from another instance without keeping DB realtime credentials in browsers.
let refreshing = false;
if (config.cloud)
  setInterval(async () => {
    if (refreshing || !clients.size) return;
    refreshing = true;
    try {
      const latest = await storage.getState();
      if (latest.revision !== state.revision) {
        state = latest;
        await broadcast();
      }
    } catch {
      console.warn("Shared state refresh failed");
    } finally {
      refreshing = false;
    }
  }, 3000).unref();
setInterval(
  () =>
    storage.cleanSessions().catch(() => console.warn("Session cleanup failed")),
  3600000,
).unref();
app.use(express.static(path.join(root, "dist")));
app.get("/{*path}", (_, res) =>
  res.sendFile(path.join(root, "dist/index.html")),
);
app.use((error, req, res, next) => {
  if (res.headersSent) return next(error);
  res
    .status(error.status || 503)
    .json({ error: "요청을 처리하지 못했습니다. 잠시 후 다시 시도하세요." });
});
const server = tls
  ? https.createServer(
      {
        key: fs.readFileSync(path.join(certDir, "server-key.pem")),
        cert: fs.readFileSync(path.join(certDir, "server.pem")),
      },
      app,
    )
  : http.createServer(app);
server.listen(port, "0.0.0.0", () =>
  console.log(
    `SkyLens ${tls ? "https" : "http"}://localhost:${port} — ${config.profile}`,
  ),
);

if (tls && config.preview)
  http
    .createServer(app)
    .listen(8085, "127.0.0.1", () =>
      console.log("Desktop preview http://localhost:8085"),
    );
