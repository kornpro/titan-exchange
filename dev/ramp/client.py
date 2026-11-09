#!/usr/bin/env python3
"""Ramp 견적·수락·상태 확인. API 키는 보호된 파일에서 읽고 출력하지 않습니다."""
import argparse
import json
import ssl
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('action', choices=('quote', 'accept', 'cancel', 'result', 'status'))
parser.add_argument('--server', default='https://localhost:18443')
parser.add_argument('--ca', required=True)
parser.add_argument('--token-file', required=True)
parser.add_argument('--request-id')
parser.add_argument('--ramp-id')
parser.add_argument('--market-id')
parser.add_argument('--direction', choices=('ON', 'OFF'), default='ON')
parser.add_argument('--amount', default='101')
parser.add_argument('--reason', default='회사 요청')
args = parser.parse_args()
url = urllib.parse.urlparse(args.server)
if url.scheme != 'https' or url.username or url.password or url.query or url.fragment:
    parser.error('인증 정보·쿼리 없는 HTTPS 기본 주소가 필요합니다.')
if args.action != 'status' and not args.request_id:
    parser.error('--request-id가 필요합니다. 재시도에는 원래 번호를 유지하세요.')
if args.action in ('accept', 'cancel', 'status') and not args.ramp_id:
    parser.error('--ramp-id가 필요합니다.')
if args.action == 'quote' and not args.market_id:
    parser.error('--market-id가 필요합니다.')
body = None
if args.action == 'quote':
    path = '/ramps/quotes'
    body = dict(requestId=args.request_id, marketId=args.market_id, direction=args.direction, amount=args.amount)
elif args.action == 'result':
    path = '/results/' + urllib.parse.quote(args.request_id, safe='')
else:
    path = '/ramps/' + urllib.parse.quote(args.ramp_id, safe='')
    if args.action in ('accept', 'cancel'):
        path += '/' + args.action
        body = dict(requestId=args.request_id, reason=args.reason)


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


opener = urllib.request.build_opener(NoRedirect(), urllib.request.HTTPSHandler(context=ssl.create_default_context(cafile=args.ca)))
request = urllib.request.Request(args.server.rstrip('/') + '/partner/v1' + path,
    data=None if body is None else json.dumps(body).encode(),
    headers={'Authorization': 'Bearer ' + Path(args.token_file).read_text().strip(), 'Content-Type': 'application/json'})
try:
    with opener.open(request, timeout=10) as response:
        print(response.status, response.read().decode())
except urllib.error.HTTPError as error:
    print(error.code, error.read().decode())
    raise SystemExit(1)
