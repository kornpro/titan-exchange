#!/usr/bin/env python3
"""OTP를 변경하지 않고 보안 화면의 로그인 왕복과 API 401을 확인합니다."""
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'dev'))
from customer_web_smoke import Customer, Form


def main():
    customer = Customer()
    assert customer.request('/trade/api/balances')[0] == 401, 'API must return 401'
    status, html = customer.request('/trade/security')
    page = Form(html)
    assert status == 200 and page.action, 'security page must lead to login'
    assert page.action.startswith('https://localhost:18444/realms/titan-demo/'), 'unexpected login destination'
    access = json.loads((ROOT / 'dev/runtime/access.json').read_text())
    status, html = customer.request(page.action, {'username': 'buyer', 'password': access['buyer']}, form=True)
    assert status == 200 and 'OTP·출금 허용 주소' in html, 'login must return to security page'
    assert customer.request('/trade/api/balances')[0] == 200, 'session not authenticated'
    print('PASS: anonymous API 401, security login redirect, authenticated security page, session')


if __name__ == '__main__':
    main()
