#!/usr/bin/env python3
"""파일에 보관한 API 키로 실제 파트너 창구를 호출합니다. 키는 출력하지 않습니다."""
import argparse
import json
import ssl
import urllib.request
import urllib.error
import urllib.parse
from pathlib import Path

parser=argparse.ArgumentParser()
parser.add_argument("action",choices=("balances","order","cancel","result"))
parser.add_argument("--server",default="https://localhost:18443")
parser.add_argument("--ca",required=True)
parser.add_argument("--token-file",required=True)
parser.add_argument("--request-id")
parser.add_argument("--order-id")
parser.add_argument("--market",default="TBASE-TQUOTE")
parser.add_argument("--side",choices=("BUY","SELL"),default="BUY")
parser.add_argument("--price",default="100")
parser.add_argument("--quantity",default="1")
args=parser.parse_args()
if urllib.parse.urlparse(args.server).scheme!="https":
    parser.error("HTTPS 서버 주소가 필요합니다.")
body=None
if args.action=="balances":
    path="/balances"
elif args.action=="result":
    if not args.request_id: parser.error("--request-id가 필요합니다.")
    path="/results/"+urllib.parse.quote(args.request_id,safe="")
else:
    if not args.request_id: parser.error("--request-id가 필요합니다. 재시도 시 같은 값을 사용하세요.")
    body={"requestId":args.request_id}
    if args.action=="order":
        path="/orders"
        body.update(market=args.market,side=args.side,type="LIMIT",timeInForce="GTC",price=args.price,quantity=args.quantity)
    else:
        if not args.order_id: parser.error("--order-id가 필요합니다.")
        path="/orders/"+urllib.parse.quote(args.order_id,safe="")+"/cancel"
request=urllib.request.Request(args.server.rstrip("/")+"/partner/v1"+path,
    data=None if body is None else json.dumps(body).encode(),
    headers={"Authorization":"Bearer "+Path(args.token_file).read_text().strip(),"Content-Type":"application/json"})
context=ssl.create_default_context(cafile=args.ca)
try:
    with urllib.request.urlopen(request,context=context,timeout=10) as response:
        print(response.status,response.read().decode())
except urllib.error.HTTPError as error:
    print(error.code,error.read().decode())
    raise SystemExit(1)
