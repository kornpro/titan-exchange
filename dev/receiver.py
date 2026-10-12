"""로컬 HTTPS 알림 수신기. SQLite에 중복 방지 키와 수신 이력을 보존합니다."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hmac
import json
from pathlib import Path
import sqlite3
import ssl

RUNTIME = Path(__file__).resolve().parent / "runtime"
TOKEN = json.loads((RUNTIME / "access.json").read_text())["receiver"]
DATABASE = RUNTIME / "receiver.sqlite"


def connect():
    return sqlite3.connect(DATABASE, timeout=5)


with connect() as db:
    db.executescript("""
        CREATE TABLE IF NOT EXISTS settings (id INTEGER PRIMARY KEY, mode TEXT NOT NULL);
        INSERT OR IGNORE INTO settings VALUES (1, 'accept');
        CREATE TABLE IF NOT EXISTS deliveries (
            delivery_key TEXT PRIMARY KEY, body TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS attempts (
            id INTEGER PRIMARY KEY, delivery_key TEXT, root_uuid TEXT, uuid TEXT,
            result INTEGER NOT NULL, received_at TEXT DEFAULT CURRENT_TIMESTAMP);
    """)


class Receiver(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass  # HTTP 요청 본문, 인증 토큰은 기록하지 않습니다.

    def reply(self, status, value):
        data = json.dumps(value).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def authenticated(self):
        return hmac.compare_digest(self.headers.get("Authorization", ""), "Bearer " + TOKEN)

    def do_GET(self):
        if self.path == "/health":
            self.reply(200, {"status": "UP"})
        elif self.path == "/state" and self.authenticated():
            with connect() as db:
                rows = db.execute("SELECT delivery_key,root_uuid,uuid,result FROM attempts ORDER BY id").fetchall()
                count = db.execute("SELECT count(*) FROM deliveries").fetchone()[0]
                mode = db.execute("SELECT mode FROM settings WHERE id=1").fetchone()[0]
            self.reply(200, {"mode": mode, "processed": count, "attempts": rows})
        else:
            self.reply(403, {"code": "FORBIDDEN"})

    def do_POST(self):
        if not self.authenticated():
            self.reply(403, {"code": "FORBIDDEN"})
            return
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= 65536:
                raise ValueError()
            body = self.rfile.read(size).decode()
            value = json.loads(body)
        except (ValueError, UnicodeError):
            self.reply(400, {"code": "INVALID_BODY"})
            return
        if self.path == "/mode":
            mode = value.get("mode") if isinstance(value, dict) else None
            if mode not in ("accept", "reject"):
                self.reply(400, {"code": "INVALID_MODE"})
                return
            with connect() as db:
                db.execute("UPDATE settings SET mode=? WHERE id=1", (mode,))
            self.reply(200, {"mode": mode})
            return
        if self.path != "/notifications":
            self.reply(404, {"code": "NOT_FOUND"})
            return
        key = self.headers.get("Idempotency-Key")
        if not key or len(key) > 128:
            self.reply(400, {"code": "MISSING_KEY"})
            return
        # 잠금 → 기존 키 확인 → 처리 결과 저장 → 커밋 → HTTP 응답 순서입니다.
        with connect() as db:
            db.execute("BEGIN IMMEDIATE")
            previous = db.execute("SELECT body FROM deliveries WHERE delivery_key=?", (key,)).fetchone()
            mode = db.execute("SELECT mode FROM settings WHERE id=1").fetchone()[0]
            if previous:
                status = 200 if json.loads(previous[0]) == value else 409
            elif mode == "reject":
                status = 400  # 자동 재시도 종료 후 관리자 재예약을 실습합니다.
            else:
                db.execute("INSERT INTO deliveries VALUES (?,?)", (key, body))
                status = 200
            db.execute("INSERT INTO attempts(delivery_key,root_uuid,uuid,result) VALUES (?,?,?,?)",
                       (key, self.headers.get("X-Root-UUID"), self.headers.get("X-Header-Token"), status))
        self.reply(status, {"accepted": status == 200})


if __name__ == "__main__":
    server = ThreadingHTTPServer(("127.0.0.1", 18445), Receiver)
    server.daemon_threads = True
    server.timeout = 5
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(RUNTIME / "certs/localhost.crt", RUNTIME / "certs/localhost.key")
    server.socket = context.wrap_socket(server.socket, server_side=True)
    print("개발 알림 수신기: https://localhost:18445", flush=True)
    server.serve_forever()
