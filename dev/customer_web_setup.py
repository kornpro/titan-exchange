"""기존 로컬 Keycloak realm을 보존하며 고객 클라이언트 또는 로그인 테마를 준비합니다.

개발 인증 서버를 잠시 중단합니다. 임시 관리자 계정은 작업 직후 제거합니다.
새 개발 환경은 prepare.py가 생성한 realm에 이미 고객 클라이언트가 포함됩니다.
--login-theme-only는 고객·관리자 클라이언트의 테마 속성만 변경합니다.
"""
import json
import argparse
import os
from pathlib import Path
import secrets
import ssl
import subprocess
import time
import urllib.parse
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
RUNTIME = ROOT / 'dev/runtime'
DOCKER = '/usr/local/bin/docker'
SERVER = 'https://localhost:18444'
CONTAINER = 'titan-demo-keycloak-1'

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--login-theme-only', action='store_true',
                        help='기존 계정·클라이언트를 유지하고 고객·관리자 로그인 테마만 적용')
    args = parser.parse_args()
    subprocess.run(['python3', str(ROOT / 'dev/prepare.py')], check=True)
    realm = json.loads((RUNTIME / 'titan-demo-realm.json').read_text())
    customer = next(c for c in realm['clients'] if c['clientId'] == 'titan-customer')
    context = ssl.create_default_context(cafile=str(RUNTIME / 'certs/localhost.crt'))
    username = 'titan-setup-' + secrets.token_hex(6)
    password = secrets.token_urlsafe(32)
    env = os.environ.copy()
    env['TEMP_ADMIN_PASSWORD'] = password
    def docker(*args):
        result = subprocess.run([DOCKER, *args], env=env, text=True, capture_output=True)
        if result.returncode:
            raise RuntimeError('개발 인증 서버 설정 실패: ' + result.stderr[-500:])
    def api(path, method='GET', body=None, token=None, form=False):
        data = None if body is None else (urllib.parse.urlencode(body) if form else json.dumps(body)).encode()
        headers = {'Content-Type': 'application/x-www-form-urlencoded' if form else 'application/json'}
        if token: headers['Authorization'] = 'Bearer ' + token
        req = urllib.request.Request(SERVER+path, data=data, headers=headers, method=method)
        with urllib.request.urlopen(req, context=context, timeout=10) as response:
            content=response.read()
            return json.loads(content) if content else None
    cleanup_path = RUNTIME / 'customer-setup-admins.json'
    cleanup_users = json.loads(cleanup_path.read_text()) if cleanup_path.exists() else []
    cleanup_users.append(username)
    cleanup_path.write_text(json.dumps(cleanup_users))
    docker('stop', CONTAINER)
    try:
        docker('run','--rm','--volumes-from',CONTAINER,'-e','TEMP_ADMIN_PASSWORD',
               'quay.io/keycloak/keycloak:26.8.0','bootstrap-admin','user','--username',username,
               '--password:env','TEMP_ADMIN_PASSWORD','--no-prompt','--db=dev-file')
    finally:
        docker('start',CONTAINER)
    for _ in range(90):
        try:
            api('/realms/titan-demo/.well-known/openid-configuration'); break
        except Exception: time.sleep(1)
    token=api('/realms/master/protocol/openid-connect/token','POST',
              {'client_id':'admin-cli','grant_type':'password','username':username,'password':password}, form=True)['access_token']
    try:
        if args.login_theme_only:
            # 전체 클라이언트 설정을 덮어쓰지 않고 화면 테마 속성만 바꿉니다.
            base = '/admin/realms/titan-demo/clients'
            for client_id in ('titan-customer', 'titan-admin'):
                clients = api(base + '?clientId=' + client_id, token=token)
                if len(clients) != 1:
                    raise RuntimeError('로그인 클라이언트를 찾지 못했습니다: ' + client_id)
                client = clients[0]
                attributes = dict(client.get('attributes') or {})
                attributes['login_theme'] = client_id
                api(base + '/' + client['id'], 'PUT', {'attributes': attributes}, token)
            print('고객·관리자 로그인 테마 적용 완료. 기존 계정과 권한은 유지했습니다.')
            return
        scope_path='/admin/realms/titan-demo/client-scopes'
        existing_scopes={s['name'] for s in api(scope_path,token=token)}
        for scope in realm['clientScopes']:
            if scope['name'] not in existing_scopes:
                api(scope_path,'POST',scope,token)
        base='/admin/realms/titan-demo/clients'
        clients=api(base+'?clientId=titan-customer',token=token)
        if clients: api(base+'/'+clients[0]['id'],'PUT',customer,token)
        else: api(base,'POST',customer,token)
        # 기존 클라이언트 수정의 defaultClientScopes 필드는 연결을 갱신하지 않습니다.
        # 전용 scope 연결 API로 새 권한을 명시적으로 추가합니다.
        client=api(base+'?clientId=titan-customer',token=token)[0]
        available={scope['name']:scope['id'] for scope in api(scope_path,token=token)}
        for scope_name in customer['defaultClientScopes']:
            api(base+'/'+client['id']+'/default-client-scopes/'+available[scope_name], 'PUT', token=token)
        print('고객 로그인 클라이언트 설정 완료. 기존 realm과 계정은 유지했습니다.')
    finally:
        for cleanup_user in cleanup_users:
            if not cleanup_user.startswith('titan-setup-'):
                raise RuntimeError('예상하지 못한 임시 계정 이름입니다.')
            users=api('/admin/realms/master/users?exact=true&username='+urllib.parse.quote(cleanup_user),token=token)
            for user in users: api('/admin/realms/master/users/'+user['id'],'DELETE',token=token)
        cleanup_path.unlink(missing_ok=True)
        print('임시 관리자 계정 제거 완료.')

if __name__ == '__main__':
    main()
