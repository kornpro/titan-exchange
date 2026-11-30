import { execFileSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const dir = path.join(root, "certs");
fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
const file = (name) => path.join(dir, name);
const openssl = (args) => execFileSync("openssl", args, { stdio: "pipe" });
const addresses = [
  "127.0.0.1",
  ...Object.values(os.networkInterfaces())
    .flat()
    .filter((x) => x?.family === "IPv4" && !x.internal)
    .map((x) => x.address),
];
// CA stays local. Only the public .crt certificate is distributed to demo devices.
if (!fs.existsSync(file("ca-key.pem"))) {
  openssl(["genrsa", "-out", file("ca-key.pem"), "2048"]);
  fs.writeFileSync(
    file("ca.cnf"),
    "[req]\ndistinguished_name=dn\nx509_extensions=ca\nprompt=no\n[dn]\nCN=SkyLens Local Demo CA\n[ca]\nbasicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign,cRLSign\nsubjectKeyIdentifier=hash\n",
  );
  openssl([
    "req",
    "-x509",
    "-new",
    "-key",
    file("ca-key.pem"),
    "-sha256",
    "-days",
    "365",
    "-out",
    file("skylens-demo-ca.crt"),
    "-config",
    file("ca.cnf"),
  ]);
}
openssl(["genrsa", "-out", file("server-key.pem"), "2048"]);
openssl([
  "req",
  "-new",
  "-key",
  file("server-key.pem"),
  "-out",
  file("server.csr"),
  "-subj",
  "/CN=localhost",
]);
fs.writeFileSync(
  file("server.ext"),
  "basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\nsubjectAltName=DNS:localhost," +
    addresses.map((ip) => "IP:" + ip).join(",") +
    "\n",
);
openssl([
  "x509",
  "-req",
  "-in",
  file("server.csr"),
  "-CA",
  file("skylens-demo-ca.crt"),
  "-CAkey",
  file("ca-key.pem"),
  "-CAcreateserial",
  "-out",
  file("server.pem"),
  "-days",
  "90",
  "-sha256",
  "-extfile",
  file("server.ext"),
]);
for (const name of ["ca-key.pem", "server-key.pem"])
  fs.chmodSync(file(name), 0o600);
console.log(
  "HTTPS 인증서 준비 완료. 휴대폰에는 certs/skylens-demo-ca.crt만 전달하세요.",
);
console.log("인증서에 포함된 주소: " + addresses.join(", "));
console.log(
  "Wi-Fi 주소가 바뀌면 이 명령을 다시 실행하고 서버를 재시작하세요. CA는 재사용합니다.",
);
