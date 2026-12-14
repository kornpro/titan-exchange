"""로컬 고객·관리자 화면과 메뉴를 읽기 전용으로 확인합니다."""
from html.parser import HTMLParser
import smoke
from login_navigation_smoke import sign_in


class AdminMenu(HTMLParser):
    def __init__(self, html):
        super().__init__()
        self.in_menu = False
        self.links = []
        self.feed(html)

    def handle_starttag(self, tag, attributes):
        attributes = dict(attributes)
        if tag == 'nav' and attributes.get('aria-label') == '관리자 메뉴':
            self.in_menu = True
        if self.in_menu and tag == 'a':
            self.links.append(attributes['href'])

    def handle_endtag(self, tag):
        if tag == 'nav':
            self.in_menu = False


def main():
    customer = smoke.browser()
    status, html = smoke.request(customer, smoke.APP + '/trade')
    assert status == 200 and '시세는 로그인 없이' in html
    assert '/trade/login' in html and 'id="order-form"' in html
    status, html = sign_in(customer, 'customer', 'buyer', '고객 계정으로 로그인')
    assert status == 200 and 'data-authenticated="true"' in html
    for path in ['/trade', '/trade/transfers', '/trade/security', '/trade/bitcoin']:
        status, html = smoke.request(customer, smoke.APP + path)
        assert status == 200 and 'aria-label="고객 메뉴"' in html, path
        assert '/trade/logout' in html and '_csrf' in html, path
    assert smoke.request(customer, smoke.APP + '/trade/api/balances')[0] == 200
    assert smoke.request(customer, smoke.APP + '/admin')[0] == 403

    admin = smoke.admin_login()
    status, html = smoke.request(admin, smoke.APP + '/admin')
    assert status == 200 and '오늘의 운영을 확인하세요' in html
    assert '잔고 점검 상태' in html
    links = AdminMenu(html).links
    assert '/admin/orders' in links and '/admin/withdrawals' in links
    for path in links:
        assert path.startswith('/admin'), 'Unexpected menu destination'
        status, _ = smoke.request(admin, smoke.APP + path)
        assert status == 200, f'{path}: HTTP {status}'
    print(f'PASS: guest and 4 customer screens, balances, admin access denied; {len(links)} admin menus')
    print('No orders, withdrawals, OTP settings or admin actions were changed.')


if __name__ == '__main__':
    main()
