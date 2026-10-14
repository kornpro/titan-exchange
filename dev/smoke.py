"""실제 HTTPS·Keycloak·고객 API·관리자 폼·알림 수신을 연결해 검증합니다.

전용 개발 환경의 가상 잔고를 사용합니다. 완료 후 주문·체결·감사 이력을 남깁니다.
"""
from decimal import Decimal
from html.parser import HTMLParser
from http.cookiejar import CookieJar
import json
from pathlib import Path
import ssl
import subprocess
import time
from urllib.error import HTTPError
from urllib.parse import urlencode, urlparse
from urllib.request import build_opener, HTTPCookieProcessor, HTTPSHandler, Request
import uuid

ROOT = Path(__file__).resolve().parent.parent
RUNTIME = ROOT / "dev/runtime"
ACCESS = json.loads((RUNTIME / "access.json").read_text())
TLS = ssl.create_default_context(cafile=RUNTIME / "certs/localhost.crt")
APP = "https://localhost:18443"
ISSUER = "https://localhost:18444/realms/titan-demo"
RECEIVER = "https://localhost:18445"
MARKET_ID = "00000000-0000-0000-0000-000000000015"


def browser():
    return build_opener(HTTPSHandler(context=TLS), HTTPCookieProcessor(CookieJar()))


def request(client, url, *, data=None, token=None, form=False):
    if urlparse(url).hostname != "localhost" or urlparse(url).scheme != "https":
        raise ValueError("Local HTTPS only")
    headers = {}
    if token:
        headers["Authorization"] = "Bearer " + token
    body = None
    if data is not None:
        headers["Content-Type"] = "application/x-www-form-urlencoded" if form else "application/json"
        body = (urlencode(data) if form else json.dumps(data)).encode()
    try:
        with client.open(Request(url, data=body, headers=headers), timeout=15) as response:
            return response.status, response.read().decode()
    except HTTPError as error:
        return error.code, error.read().decode()


def json_request(client, url, **options):
    status, body = request(client, url, **options)
    if status not in (200, 202):
        raise RuntimeError(f"Unexpected HTTP {status} at {urlparse(url).path}")
    return json.loads(body)


def token(name):
    result = json_request(browser(), ISSUER + "/protocol/openid-connect/token", form=True,
                          data={"grant_type": "password", "client_id": "titan-demo-cli",
                                "username": name, "password": ACCESS[name]})
    return result["access_token"]  # 토큰은 출력하거나 파일로 저장하지 않습니다.


class Forms(HTMLParser):
    def __init__(self, html):
        super().__init__()
        self.forms = []
        self.current = None
        self.feed(html)

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "form":
            self.current = {"action": attrs.get("action", ""), "inputs": {}}
            self.forms.append(self.current)
        elif tag == "input" and self.current is not None and attrs.get("name"):
            self.current["inputs"][attrs["name"]] = attrs.get("value", "")

    def handle_endtag(self, tag):
        if tag == "form":
            self.current = None


def admin_login():
    admin = browser()
    status, html = request(admin, APP + "/oauth2/authorization/admin")
    assert status == 200
    login = next(f for f in Forms(html).forms if "username" in f["inputs"])
    login["inputs"].update(username="operator", password=ACCESS["operator"])
    status, html = request(admin, login["action"], data=login["inputs"], form=True)
    assert status == 200 and "개발 운영자" in html, "OIDC login did not reach admin home"
    return admin


def admin_change(admin, page, action, reason, request_id=None):
    status, html = request(admin, APP + page)
    assert status == 200
    form = next(f for f in Forms(html).forms if f["action"] == action)
    fields = form["inputs"]
    fields.update(reason=reason, requestId=request_id or str(uuid.uuid4()))
    status, html = request(admin, APP + action, data=fields, form=True)
    assert status == 200, f"Admin change failed: {status}"
    return html, fields


def sql(query):
    result = subprocess.run(
        [str(ROOT / "dev/services.sh"), "exec", "-T", "postgres", "psql", "-U", "titan_demo",
         "-d", "titan_demo", "-At", "-v", "ON_ERROR_STOP=1", "-c", query],
        check=True, capture_output=True, text=True)
    return result.stdout.strip()


def wait_for(check, description):
    for _ in range(60):
        value = check()
        if value:
            return value
        time.sleep(0.5)
    raise AssertionError("Timed out: " + description)


def balances(client, bearer):
    result = json_request(client, APP + "/v1/balances", token=bearer)
    return {row["asset"]: Decimal(row["available"]) for row in result["items"]}


def place(client, bearer, side, price="100"):
    key = str(uuid.uuid4())
    result = json_request(client, APP + "/v1/orders", token=bearer,
                          data={"requestId": key, "market": "TBASE-TQUOTE", "side": side,
                                "type": "LIMIT", "timeInForce": "GTC", "price": price, "quantity": "0.01"})
    if result["code"] == "RESULT_PENDING":
        result = wait_for(lambda: command_result(client, bearer, key), "order result")
    assert result.get("orderId"), result.get("code")
    return result


