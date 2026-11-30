import { test } from "node:test";
import assert from "node:assert/strict";
import { scryptSync } from "node:crypto";
import { loadConfig } from "../server/config.mjs";
import { createStorage } from "../server/storage.mjs";
import { createAuth } from "../server/auth.mjs";
import { seed } from "../server/state.mjs";

const env = {
  SKYLENS_PROFILE: "staging",
  SUPABASE_URL: "https://example.supabase.co",
  SUPABASE_SECRET_KEY: "sb_secret_test",
  SKYLENS_PUBLIC_URL: "https://skylens.example",
};
function fakeSupabase() {
  const rows = new Map(),
    media = new Map();
  const json = (value, status = 200) =>
    new Response(JSON.stringify(value), { status });
  async function request(input, options = {}) {
    const url = new URL(input),
      method = options.method || "GET";
    assert.equal(options.headers.apikey, env.SUPABASE_SECRET_KEY);
    assert.equal(
      options.headers.Authorization,
      undefined,
      "secret API key must not be used as a JWT",
    );
    if (url.pathname.startsWith("/storage/v1/bucket/"))
      return json({ public: false });
    if (url.pathname.startsWith("/storage/v1/object/")) {
      if (method === "POST") {
        media.set(
          url.pathname.replace("/object/", "/object/authenticated/"),
          options.body,
        );
        return json({});
      }
      return media.has(url.pathname)
        ? new Response(media.get(url.pathname), {
            headers: { "content-type": "image/jpeg" },
          })
        : json({}, 404);
    }
    assert.equal(url.pathname, "/rest/v1/skylens_documents");
    const id = url.searchParams.get("id")?.slice(3);
    if (method === "POST") {
      const body = JSON.parse(options.body),
        batch = Array.isArray(body) ? body : [body];
      if (batch.some((row) => rows.has(row.id))) return json({}, 409);
      for (const row of batch) rows.set(row.id, row);
      return new Response(null, { status: 201 });
    }
    if (method === "PATCH") {
      const row = rows.get(id),
        expected = Number(url.searchParams.get("version").slice(3));
      if (!row || row.version !== expected) return json([]);
      Object.assign(row, JSON.parse(options.body));
      return json([row]);
    }
    if (method === "DELETE") {
      rows.delete(id);
      return new Response(null, { status: 204 });
    }
    return json(rows.has(id) ? [rows.get(id)] : []);
  }
  return { request, rows, media };
}

test("profiles fail closed, require HTTPS and preserve local default", () => {
  assert.equal(loadConfig({}).profile, "local");
  assert.equal(loadConfig(env).cloud, true);
  assert.throws(
    () => loadConfig({ SKYLENS_PROFILE: "stage" }),
    /SKYLENS_PROFILE/,
  );
  assert.throws(() => loadConfig({ SKYLENS_PROFILE: "staging" }), /required/);
  assert.throws(
    () => loadConfig({ ...env, SKYLENS_PUBLIC_URL: "http://example.com" }),
    /HTTPS/,
  );
  assert.throws(() => loadConfig({ ...env, PORT: "NaN" }), /PORT/);
});

test("cloud state is durable across adapters, rejects stale writes and wrong profile", async () => {
  const fake = fakeSupabase(),
    config = loadConfig(env);
  const store = createStorage(config, fake.request);
  await assert.rejects(store.initialize(), /profile mismatch/);
  await store.initializeData([], seed());
  await store.initialize();
  const first = await store.getState(),
    second = await store.getState();
  first.revision++;
  await store.saveState(first, 0);
  second.revision++;
  await assert.rejects(store.saveState(second, 0), { status: 409 });
  const restarted = createStorage(config, fake.request);
  assert.equal((await restarted.getState()).revision, 1);
  await assert.rejects(
    createStorage(
      { ...config, profile: "production" },
      fake.request,
    ).initialize(),
    /profile mismatch/,
  );
  await assert.rejects(store.initializeData([], seed()));
  assert.equal(
    (await store.getState()).revision,
    1,
    "initialization cannot erase existing state",
  );
  await store.putMedia("abc.jpg", Buffer.from([255, 216]), "image/jpeg");
  assert.deepEqual(
    Buffer.from(await (await restarted.getMedia("abc.jpg")).arrayBuffer()),
    Buffer.from([255, 216]),
  );
});

test("cloud auth keeps hashed session tokens, survives restart, uses Secure cookies and revokes logout", async () => {
  const fake = fakeSupabase(),
    config = loadConfig(env),
    storage = createStorage(config, fake.request);
  const password = "test-password",
    salt = "test-salt";
  const account = {
    username: "mechanic",
    name: "김지훈",
    role: "field",
    salt,
    hash: scryptSync(password, salt, 64).toString("hex"),
  };
  await storage.initializeData([account], seed());
  let cookie,
    cookieOptions,
    status = 200,
    result;
  const response = {
    cookie(name, value, options) {
      cookie = `${name}=${value}`;
      cookieOptions = options;
    },
    json(value) {
      result = value;
    },
    status(value) {
      status = value;
      return this;
    },
  };
  const req = {
    body: { username: "mechanic", password, role: "lead" },
    headers: {},
    ip: "test",
    secure: false,
  };
  let auth = createAuth(storage, config);
  await auth.login(req, response);
  assert.equal(status, 401);
  req.body.role = "field";
  await auth.login(req, response);
  assert.equal(result.user.role, "field");
  assert.equal(cookieOptions.secure, true, "TLS terminates at cloud proxy");
  assert.equal(cookieOptions.httpOnly, true);
  req.headers.cookie = cookie;
  const token = cookie.split("=")[1];
  assert.ok(
    !JSON.stringify([...fake.rows]).includes(token),
    "raw session token must not be stored",
  );
  auth = createAuth(createStorage(config, fake.request), config);
  const session = await auth.session(req);
  assert.equal(session.user.username, "mechanic");
  assert.equal(await auth.active(session), true);
  await auth.logout(req, response);
  assert.equal(await auth.session(req), null);
  assert.equal(await auth.active(session), false);
});

test("Supabase outage never falls back to local persistence", async () => {
  const store = createStorage(
    loadConfig(env),
    async () => new Response("unavailable", { status: 500 }),
  );
  await assert.rejects(store.getState(), { status: 503 });
  await assert.rejects(store.saveState(seed(), 0), { status: 503 });
});
