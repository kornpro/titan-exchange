#!/usr/bin/env python3
"""실행 중인 로컬 앱에서 seller 모의 계정 OTP와 주소 대기를 검증합니다.
실제 자산 전송·대기 시간 우회·OTP 초기화는 하지 않습니다.
"""
import base64
import hashlib
import hmac
from html.parser import HTMLParser
import json
import os
from pathlib import Path
import struct
import sys
import time
import uuid

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "dev"))
from customer_web_smoke import Customer

RUNTIME = ROOT / "dev/runtime"
STATE = RUNTIME / "seller-otp-smoke-secret.json"
REPORT = RUNTIME / "withdrawal-security-live-smoke.json"


class SetupKey(HTMLParser):
    def __init__(self, html):
        super().__init__()
        self.in_code = False
        self.secret = ""
        self.feed(html)

    def handle_starttag(self, tag, attrs):
        if tag == "code":
            self.in_code = True

    def handle_endtag(self, tag):
        if tag == "code":
            self.in_code = False

    def handle_data(self, data):
        if self.in_code:
            self.secret += data.strip()


class AddressForms(HTMLParser):
    def __init__(self, html):
        super().__init__()
        self.actions = []
        self.feed(html)

    def handle_starttag(self, tag, attributes):
        attrs = dict(attributes)
        action = attrs.get("action", "")
        if tag == "form" and action.startswith("/trade/security/addresses/") and action.endswith("/revoke"):
            self.actions.append(action)


def save_state(state):
    # 설정 키는 Git 제외 로컬 파일에만 보관합니다. 출력·일반 결과 보고서에는 넣지 않습니다.
    descriptor = os.open(STATE, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    os.fchmod(descriptor, 0o600)
    with os.fdopen(descriptor, "w") as output:
        json.dump(state, output)


def code(state):
    step = int(time.time()) // 30
    while step <= state.get("lastStep", -1):
        time.sleep(0.5)
        step = int(time.time()) // 30
    state["lastStep"] = step
    save_state(state)
    return totp_at(state["secret"], step)


def totp_at(secret, step):
    digest = hmac.new(base64.b32decode(secret), struct.pack(">Q", step), hashlib.sha1).digest()
    offset = digest[-1] & 15
    value = struct.unpack(">I", digest[offset:offset + 4])[0] & 0x7fffffff
    return f"{value % 1000000:06d}"


def incorrect_code(state):
    # 여섯 자리 형식은 맞지만 실제 인증 번호와 다른 값으로 검증합니다.
    step = int(time.time()) // 30
    valid = {totp_at(state["secret"], step + delta) for delta in range(-1, 3)}
    return next(f"{number:06d}" for number in range(10) if f"{number:06d}" not in valid)


def main():
    credentials = json.loads((RUNTIME / "access.json").read_text())
    customer = Customer()
    customer.login("seller", credentials["seller"])
    status, page = customer.request("/trade/security")
    assert status == 200 and "이 환경에서는 출금 주소 보안이 꺼져" not in page, "security not enabled"
    initial = set(AddressForms(page).actions)
    checks = ["actual HTTPS / Keycloak login", "security enabled"]
    if STATE.exists():
        state = json.loads(STATE.read_text())
    else:
        status, page = customer.request("/trade/security/otp/setup", {}, form=True)
        assert status == 200, f"OTP setup failed HTTP {status}; existing OTP is never reset"
        secret = SetupKey(page).secret
        assert len(secret) == 32, "OTP setup key unavailable"
        state = {"secret": secret, "confirmed": False, "lastStep": -1}
        save_state(state)
    if not state.get("confirmed"):
        status, _ = customer.request("/trade/security/otp/confirm", {"code": code(state)}, form=True)
        assert status == 200, f"OTP confirmation failed HTTP {status}"
        state["confirmed"] = True
        save_state(state)
        checks.append("OTP enrollment confirmed")
    address = "sim-otp-check-" + uuid.uuid4().hex
    data = {"asset": "TQUOTE", "network": "SIM", "address": address,
            "memo": "", "label": "OTP 로컬 검증", "code": incorrect_code(state)}
    assert customer.request("/trade/security/addresses", data, form=True)[0] == 403, "invalid OTP accepted"
    checks.append("invalid OTP denied")
    data["code"] = code(state)
    status, page = customer.request("/trade/security/addresses", data, form=True)
    assert status == 200 and address in page, f"address registration failed HTTP {status}"
    added = set(AddressForms(page).actions) - initial
    assert len(added) == 1, "could not identify this run's address"
    action = added.pop()
    checks.append("valid OTP registered address")
    status, _ = customer.request(action, {"code": data["code"]}, form=True)
    assert status == 403, "used OTP accepted again"
    checks.append("same OTP reuse denied")
    status, outcome = customer.json("/trade/api/withdrawals", {
        "requestId": "otp-check-" + uuid.uuid4().hex, "asset": "TQUOTE",
        "address": address, "memo": "", "amount": "1"})
    assert status == 403 and outcome.get("code") == "WITHDRAWAL_ADDRESS_WAITING", "address waiting gate not reached"
    checks.append("24 hour waiting period denies new withdrawal")
    status, page = customer.request(action, {"code": code(state)}, form=True)
    assert status == 200 and action not in AddressForms(page).actions, "address revoke failed"
    checks.append("new OTP revoked only this run's address")
    assert "출금 주소 삭제" in page, "security notification missing"
    checks.append("customer security notification visible")
    result = {"status": "PASS", "scope": "RUNNING_LOCAL_APP_SYNTHETIC_SELLER",
              "checks": checks, "checkedAtEpochSeconds": int(time.time()),
              "assetTransfer": False, "waitPeriodBypassed": False,
              "phoneAuthenticatorManuallyTested": False}
    REPORT.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(result, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
