#!/usr/bin/env python3
"""OTP를 변경하지 않고 보안 화면의 로그인 왕복과 API 401을 확인합니다."""
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'dev'))
from customer_web_smoke import Customer, Form


def main():
    access = json.loads((ROOT / 'dev/runtime/access.json').read_text())

    # 관리자 화면을 먼저 연 세션에서도 고객 로그인은 고객 거래 화면으로 돌아가야 합니다.
    direct = Customer()
    assert direct.request('/admin')[0] == 200, 'admin login page unavailable'
    direct.login('buyer', access['buyer'])
    assert direct.request('/trade/api/balances')[0] == 200, 'customer session unavailable'
    assert direct.request('/admin')[0] == 403, 'customer must not access admin'

    customer = Customer()
    assert customer.request('/admin')[0] == 200, 'admin login page unavailable'
    assert customer.request('/trade/api/balances')[0] == 401, 'API must return 401'
    status, html = customer.request('/trade/security')
    page = Form(html)
    assert status == 200 and page.action, 'security page must lead to login'
    assert page.action.startswith('https://localhost:18444/realms/titan-demo/'), 'unexpected login destination'
    status, html = customer.request(page.action, {'username': 'buyer', 'password': access['buyer']}, form=True)
    assert status == 200 and 'OTP·출금 허용 주소' in html, 'login must return to security page'
    assert customer.request('/trade/api/balances')[0] == 200, 'session not authenticated'
    print('PASS: admin visit -> customer login -> trade; admin remains 403')
    print('PASS: admin visit -> security login -> security; anonymous API 401, session valid')


if __name__ == '__main__':
    main()
