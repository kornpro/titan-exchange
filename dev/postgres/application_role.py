"""로컬 앱용 제한 계정을 준비합니다. migration 관리자 암호와 분리하고 비밀은 출력하지 않습니다."""
import json
import os
from pathlib import Path
import secrets
import shlex
import subprocess

ROOT = Path(__file__).resolve().parents[2]
RUNTIME = ROOT / 'dev/runtime'
secret = RUNTIME / 'postgres-app.json'
if secret.exists():
    password = json.loads(secret.read_text())['password']
else:
    password = secrets.token_hex(32)
    with secret.open('x') as output:
        os.chmod(secret, 0o600)
        json.dump({'password': password}, output)
# SQL 문자열은 stdin으로만 전달하며 명령행/로그로 출력하지 않습니다.
quoted = "'" + password.replace("'", "''") + "'"
statement = """
BEGIN;
SELECT 'CREATE ROLE titan_local_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname='titan_local_app') \gexec
ALTER ROLE titan_local_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS NOINHERIT PASSWORD """ + quoted + """;
GRANT CONNECT ON DATABASE titan_demo TO titan_local_app;
GRANT USAGE ON SCHEMA exchange TO titan_local_app;
GRANT SELECT,INSERT,UPDATE,DELETE ON ALL TABLES IN SCHEMA exchange TO titan_local_app;
GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA exchange TO titan_local_app;
\\set app_role titan_local_app
""" + (ROOT / 'db/operations/restrict_reference_writes.sql').read_text() + '\nCOMMIT;\n'
result = subprocess.run(['./dev/services.sh','exec','-T','postgres','psql','-U','titan_demo',
                         '-d','titan_demo','-v','ON_ERROR_STOP=1'],cwd=ROOT,input=statement,
                        text=True,capture_output=True)
if result.returncode:
    # psql의 원인을 보여 주되 생성한 암호가 오류 문장에 포함되어도 숨깁니다.
    reason = result.stderr.replace(password, '[REDACTED]')
    raise SystemExit('앱 DB 권한 준비 실패:\n' + reason)
with (RUNTIME / 'postgres-app.env').open('w') as output:
    os.chmod(output.name, 0o600)
    output.write('export DB_USER=titan_local_app\nexport DB_PASSWORD=' + shlex.quote(password) + '\n')
print('앱용 DB 역할 준비 완료: 관리 권한·참조 대상 삭제·참조 식별자 변경 제한')
