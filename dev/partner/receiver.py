#!/usr/bin/env python3
"""로컬 모의 파트너: HTTPS 서명 검증 → SQLite 중복 제거 → 성공 응답."""
import argparse
import base64
import hashlib
import hmac
import json
import os
import sqlite3
import ssl
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


def server(port, certificate, private_key, keys_file, database):
    os.umask(0o077)
    with sqlite3.connect(database) as db:
        db.execute("CREATE TABLE IF NOT EXISTS events(id TEXT PRIMARY KEY, body TEXT NOT NULL, received_at INTEGER NOT NULL)")

    class Receiver(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass  # Authorization·서명·본문을 기본 접근 로그에 남기지 않습니다.

        def do_GET(self):
            self.send_response(200 if self.path == "/health" else 404)
            self.end_headers()

        def do_POST(self):
            if self.path != "/hook":
                self.reply(404)
                return
            try:
                self.connection.settimeout(5)
                length = int(self.headers.get("Content-Length", "-1"))
                if not 0 < length <= 1_048_576:
                    self.reply(413)
                    return
                raw = self.rfile.read(length)
                if len(raw) != length:
                    self.reply(400)
                    return
                body = raw.decode("utf-8")
                key_id = self.headers.get("X-Partner-Key-Id", "")
                stamp = self.headers.get("X-Partner-Timestamp", "")
                event = self.headers.get("Idempotency-Key", "")
                timestamp = int(stamp)
                if abs(time.time() - timestamp) > 300:
                    self.reply(401)
                    return
                keys = json.loads(Path(keys_file).read_text())
                secret = base64.b64decode(keys[key_id], validate=True)
                if len(secret) < 32:
                    raise ValueError("invalid key")
                signed = (key_id + "\n" + str(timestamp) + "\n" + event + "\n" + body).encode()
                expected = hmac.new(secret, signed, hashlib.sha256).hexdigest()
                if not hmac.compare_digest(expected, self.headers.get("X-Partner-Signature", "")):
                    self.reply(401)
                    return
                message = json.loads(body)
                if (not isinstance(message, dict) or message.get("eventId") != event
                        or not isinstance(message.get("result"), dict)):
                    self.reply(400)
                    return
                with sqlite3.connect(database, timeout=3) as db:
                    db.execute("BEGIN IMMEDIATE")
                    previous = db.execute("SELECT body FROM events WHERE id=?", (event,)).fetchone()
                    if previous and previous[0] != body:
                        self.reply(409)
                        return
                    if not previous:
                        db.execute("INSERT INTO events VALUES(?,?,?)", (event, body, int(time.time())))
                # DB commit 이후 응답합니다. 응답 유실 후 같은 이벤트는 다시 성공 응답합니다.
                self.reply(204)
            except (ValueError, KeyError, TypeError):
                self.reply(401)
            except (OSError, sqlite3.Error):
                self.reply(503)

        def reply(self, status):
            self.send_response(status)
            self.end_headers()

    http = ThreadingHTTPServer(("127.0.0.1", port), Receiver)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(certificate, private_key)
    http.socket = context.wrap_socket(http.socket, server_side=True)
    return http


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=18446)
    parser.add_argument("--cert", required=True)
    parser.add_argument("--key", required=True)
    parser.add_argument("--keys", required=True)
    parser.add_argument("--database", required=True)
    args = parser.parse_args()
    http = server(args.port, args.cert, args.key, args.keys, args.database)
    print("모의 파트너 HTTPS 수신기 시작: 127.0.0.1:" + str(args.port), flush=True)
    try:
        http.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        http.server_close()
