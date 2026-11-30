import fs from "node:fs";
import path from "node:path";
import { createHash } from "node:crypto";
import { loadConfig, root } from "../server/config.mjs";
import { createStorage } from "../server/storage.mjs";
import { ensureLocalAccounts } from "../server/auth.mjs";
import { seed } from "../server/state.mjs";

const [profile, ...args] = process.argv.slice(2);
if (
  !["staging", "production"].includes(profile) ||
  args.some((a) => a !== "--from-local")
)
  throw Error("Usage: npm run cloud:init -- staging|production [--from-local]");
if (profile === "production" && args.length)
  throw Error("Demo data import into production is disabled");
const config = loadConfig({ ...process.env, SKYLENS_PROFILE: profile });
const storage = createStorage(config);
for (const id of ["profile", "accounts", "state"])
  if ((await storage.getDocument(id)) !== undefined)
    throw Error("Target already initialized; no data overwritten");
await storage.checkBucket();
const source = args.includes("--from-local")
  ? config.runtime
  : path.join(root, ".runtime", `${profile}-setup`);
if (!args.length) {
  fs.mkdirSync(source, { recursive: true, mode: 0o700 });
  ensureLocalAccounts(source);
}
const accounts = JSON.parse(
  fs.readFileSync(path.join(source, "accounts.json"), "utf8"),
);
const stateFile = path.join(source, "state.json");
const state =
  profile === "production"
    ? { revision: 0, tasks: [], records: [], events: [] }
    : fs.existsSync(stateFile)
      ? JSON.parse(fs.readFileSync(stateFile, "utf8"))
      : seed();
const names = [
  ...new Set(state.records.flatMap((record) => record.media || [])),
];
const types = {
  jpg: "image/jpeg",
  webm: "audio/webm",
  mp4: "audio/mp4",
  ogg: "audio/ogg",
};
const digest = (b) => createHash("sha256").update(b).digest("hex");
// Validate all referenced files before touching remote storage.
const files = names.map((url) => {
  if (!/^\/media\/[a-f0-9-]+\.(jpg|webm|mp4|ogg)$/.test(url))
    throw Error("Invalid media reference");
  const name = url.slice(7);
  return {
    name,
    body: fs.readFileSync(path.join(source, "media", name)),
    type: types[name.split(".").at(-1)],
  };
});
for (const file of files) {
  let existing;
  try {
    existing = await storage.getMedia(file.name);
  } catch (error) {
    if (error.status !== 404) throw error;
  }
  if (existing) {
    if (digest(Buffer.from(await existing.arrayBuffer())) !== digest(file.body))
      throw Error("Remote media conflict; refusing overwrite");
  } else await storage.putMedia(file.name, file.body, file.type);
}
// One PostgREST bulk insert is transactional; duplicate IDs prevent all overwrites.
await storage.initializeData(accounts, state);
console.log(
  `${profile} initialized: ${state.tasks.length} tasks, ${files.length} attachments. Password file: ${path.join(source, "demo-accounts.json")}`,
);
