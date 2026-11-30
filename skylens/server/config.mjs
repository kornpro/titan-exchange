import fs from "node:fs";
import path from "node:path";
import { parseEnv } from "node:util";
import { fileURLToPath } from "node:url";
export const root = path.resolve(
  path.dirname(fileURLToPath(import.meta.url)),
  "..",
);

export function loadConfig(environment = process.env) {
  const profile = environment.SKYLENS_PROFILE || "local";
  if (!["local", "staging", "production"].includes(profile))
    throw Error("SKYLENS_PROFILE must be local, staging or production");
  const file = path.join(root, `.env.${profile}`);
  const env = {
    ...(fs.existsSync(file) ? parseEnv(fs.readFileSync(file, "utf8")) : {}),
    ...environment,
  };
  const cloud = profile !== "local";
  for (const key of cloud
    ? ["SUPABASE_URL", "SUPABASE_SECRET_KEY", "SKYLENS_PUBLIC_URL"]
    : [])
    if (!env[key])
      throw Error(`${profile}: ${key} is required (no local fallback)`);
  const origin = cloud ? new URL(env.SKYLENS_PUBLIC_URL) : null;
  const supabase = cloud ? new URL(env.SUPABASE_URL) : null;
  if (
    cloud &&
    (origin.protocol !== "https:" ||
      supabase.protocol !== "https:" ||
      origin.username ||
      origin.password ||
      origin.pathname !== "/" ||
      origin.search ||
      origin.hash)
  )
    throw Error(
      "Cloud profiles require HTTPS URLs and a public origin without path/credentials",
    );
  const port = Number(env.PORT || (cloud ? 10000 : 8443));
  if (!Number.isInteger(port) || port < 1 || port > 65535)
    throw Error("Invalid PORT");
  return {
    profile,
    cloud,
    port,
    publicUrl: origin?.origin,
    supabaseUrl: supabase?.origin,
    secretKey: env.SUPABASE_SECRET_KEY,
    bucket: `skylens-${profile}-media`,
    runtime: env.SKYLENS_RUNTIME || path.join(root, ".runtime"),
    httpOnly: cloud || env.SKYLENS_HTTP_ONLY === "1",
    preview: !cloud && env.SKYLENS_HTTP_PREVIEW === "1",
  };
}
