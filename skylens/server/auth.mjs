import fs from "node:fs";
import path from "node:path";
import { randomBytes, scryptSync, timingSafeEqual } from "node:crypto";

export function ensureLocalAccounts(runtime) {
  const accountFile = path.join(runtime, "accounts.json");
  if (!fs.existsSync(accountFile)) {
    const credentials = [
      ["mechanic", "김지훈", "field"],
      ["supervisor", "박민수", "lead"],
      ["admin", "운영 관리자", "admin"],
    ].map(([username, name, role]) => ({
      username,
      name,
      role,
      password: randomBytes(9).toString("base64url"),
    }));
    const accounts = credentials.map(({ password, ...user }) => {
      const salt = randomBytes(16).toString("hex");
      return {
        ...user,
        salt,
        hash: scryptSync(password, salt, 64).toString("hex"),
      };
    });
    fs.writeFileSync(accountFile, JSON.stringify(accounts, null, 2), {
      mode: 0o600,
    });
    fs.writeFileSync(
      path.join(runtime, "demo-accounts.json"),
      JSON.stringify(credentials, null, 2),
      { mode: 0o600 },
    );
  }
}

export function createAuth(storage, { cloud = false } = {}) {
  const failures = new Map();
  const cookieName = (req) =>
    cloud || req.secure ? "skylens_tls_session" : "skylens_session";
  function token(req) {
    return (req.headers.cookie || "")
      .split(";")
      .map((x) => x.trim())
      .find((x) => x.startsWith(cookieName(req) + "="))
      ?.split("=")[1];
  }
  async function session(req) {
    const id = token(req);
    const stored = await storage.getSession(id);
    const value = stored ? { ...stored, id } : null;
    return value && value.expires > Date.now() ? value : null;
  }
  function setCookie(req, res, value, maxAge) {
    res.cookie(cookieName(req), value, {
      httpOnly: true,
      sameSite: "strict",
      secure: cloud || req.secure,
      path: "/",
      maxAge,
    });
  }
  async function logout(req, res) {
    const id = token(req);
    await storage.deleteSession(id);
    setCookie(req, res, "", 0);
    return id;
  }
  async function login(req, res) {
    const { username, password, role } = req.body || {};
    if (
      typeof username !== "string" ||
      typeof password !== "string" ||
      password.length > 200 ||
      username.length > 100
    )
      return res.status(400).json({ error: "아이디와 비밀번호를 입력하세요." });
    const key = req.ip;
    const attempt = failures.get(key);
    if (attempt && attempt.until > Date.now() && attempt.count >= 10)
      return res
        .status(429)
        .json({ error: "로그인 시도가 많습니다. 15분 후 다시 시도하세요." });
    const accounts = await storage.getAccounts();
    const account = accounts.find((a) => a.username === username);
    const hash = scryptSync(
      password,
      account?.salt || "skylens-unknown-user",
      64,
    );
    if (
      !account ||
      !timingSafeEqual(hash, Buffer.from(account.hash, "hex")) ||
      account.role !== role
    ) {
      const entry =
        attempt && attempt.until > Date.now()
          ? attempt
          : { count: 0, until: Date.now() + 900000 };
      entry.count++;
      failures.set(key, entry);
      return res
        .status(401)
        .json({ error: "계정 정보 또는 선택한 로그인 구분을 확인하세요." });
    }
    failures.delete(key);
    await logout(req, res);
    const id = randomBytes(32).toString("hex");
    const user = {
      username: account.username,
      name: account.name,
      role: account.role,
    };
    await storage.saveSession(id, { user, expires: Date.now() + 8 * 3600000 });
    setCookie(req, res, id, 8 * 3600000);
    res.json({ user });
  }
  async function requireSession(req, res, next) {
    const value = await session(req);
    if (!value) return res.status(401).json({ error: "로그인이 필요합니다." });
    req.auth = value;
    next();
  }
  function allow(...roles) {
    return (req, res, next) =>
      roles.includes(req.auth.user.role)
        ? next()
        : res
            .status(403)
            .json({ error: "이 계정에는 해당 기능의 권한이 없습니다." });
  }
  const active = async (value) => {
    const stored = await storage.getSession(value.id);
    return !!stored && stored.expires > Date.now();
  };
  return { session, login, logout, requireSession, allow, active };
}
