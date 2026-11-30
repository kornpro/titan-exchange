import express from "express";
import http from "node:http";
import https from "node:https";
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import { fileURLToPath } from "node:url";
import { seed, transition } from "./state.mjs";
import { createAuth } from "./auth.mjs";
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const runtime = process.env.SKYLENS_RUNTIME || path.join(root, ".runtime");
fs.mkdirSync(path.join(runtime, "media"), { recursive: true });
const stateFile = path.join(runtime, "state.json");
let state = fs.existsSync(stateFile)
  ? JSON.parse(fs.readFileSync(stateFile, "utf8"))
  : seed();
const clients = new Map();
const auth = createAuth(runtime);
const app = express();
app.disable("x-powered-by");
app.use((req, res, next) => {
  res.setHeader("X-Content-Type-Options", "nosniff");
  res.setHeader("Referrer-Policy", "same-origin");
  if (
    req.method === "POST" &&
    req.headers.origin &&
    new URL(req.headers.origin).host !== req.headers.host
  )
    return res.status(403).json({ error: "같은 주소에서 요청하세요." });
  next();
});
app.use("/api", express.json({ limit: "1mb" }));
app.post("/api/auth/login", auth.login);
app.get("/api/auth/me", (req, res) =>
  res.json({ user: auth.session(req)?.user || null }),
);
app.post("/api/auth/logout", (req, res) => {
  const id = auth.logout(req, res);
  for (const [client, session] of clients)
    if (session.id === id) {
      client.end();
      clients.delete(client);
    }
  res.json({ ok: true });
});
app.use(["/api", "/media"], auth.requireSession);
app.get("/api/state", (_, res) => res.json(state));
app.get("/api/events", (req, res) => {
  res.setHeader("Content-Type", "text/event-stream");
  res.setHeader("Cache-Control", "no-cache");
  res.flushHeaders();
  res.write(`data: ${JSON.stringify(state)}\n\n`);
  clients.set(res, req.auth);
  const timer = setInterval(() => {
    if (!auth.active(req.auth)) {
      res.end();
      clients.delete(res);
    } else res.write(": keepalive\n\n");
  }, 15000);
  req.on("close", () => {
    clients.delete(res);
    clearInterval(timer);
  });
});
app.post("/api/actions", (req, res) => {
  try {
    const user = req.auth.user;
    const action = req.body;
    const task = state.tasks.find((t) => t.id === action.taskId);
    if (
      action.type === "submit"
        ? user.role !== "field" || task?.assignee !== user.name
        : !["lead", "admin"].includes(user.role)
    )
      return res
        .status(403)
        .json({ error: "이 작업을 처리할 권한이 없습니다." });
    const next = transition(structuredClone(state), req.body);
    for (const media of req.body.media || [])
      if (!/^\/media\/[a-f0-9-]+\.(jpg|webm|mp4|ogg)$/.test(media))
        throw Error("잘못된 첨부 파일입니다.");
    fs.writeFileSync(stateFile + ".tmp", JSON.stringify(next));
    fs.renameSync(stateFile + ".tmp", stateFile);
    state = next;
    for (const [client, session] of clients)
      if (auth.active(session))
        client.write(`data: ${JSON.stringify(state)}\n\n`);
    res.json(state);
  } catch (e) {
    res.status(400).json({ error: e.message });
  }
});
app.post(
  "/api/media",
  auth.allow("field"),
  express.raw({
    type: ["image/jpeg", "audio/webm", "audio/mp4", "audio/ogg"],
    limit: "20mb",
  }),
  (req, res) => {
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
    fs.writeFileSync(path.join(runtime, "media", name), req.body);
    res.json({ url: "/media/" + name });
  },
);
app.use("/media", express.static(path.join(runtime, "media")));
const port = Number(process.env.PORT || 8443);
const certDir = path.join(root, "certs");
const tls =
  process.env.SKYLENS_HTTP_ONLY !== "1" &&
  fs.existsSync(path.join(certDir, "server.pem"));
app.get("/api/connect", (_, res) =>
  res.json({
    secure: tls,
    urls: Object.values(os.networkInterfaces())
      .flat()
      .filter((i) => i?.family === "IPv4" && !i.internal)
      .map((i) => `${tls ? "https" : "http"}://${i.address}:${port}`),
  }),
);
app.get("/demo-ca.crt", (_, res) =>
  res.download(path.join(certDir, "skylens-demo-ca.crt")),
);
app.use(express.static(path.join(root, "dist")));
app.get("/{*path}", (_, res) =>
  res.sendFile(path.join(root, "dist/index.html")),
);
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
    `SkyLens ${tls ? "https" : "http"}://localhost:${port} — local demo only`,
  ),
);

if (tls && process.env.SKYLENS_HTTP_PREVIEW === "1")
  http
    .createServer(app)
    .listen(8085, "127.0.0.1", () =>
      console.log("Desktop preview http://localhost:8085"),
    );
