"""로컬 로그인 안내·테마·계정 전환을 확인합니다. 주문이나 자산은 변경하지 않습니다."""
import smoke
from html.parser import HTMLParser
from urllib.parse import urljoin


class AccountSwitch(HTMLParser):
    def __init__(self, html):
        super().__init__()
        self.url = None
        self.feed(html)

    def handle_starttag(self, tag, attributes):
        attributes = dict(attributes)
        if tag == 'a' and attributes.get('id') == 'reset-login':
            self.url = attributes.get('href')


def sign_in(client, role, username, title):
    status, html = smoke.request(client, smoke.APP + '/oauth2/authorization/' + role)
    assert status == 200 and ('고객 전용' if role == 'customer' else '관리자 전용') in html
    # 인증 서버에 이전 계정이 남아 있으면 화면의 '계정 변경' 링크를 이용합니다.
    switch = AccountSwitch(html)
    if switch.url:
        switch_url = urljoin(smoke.ISSUER + '/', switch.url)
        assert switch_url.startswith(smoke.ISSUER + '/'), 'Unexpected account switch URL'
        status, html = smoke.request(client, switch_url)
    assert status == 200 and title in html, 'Login title does not identify the account type'
    login = next(form for form in smoke.Forms(html).forms if 'username' in form['inputs'])
    assert login['action'].startswith(smoke.ISSUER + '/'), 'Unexpected authentication server'
    login['inputs'].update(username=username, password=smoke.ACCESS[username])
    return smoke.request(client, login['action'], data=login['inputs'], form=True)


def main():
    client = smoke.browser()
    for path, title, destination in [
        ('/trade/login', '고객 전용', '/oauth2/authorization/customer'),
        ('/admin/login', '관리자 로그인', '/oauth2/authorization/admin'),
    ]:
        status, html = smoke.request(client, smoke.APP + path)
        assert status == 200 and title in html and destination in html
    status, html = smoke.request(client, smoke.APP + '/trade/login?error')
    assert status == 200 and '로그인을 완료하지 못했습니다' in html

    status, html = sign_in(client, 'customer', 'buyer', '고객 계정으로 로그인')
    assert status == 200 and 'data-authenticated="true"' in html
    assert smoke.request(client, smoke.APP + '/admin')[0] == 403
    # 같은 브라우저의 고객 SSO로 자동 진입하지 않고 관리자 로그인 폼이 나와야 합니다.
    status, html = sign_in(client, 'admin', 'operator', '관리자 계정으로 로그인')
    assert status == 200 and '개발 운영자' in html
    status, html = sign_in(client, 'customer', 'buyer', '고객 계정으로 로그인')
    assert status == 200 and 'data-authenticated="true"' in html
    print('PASS: separate entry pages, themed forms, customer -> admin -> customer login')
    print('PASS: customer admin access denied; login error guidance visible')


if __name__ == '__main__':
    main()
