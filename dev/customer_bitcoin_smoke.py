#!/usr/bin/env python3
"""로컬 합성 고객의 실제 OIDC·CSRF·Bitcoin 주소 발급 화면 연결을 확인합니다."""
import json
from customer_web_smoke import Customer, RUNTIME


def main():
    access = json.loads((RUNTIME / 'access.json').read_text())
    assert Customer().json('/trade/api/bitcoin/status')[0] == 401
    buyer = Customer()
    seller = Customer()
    buyer.login('buyer', access['buyer'])
    seller.login('seller', access['seller'])
    for page in ['/trade/transfers', '/trade/bitcoin']:
        status, html = buyer.request(page)
        assert status == 200 and '<html' in html, '고객 화면 렌더링 실패'
    status, node = buyer.json('/trade/api/bitcoin/status')
    assert status == 200 and node['chain'] == 'regtest'
    assert buyer.json('/trade/api/bitcoin/address', {}, csrf=False)[0] == 403
    status, first = buyer.json('/trade/api/bitcoin/address', {})
    assert status == 200 and first['address'].startswith('bcrt1'), '주소 발급 실패: ' + str(status)
    status, again = buyer.json('/trade/api/bitcoin/address', {})
    assert status == 200 and again == first
    status, other = seller.json('/trade/api/bitcoin/address', {})
    assert status == 200 and other['address'] != first['address']
    report = {'status':'PASS', 'checks':['real OIDC', 'anonymous denied', 'CSRF rejected',
              'transfer page', 'bitcoin page', 'regtest chain', 'address reuse', 'customer isolation']}
    (RUNTIME / 'customer-bitcoin-smoke.json').write_text(json.dumps(report, indent=2) + '\n')
    print('고객 로그인·입출금/Bitcoin 화면·CSRF·주소 재조회·고객 주소 분리: PASS')


if __name__ == '__main__':
    main()
