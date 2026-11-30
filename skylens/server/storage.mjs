import fs from "node:fs";
import path from "node:path";
import { createHash } from "node:crypto";
import { seed } from "./state.mjs";
const digest = (id) => createHash("sha256").update(id).digest("hex");

// Only this server uses the privileged key; browser requests remain authenticated by SkyLens.
export function createStorage(config, request = fetch) {
  if (!config.cloud) return createLocalStorage(config.runtime);
  async function call(route, options = {}) {
    const headers = { apikey: config.secretKey, ...options.headers };
    if (!config.secretKey.startsWith("sb_secret_"))
      headers.Authorization = `Bearer ${config.secretKey}`;
    const response = await request(config.supabaseUrl + route, {
      ...options,
      headers,
      signal: AbortSignal.timeout(15000),
    });
    if (!response.ok) {
      const error = Error(`Supabase request failed (${response.status})`);
      const detail = await response.json().catch(() => ({}));
      error.status =
        response.status === 404 ||
        detail.code === "NoSuchKey" ||
        String(detail.statusCode) === "404"
          ? 404
          : 503;
      throw error;
    }
    return response;
  }
  const table = "/rest/v1/skylens_documents";
  const selector = (id) => `${table}?id=eq.${encodeURIComponent(id)}`;
  async function get(id) {
    const rows = await (await call(selector(id) + "&select=payload")).json();
    return rows[0]?.payload;
  }
  async function insert(id, payload, version = 0) {
    await call(table, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ id, payload, version }),
    });
  }
  return {
    async initialize() {
      await this.checkBucket();
      if ((await get("profile")) !== config.profile)
        throw Error(
          "Supabase profile mismatch: initialize a separate project for this profile",
        );
      if (!(await get("state")) || !(await get("accounts")))
        throw Error(
          "Supabase data missing: run the initialization script first",
        );
    },
    getState: () => get("state"),
    async saveState(next, previousRevision) {
      const response = await call(
        selector("state") + `&version=eq.${previousRevision}`,
        {
          method: "PATCH",
          headers: {
            "Content-Type": "application/json",
            Prefer: "return=representation",
          },
          body: JSON.stringify({ payload: next, version: next.revision }),
        },
      );
      if (!(await response.json()).length) {
        const error = Error(
          "다른 사용자가 먼저 변경했습니다. 새로고침 후 다시 시도하세요.",
        );
        error.status = 409;
        throw error;
      }
    },
    getAccounts: () => get("accounts"),
    getSession: (id) => (id ? get("session-" + digest(id)) : null),
    saveSession: (id, session) => insert("session-" + digest(id), session),
    deleteSession: (id) =>
      id
        ? call(selector("session-" + digest(id)), { method: "DELETE" })
        : undefined,
    async putMedia(name, body, contentType) {
      await call(`/storage/v1/object/${config.bucket}/${name}`, {
        method: "POST",
        headers: { "Content-Type": contentType },
        body,
      });
    },
    async getMedia(name) {
      return call(`/storage/v1/object/authenticated/${config.bucket}/${name}`);
    },
    // Provisioning is explicit; the running server never seeds or overwrites cloud data.
    getDocument: get,
    async initializeData(accounts, state) {
      await call(table, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify([
          { id: "profile", payload: config.profile, version: 0 },
          { id: "accounts", payload: accounts, version: 0 },
          { id: "state", payload: state, version: state.revision },
        ]),
      });
    },
    async checkBucket() {
      const bucket = await (
        await call(`/storage/v1/bucket/${config.bucket}`)
      ).json();
      if (bucket.public !== false)
        throw Error("SkyLens media bucket must be private");
    },
    async cleanSessions() {
      await call(
        `${table}?id=like.session-*&payload->>expires=lt.${Date.now()}`,
        { method: "DELETE" },
      );
    },
  };
}
function createLocalStorage(runtime) {
  fs.mkdirSync(path.join(runtime, "media"), { recursive: true });
  const stateFile = path.join(runtime, "state.json");
  const sessions = new Map();
  return {
    async initialize() {},
    async getState() {
      return fs.existsSync(stateFile)
        ? JSON.parse(fs.readFileSync(stateFile, "utf8"))
        : seed();
    },
    async saveState(next, revision) {
      const current = fs.existsSync(stateFile)
        ? JSON.parse(fs.readFileSync(stateFile, "utf8"))
        : seed();
      if (current.revision !== revision) {
        const error = Error("자료가 변경되었습니다. 다시 시도하세요.");
        error.status = 409;
        throw error;
      }
      fs.writeFileSync(stateFile + ".tmp", JSON.stringify(next));
      fs.renameSync(stateFile + ".tmp", stateFile);
    },
    async getAccounts() {
      return JSON.parse(
        fs.readFileSync(path.join(runtime, "accounts.json"), "utf8"),
      );
    },
    async getSession(id) {
      return sessions.get(id);
    },
    async saveSession(id, session) {
      sessions.set(id, session);
    },
    async deleteSession(id) {
      sessions.delete(id);
    },
    async cleanSessions() {
      for (const [id, s] of sessions)
        if (s.expires <= Date.now()) sessions.delete(id);
    },
    async putMedia(name, body) {
      fs.writeFileSync(path.join(runtime, "media", name), body);
    },
  };
}
