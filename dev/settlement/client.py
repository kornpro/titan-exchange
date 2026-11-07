#!/usr/bin/env python3
"""정산 API 호출기. API 키는 파일에서 읽으며 출력하지 않습니다."""
import argparse
import json
import ssl
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("action", choices=("request", "result", "status", "cancel"))
parser.add_argument("--server", default="https://localhost:18443")
parser.add_argument("--ca", required=True)
parser.add_argument("--token-file", required=True)
parser.add_argument("--request-id")
parser.add_argument("--settlement-id")
parser.add_argument("--asset", default="TQUOTE")
parser.add_argument("--amount", default="100")
parser.add_argument("--reason", default="회사 요청 취소")
args = parser.parse_args()
if urllib.parse.urlparse(args.server).scheme != "https":
    parser.error("HTTPS 주소가 필요합니다.")
if args.action in ("request", "result", "cancel") and not args.request_id:
    parser.error("--request-id가 필요합니다. 재시도에도 같은 값을 유지하세요.")
if args.action in ("status", "cancel") and not args.settlement_id:
    parser.error("--settlement-id가 필요합니다.")
body = None
if args.action == "request":
    path = "/settlements"
    body = {"requestId": args.request_id, "asset": args.asset, "amount": args.amount}
elif args.action == "result":
    path = "/results/" + urllib.parse.quote(args.request_id, safe="")
else:
    path = "/settlements/" + urllib.parse.quote(args.settlement_id, safe="")
    if args.action == "cancel":
        path += "/cancel"
        body = {"requestId": args.request_id, "reason": args.reason}
request = urllib.request.Request(
    args.server.rstrip("/") + "/partner/v1" + path,
    data=None if body is None else json.dumps(body).encode(),
    headers={"Authorization": "Bearer " + Path(args.token_file).read_text().strip(),
             "Content-Type": "application/json"},
)
try:
    with urllib.request.urlopen(request, context=ssl.create_default_context(cafile=args.ca), timeout=10) as response:
        print(response.status, response.read().decode())
except urllib.error.HTTPError as error:
    print(error.code, error.read().decode())
    raise SystemExit(1)
