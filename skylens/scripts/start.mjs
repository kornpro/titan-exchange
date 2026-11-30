const profile = process.argv[2];
if (!["local", "staging", "production"].includes(profile))
  throw Error("Invalid profile");
process.env.SKYLENS_PROFILE = profile;
await import("../server/index.mjs");
