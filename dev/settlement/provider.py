#!/usr/bin/env python3
"""실제 돈을 보내지 않는 HTTPS 모의 금융기관. 정산 번호와 누적 지급액을 SQLite에 보관합니다."""
import argparse
import base64
import hashlib
import hmac
import json
import os
import sqlite3
import ssl
import time
import uuid
from datetime import datetime, timezone
from decimal import Decimal, ROUND_DOWN
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


def signature(secret, key_id, stamp, event, body):
    text = f"{key_id}\n{stamp}\n{event}\n{body}"
    return hmac.new(secret, text.encode(), hashlib.sha256).hexdigest()


def serve(port, cert, key, key_id, secret_file, database, mode_file):
    os.umask(0o077)
    secret = base64.b64decode(Path(secret_file).read_text().strip(), validate=True)
    if len(secret) < 32:
        raise ValueError("32바이트 이상 서명 키가 필요합니다.")
    with sqlite3.connect(database) as db:
        db.execute("CREATE TABLE IF NOT EXISTS payouts(id TEXT PRIMARY KEY, request TEXT NOT NULL, result TEXT NOT NULL)")

    class Provider(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_GET(self):
            self.handle_request("GET")

        def do_POST(self):
            self.handle_request("POST")

        def handle_request(self, method):
            self.connection.settimeout(5)
            event = self.path.removeprefix("/settlements/")
            try:
                if self.path != "/settlements/" + str(uuid.UUID(event)):
                    raise ValueError("path")
                length = int(self.headers.get("Content-Length", "0"))
                if not 0 <= length <= 65536:
                    raise ValueError("length")
                body = self.rfile.read(length).decode()
                if method == "GET" and body:
                    raise ValueError("GET body")
                stamp = int(self.headers.get("X-Partner-Timestamp", "0"))
                expected = signature(secret, key_id, stamp, event, method + "\n" + self.path + "\n" + body)
                if (abs(time.time() - stamp) > 300 or self.headers.get("X-Partner-Key-Id") != key_id
                        or self.headers.get("Idempotency-Key") != event
                        or not hmac.compare_digest(expected, self.headers.get("X-Partner-Signature", ""))):
                    self.send_response(401)
                    self.end_headers()
                    return
                mode = Path(mode_file).read_text().strip() if mode_file else "CONFIRMED"
                with sqlite3.connect(database, timeout=3) as db:
                    db.execute("BEGIN IMMEDIATE")
                    previous = db.execute("SELECT request,result FROM payouts WHERE id=?", (event,)).fetchone()
                    if method == "POST":
                        request = json.loads(body)
                        required = {"settlementId", "partnerId", "asset", "beneficiary", "amount", "fee"}
                        if set(request) != required or request["settlementId"] != event:
                            raise ValueError("contract")
                        amount, fee = Decimal(request["amount"]), Decimal(request["fee"])
                        if not amount.is_finite() or not fee.is_finite() or amount <= 0 or fee < 0:
                            raise ValueError("amount")
                        canonical = json.dumps(request, sort_keys=True, separators=(",", ":"))
                        if previous and canonical != previous[0]:
                            self.reply(409, event, {"settlementId": event, "status": "CONFLICT"}, mode)
                            return
                        if not previous:
                            result = {k: request[k] for k in ("settlementId", "asset", "beneficiary", "amount", "fee")}
                            result.update(status="ACCEPTED", paid="0", chargedFee="0", providerId="sim-" + event, completedAt=None)
                            previous = (canonical, json.dumps(result))
                    if previous is None:
                        self.reply(404, event, {"settlementId": event, "status": "NOT_FOUND"}, mode)
                        return
                    result = json.loads(previous[1])
                    if result["status"] not in ("CONFIRMED", "REJECTED"):
                        paid = Decimal(result["paid"])
                        if mode == "PARTIAL":
                            paid = max(paid, (Decimal(result["amount"]) / 2).quantize(Decimal("1"), rounding=ROUND_DOWN))
                            result.update(status="PARTIAL", paid=str(paid), chargedFee="0")
                        elif mode == "REJECTED":
                            result.update(status="REJECTED", chargedFee="0", completedAt=datetime.now(timezone.utc).isoformat())
                        elif mode != "ACCEPTED":
                            result.update(status="CONFIRMED", paid=result["amount"], chargedFee=result["fee"], completedAt=datetime.now(timezone.utc).isoformat())
                    db.execute("INSERT INTO payouts VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET result=excluded.result",
                               (event, previous[0], json.dumps(result)))
                # 여기서는 이미 커밋됐습니다. 응답 유실을 재현해도 지급 번호는 그대로 남습니다.
                if mode == "DROP_RESPONSE_AFTER_COMMIT" and method == "POST":
                    self.close_connection = True
                    self.connection.close()
                    return
                if mode == "WRONG_ASSET":
                    result["asset"] = "WRONG"
                self.reply(200, event, result, mode)
            except (ValueError, KeyError, TypeError, ArithmeticError):
                self.send_response(400)
                self.end_headers()
            except (OSError, sqlite3.Error):
                self.close_connection = True

        def reply(self, status, event, result, mode):
            body = json.dumps(result, separators=(",", ":"))
            stamp = int(time.time())
            signed = signature(secret, key_id, stamp, event, str(status) + "\n" + body)
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body.encode())))
            self.send_header("X-Partner-Key-Id", key_id)
            self.send_header("X-Partner-Timestamp", str(stamp))
            self.send_header("X-Partner-Signature", "0" * 64 if mode == "TAMPER_SIGNATURE" else signed)
            self.end_headers()
            self.wfile.write(body.encode())

    http = ThreadingHTTPServer(("127.0.0.1", port), Provider)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, key)
    http.socket = context.wrap_socket(http.socket, server_side=True)
    return http


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=18447)
    for name in ("cert", "key", "key-id", "secret-file", "database"):
        parser.add_argument("--" + name, required=True)
    parser.add_argument("--mode-file")
    parser.add_argument("--ready-file")
    args = parser.parse_args()
    http = serve(args.port, args.cert, args.key, args.key_id, args.secret_file, args.database, args.mode_file)
    if args.ready_file:
        Path(args.ready_file).write_text(str(http.server_address[1]))
    print("모의 정산 기관 시작: 127.0.0.1:" + str(http.server_address[1]), flush=True)
    try:
        http.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        http.server_close()
