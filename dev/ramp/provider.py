#!/usr/bin/env python3
"""실제 자산 없는 HTTPS Ramp 기관. 입금/지급/환불을 각 단계의 고정 번호로 보관합니다."""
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
from decimal import Decimal, ROUND_DOWN, localcontext
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


def signature(secret, key, stamp, identity, body):
    return hmac.new(secret, f'{key}\n{stamp}\n{identity}\n{body}'.encode(), hashlib.sha256).hexdigest()


def serve(port, cert, keyfile, key_id, secret_file, database, mode_file):
    os.umask(0o077)
    secret = base64.b64decode(Path(secret_file).read_text().strip(), validate=True)
    if len(secret) < 32:
        raise ValueError('서명 키는 32바이트 이상입니다.')
    with sqlite3.connect(database) as db:
        db.execute('CREATE TABLE IF NOT EXISTS operations(id TEXT PRIMARY KEY, contract TEXT NOT NULL, result TEXT NOT NULL)')

    class Provider(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_GET(self):
            self.handle_request('GET')

        def do_POST(self):
            self.handle_request('POST')

        def handle_request(self, method):
            self.connection.settimeout(5)
            try:
                parts = self.path.split('/')
                if len(parts) != 4 or parts[1] != 'ramps':
                    raise ValueError('path')
                ramp_id, phase = parts[2:]
                if str(uuid.UUID(ramp_id)) != ramp_id or phase not in ('FUNDING', 'PAYOUT', 'REFUND'):
                    raise ValueError('identity')
                identity = ramp_id + ':' + phase
                length = int(self.headers.get('Content-Length', '0'))
                if not 0 <= length <= 65536:
                    raise ValueError('length')
                body = self.rfile.read(length).decode()
                if method == 'GET' and body:
                    raise ValueError('GET body')
                stamp = int(self.headers.get('X-Partner-Timestamp', '0'))
                expected = signature(secret, key_id, stamp, identity, method + '\n' + self.path + '\n' + body)
                if (abs(time.time() - stamp) > 300 or self.headers.get('X-Partner-Key-Id') != key_id
                        or self.headers.get('Idempotency-Key') != identity
                        or not hmac.compare_digest(expected, self.headers.get('X-Partner-Signature', ''))):
                    self.send_response(401)
                    self.end_headers()
                    return
                settings = json.loads(Path(mode_file).read_text()) if mode_file else {}
                mode = settings.get(phase, 'CONFIRMED')
                valid = {'CONFIRMED', 'PENDING', 'PARTIAL', 'REJECTED', 'DROP_RESPONSE_AFTER_COMMIT', 'TAMPER_SIGNATURE', 'WRONG_ASSET', 'LATE_FUNDING'}
                if mode not in valid:
                    raise ValueError('mode')
                with sqlite3.connect(database, timeout=3) as db, localcontext() as decimal_context:
                    decimal_context.prec = 80
                    db.execute('BEGIN IMMEDIATE')
                    previous = db.execute('SELECT contract,result FROM operations WHERE id=?', (identity,)).fetchone()
                    if method == 'POST':
                        contract = json.loads(body)
                        if set(contract) != {'rampId', 'phase', 'asset', 'amount', 'beneficiary', 'deadline'}:
                            raise ValueError('contract')
                        if contract['rampId'] != ramp_id or contract['phase'] != phase:
                            raise ValueError('identity')
                        amount = Decimal(contract['amount'])
                        if not amount.is_finite() or amount <= 0:
                            raise ValueError('amount')
                        datetime.fromisoformat(contract['deadline'].replace('Z', '+00:00'))
                        canonical = json.dumps(contract, sort_keys=True, separators=(',', ':'))
                        if previous and canonical != previous[0]:
                            self.reply(409, identity, {'rampId': ramp_id, 'phase': phase, 'status': 'CONFLICT'}, mode)
                            return
                        if not previous:
                            result = {k: contract[k] for k in ('rampId', 'phase', 'asset', 'amount', 'beneficiary')}
                            result.update(status='PENDING', settled='0', providerId='sim-' + ramp_id + '-' + phase, completedAt=None)
                            previous = (canonical, json.dumps(result))
                    if previous is None:
                        self.reply(404, identity, {'rampId': ramp_id, 'phase': phase, 'status': 'NOT_FOUND'}, mode)
                        return
                    contract = json.loads(previous[0])
                    result = json.loads(previous[1])
                    if result['status'] not in ('CONFIRMED', 'REJECTED', 'EXPIRED'):
                        now = datetime.now(timezone.utc)
                        deadline = datetime.fromisoformat(contract['deadline'].replace('Z', '+00:00'))
                        if phase == 'FUNDING' and now >= deadline and mode != 'LATE_FUNDING':
                            result.update(status='EXPIRED', settled='0', completedAt=now.isoformat())
                        elif mode == 'REJECTED':
                            result.update(status='REJECTED', completedAt=now.isoformat())
                        elif mode == 'PARTIAL':
                            paid = max(Decimal(result['settled']), (Decimal(result['amount']) / 2).quantize(Decimal('1'), rounding=ROUND_DOWN))
                            if phase == 'FUNDING':
                                # 이 모의 계약의 부분 입금은 최종 금액입니다. 나머지를 나중에 덧붙이지 않습니다.
                                result.update(status='CONFIRMED' if paid > 0 else 'REJECTED', settled=str(paid), completedAt=now.isoformat())
                            else:
                                result.update(status='PARTIAL', settled=str(paid))
                        elif mode != 'PENDING':
                            result.update(status='CONFIRMED', settled=result['amount'], completedAt=now.isoformat())
                    db.execute('INSERT INTO operations VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET result=excluded.result',
                               (identity, previous[0], json.dumps(result)))
                # DB 커밋 뒤 응답을 끊습니다. 다음 GET에서 같은 지급 기록을 찾을 수 있습니다.
                if mode == 'DROP_RESPONSE_AFTER_COMMIT' and method == 'POST':
                    self.close_connection = True
                    self.connection.close()
                    return
                if mode == 'WRONG_ASSET':
                    result['asset'] = 'WRONG'
                self.reply(200, identity, result, mode)
            except (ValueError, KeyError, TypeError, ArithmeticError):
                self.send_response(400)
                self.end_headers()
            except (OSError, sqlite3.Error):
                self.close_connection = True

        def reply(self, status, identity, result, mode):
            body = json.dumps(result, separators=(',', ':'))
            stamp = int(time.time())
            signed = signature(secret, key_id, stamp, identity, str(status) + '\n' + body)
            self.send_response(status)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(body.encode())))
            self.send_header('X-Partner-Key-Id', key_id)
            self.send_header('X-Partner-Timestamp', str(stamp))
            self.send_header('X-Partner-Signature', '0' * 64 if mode == 'TAMPER_SIGNATURE' else signed)
            self.end_headers()
            self.wfile.write(body.encode())

    server = ThreadingHTTPServer(('127.0.0.1', port), Provider)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert, keyfile)
    server.socket = context.wrap_socket(server.socket, server_side=True)
    return server


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--port', type=int, default=18448)
    for name in ('cert', 'key', 'key-id', 'secret-file', 'database'):
        parser.add_argument('--' + name, required=True)
    parser.add_argument('--mode-file')
    parser.add_argument('--ready-file')
    args = parser.parse_args()
    server = serve(args.port, args.cert, args.key, args.key_id, args.secret_file, args.database, args.mode_file)
    if args.ready_file:
        Path(args.ready_file).write_text(str(server.server_address[1]))
    print('모의 Ramp 기관 시작: 127.0.0.1:' + str(server.server_address[1]), flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