def command_result(client, bearer, key):
    status, body = request(client, APP + "/v1/commands/by-request-id/" + key, token=bearer)
    return json.loads(body) if status == 200 else None


def mode(value):
    return json_request(browser(), RECEIVER + "/mode", token=ACCESS["receiver"], data={"mode": value})


def main():
    customer = browser()
    buyer, seller = token("buyer"), token("seller")
    # 서명을 변조한 JWT와 다른 고객의 주문 조회를 실제 보안 필터로 검사합니다.
    parts = buyer.split(".")
    parts[2] = ("A" if parts[2][0] != "A" else "B") + parts[2][1:]
    assert request(customer, APP + "/v1/balances", token=".".join(parts))[0] == 401
    admin = admin_login()
    print("PASS: 실제 Keycloak 서명 토큰과 관리자 OIDC 로그인")
    # 고객 토큰은 관리자 권한을 대신하지 못합니다.
    status, html = request(browser(), APP + "/admin/markets", token=buyer)
    assert "TBASE-TQUOTE" not in html
    buyer_before, seller_before = balances(customer, buyer), balances(customer, seller)
    mode("accept")
    buy = place(customer, buyer, "BUY")
    sell = place(customer, seller, "SELL")
    assert sell["status"] == "FILLED"
    assert request(customer, APP + "/v1/orders/" + buy["orderId"], token=seller)[0] == 404
    buyer_after, seller_after = balances(customer, buyer), balances(customer, seller)
    assert buyer_after["TBASE"] == buyer_before["TBASE"] + Decimal("0.01")
    assert buyer_after["TQUOTE"] == buyer_before["TQUOTE"] - Decimal("1")
    assert seller_after["TBASE"] == seller_before["TBASE"] - Decimal("0.01")
    assert seller_after["TQUOTE"] == seller_before["TQUOTE"] + Decimal("1")
    assert sql("SELECT count(*) FROM (SELECT ledger_transaction_id,asset_code FROM exchange.ledger_entries GROUP BY ledger_transaction_id,asset_code HAVING sum(amount)<>0) broken") == "0"
    for result in (buy, sell):
        trade_root = str(uuid.UUID(result["rootUuid"]))
        wait_for(lambda: sql("SELECT status FROM exchange.outbox WHERE root_uuid='" + trade_root + "'") == "SUCCEEDED", "normal delivery")
    print("PASS: 주문·체결·양측 잔고·원장 합계·정상 알림")
    status, html = request(admin, APP + "/admin/reconciliation?orderId=" + buy["orderId"])
    assert status == 200 and "검사한 항목이 모두 일치합니다" in html, "Order reconciliation failed"
    assert "계정·자산·잔고 구분·금액이 다른 체결 수" in html, "Settlement comparison must be visible"
    assert "사용 가능 잔고의 전체 원장 대사" in html, "Reconciliation scope must be visible"
    print("PASS: 실제 관리자 로그인으로 주문·예약 잔고·체결 원장 대사")
    for account in ("00000000-0000-0000-0000-00000000000b", "00000000-0000-0000-0000-00000000000c", "00000000-0000-0000-0000-00000000000e"):
        for asset in ("TBASE", "TQUOTE"):
            status, html = request(admin, APP + "/admin/reconciliation/balance?accountId=" + account + "&asset=" + asset)
            assert status == 200 and "보관된 원장 누적액과 현재 잔고가 일치합니다" in html, "Balance reconciliation failed"
    assert sql("SELECT count(*) FROM exchange.commands WHERE request_id='demo-opening-v1'") == "1"
    print("PASS: 개시 원장 포함 고객·테스트 발행 계정의 자산별 전체 잔고 대사")


    # 실제 관리자 폼의 CSRF·요청 ID로 저장하고 동일 요청을 한 번 더 보냅니다.
    action = "/admin/reconciliation/balance/runs"
    form = next(f for f in Forms(html).forms if f["action"] == action)
    fields = form["inputs"]
    for _ in range(2):
        status, saved_html = request(admin, APP + action, data=fields, form=True)
        assert status == 200 and "저장된 과거 점검 결과" in saved_html
    request_id = str(uuid.UUID(fields["requestId"]))
    assert sql("SELECT count(*) FROM exchange.balance_reconciliation_runs WHERE request_id='" + request_id + "'") == "1"
    report_id = str(uuid.UUID(sql("SELECT id FROM exchange.balance_reconciliation_runs WHERE request_id='" + request_id + "'")))
    status, history = request(admin, APP + action + "?" + urlencode({"accountId": account, "asset": asset}))
    assert status == 200 and report_id in history
    print("PASS: 대사 결과 저장·동일 요청 중복 방지·저장 이력 조회")

    # HTTP 400을 돌려주어 자동 재시도를 종료시킨 뒤 관리자 폼으로 재예약합니다.
    mode("reject")
    try:
        failed = place(customer, buyer, "BUY", "90")
        root = str(uuid.UUID(failed["rootUuid"]))
        outbox_id = wait_for(lambda: sql("SELECT id FROM exchange.outbox WHERE root_uuid='" + root + "' AND status='FAILED'"), "failed notification")
    finally:
        mode("accept")
    outbox_id = str(uuid.UUID(outbox_id))
    action = "/admin/outbox/" + outbox_id + "/retry"
    html, fields = admin_change(admin, "/admin/outbox/detail?id=" + outbox_id, action, "개발 수신 서버 복구")
    assert "RETRY_SCHEDULED" in html
    wait_for(lambda: sql("SELECT status FROM exchange.outbox WHERE id='" + outbox_id + "'") == "SUCCEEDED", "manual retry delivery")
    # 같은 요청을 다시 보내도 발송 횟수는 증가하지 않아야 합니다.
    status, _ = request(admin, APP + action, data=fields, form=True)
    assert status == 200
    assert sql("SELECT attempt_count FROM exchange.outbox WHERE id='" + outbox_id + "'") == "2"
    state = json_request(browser(), RECEIVER + "/state", token=ACCESS["receiver"])
    attempts = [a for a in state["attempts"] if a[1] == root]
    assert [a[3] for a in attempts] == [400, 200]
    assert attempts[0][0] == attempts[1][0] and attempts[0][2] != attempts[1][2]
    # 수신 서버 자체도 이미 처리한 키를 다시 받아도 업무 처리 건수를 늘리지 않습니다.
    body = sql("SELECT body::text FROM exchange.outbox_payloads WHERE outbox_id='" + outbox_id + "'")
    duplicate = Request(RECEIVER + "/notifications", data=body.encode(), headers={
        "Content-Type": "application/json", "Authorization": "Bearer " + ACCESS["receiver"],
        "Idempotency-Key": attempts[1][0]})
    with browser().open(duplicate, timeout=15) as response:
        assert response.status == 200
    assert json_request(browser(), RECEIVER + "/state", token=ACCESS["receiver"])["processed"] == state["processed"]
    print("PASS: 실패 알림 → 관리자 재예약 → 동일 전달 키·새 실행 UUID → 성공·수신 중복 방지")
    json_request(customer, APP + "/v1/orders/" + failed["orderId"] + "/cancel",
                 token=buyer, data={"requestId": str(uuid.uuid4())})

    page = "/admin/market?symbol=TBASE-TQUOTE"
    action = "/admin/markets/" + MARKET_ID
    try:
        html, _ = admin_change(admin, page, action + "/pause", "개발 중지 확인")
        assert "MARKET_PAUSED" in html
        status, body = request(customer, APP + "/v1/orders", token=buyer,
                               data={"requestId": str(uuid.uuid4()), "market": "TBASE-TQUOTE", "side": "BUY",
                                     "type": "LIMIT", "timeInForce": "GTC", "price": "100", "quantity": "0.01"})
        assert status == 422 and json.loads(body)["code"] == "MARKET_PAUSED"
    finally:
        html, _ = admin_change(admin, page, action + "/resume", "개발 확인 완료")
        assert "MARKET_RESUMED" in html
    assert sql("SELECT count(*) FROM exchange.admin_audit_logs WHERE action='OUTBOX_RETRY' AND target_id='" + outbox_id + "' AND outcome='SUCCEEDED'") == "1"
    print("PASS: 시장 중지·신규 주문 차단·재개·감사 기록")
    # 시작 시 자동 점검은 기존 고객 잔고를 수정하지 않고 순서대로 진행합니다.
    batch_id = wait_for(lambda: sql("SELECT id FROM exchange.balance_check_batches WHERE status='COMPLETED' AND mismatch_count=0 AND error_count=0 ORDER BY started_at DESC LIMIT 1"), "scheduled balance checks")
    batch_id = str(uuid.UUID(batch_id))
    status, batch_html = request(admin, APP + "/admin/reconciliation/batch?id=" + batch_id)
    assert status == 200 and "완료 · 점검한 잔고가 일치함" in batch_html
    assert request(admin, APP + "/admin/reconciliation/batches")[0] == 200
    status, home = request(admin, APP + "/admin")
    assert status == 200 and "잔고 점검 운영 요약" in home and "최근 종료된 점검" in home
    assert "점검 상태를 읽지 못했습니다" not in home
    print("PASS: 자동 정기 점검 완료·관리자 결과 조회·운영 요약")
    report = {"buyOrderId": buy["orderId"], "sellOrderId": sell["orderId"],
              "balanceBatchId": batch_id,
              "balanceBatchRootUuid": sql("SELECT root_uuid FROM exchange.balance_check_batches WHERE id='" + batch_id + "'"),
              "retryOutboxId": outbox_id, "retryTradeRootUuid": root,
              "retryExecutionUuids": [a[2] for a in attempts]}
    (RUNTIME / "smoke-result.json").write_text(json.dumps(report, indent=2) + "\n")
    print("검증 완료. 추적 ID: dev/runtime/smoke-result.json")


if __name__ == "__main__":
    main()
