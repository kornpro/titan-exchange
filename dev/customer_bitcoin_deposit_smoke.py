#!/usr/bin/env python3
"""실행 중인 로컬 앱의 실제 고객 잔고·입금 조회까지 확인합니다. regtest만 사용합니다."""
import json
import time
from decimal import Decimal
from bitcoin_regtest import cli
from customer_web_smoke import Customer, RUNTIME


def main():
    assert json.loads(cli('getblockchaininfo'))['chain'] == 'regtest'
    access = json.loads((RUNTIME / 'access.json').read_text())
    customer = Customer()
    customer.login('buyer', access['buyer'])
    status, address = customer.json('/trade/api/bitcoin/address', {})
    assert status == 200
    def balance():
        status, page = customer.json('/trade/api/balances')
        assert status == 200
        return next((Decimal(b['available']) for b in page['items'] if b['asset']=='RBTC'), Decimal(0))
    def wallet(*args): return cli('-rpcwallet=titan-regtest', *args)
    # 이전 주소 발급 실습에서 남긴 미확정 입금을 먼저 확정하여 이번 증가량과 분리합니다.
    miner = wallet('getnewaddress', 'customer-deposit-smoke', 'bech32')
    cli('generatetoaddress', '3', miner)
    for _ in range(20):
        status, html = customer.request('/trade/transfers')
        if status == 200 and 'data-transfer-state="DETECTED"' not in html: break
        time.sleep(2)
    else: raise RuntimeError('이전 대기 입금 처리 시간 초과')
    time.sleep(12)
    before = balance()
    transaction = wallet('sendtoaddress', address['address'], '0.03125')
    time.sleep(12)
    assert balance() == before, '확인되지 않은 입금이 잔고에 반영되었습니다.'
    cli('generatetoaddress', '3', miner)
    for _ in range(20):
        if balance() == before + Decimal('0.03125'): break
        time.sleep(2)
    else: raise RuntimeError('입금 잔고 반영 시간 초과')
    status, html = customer.request('/trade/transfers')
    assert status == 200 and transaction in html and 'CREDITED' in html
    time.sleep(12)
    assert balance() == before + Decimal('0.03125'), '입금이 중복 반영되었습니다.'
    (RUNTIME / 'customer-bitcoin-deposit-smoke.json').write_text(json.dumps({
        'status':'PASS','received':'0.03125','transaction':transaction,
        'checks':['unconfirmed balance unchanged','three confirmations credited',
                  'customer deposit page','no duplicate credit']}, indent=2)+'\n')
    print('실제 로그인·미확정 잔고 유지·3블록 후 RBTC 잔고 반영·입금 화면: PASS')


if __name__ == '__main__': main()
