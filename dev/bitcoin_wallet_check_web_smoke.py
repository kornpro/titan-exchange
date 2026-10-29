#!/usr/bin/env python3
"""로컬 관리자 OIDC 로그인 후 지갑 대사 화면을 읽기 전용으로 확인합니다."""
import json
import time
from smoke import admin_login, request, APP, RUNTIME, browser, token


def main():
    # 고객 토큰으로 관리자 권한을 얻을 수 없습니다.
    status, body = request(browser(), APP + '/admin/reconciliation/bitcoin-wallet', token=token('buyer'))
    assert '지갑 총액 = ' not in body, 'customer must not see wallet reconciliation'
    admin = admin_login()
    status, html = request(admin, APP + '/admin/reconciliation/bitcoin-wallet')
    assert status == 200, 'admin wallet page did not render'
    assert '기대 지갑 총액 (RBTC)' in html and '초기 자금·채굴 보상 기준액' in html
    for _ in range(20):
        history_status, history = request(admin, APP + '/admin/reconciliation/bitcoin-wallet/history')
        assert history_status == 200 and 'Bitcoin 지갑 정기 점검 이력' in history
        if '저장된 정기 점검 결과가 없습니다.' not in history:
            break
        time.sleep(1)
    else:
        raise AssertionError('정기 점검 저장 미확인: BITCOIN_WALLET_CHECK_ENABLED=true 필요')
    assert request(admin, APP + '/admin/reconciliation/bitcoin-wallet/history?before=0')[0] == 400
    _, customer_history = request(browser(), APP + '/admin/reconciliation/bitcoin-wallet/history', token=token('buyer'))
    assert 'Bitcoin 지갑 정기 점검 이력' not in customer_history
    statuses = ['MATCH' , 'MISMATCH', 'IN_PROGRESS', 'REVIEW_REQUIRED', 'BASELINE_REQUIRED', 'UNAVAILABLE']
    observed = next((value for value in statuses if '>' + value + '<' in html), None)
    assert observed is not None, 'result status not shown'
    (RUNTIME / 'bitcoin-wallet-check-web-smoke.json').write_text(json.dumps(
        {'status':'PASS', 'result_status':observed, 'checks':['customer denied', 'admin OIDC', 'wallet page renders', 'scheduled history renders', 'invalid cursor rejected', 'customer history denied']}, indent=2)+'\n')
    print('고객 접근 차단·관리자 로그인·지갑 대사 HTML: PASS (' + observed + ')')


if __name__ == '__main__':
    main()
