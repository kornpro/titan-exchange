"""개발 전용 비밀과 Keycloak realm을 한 번 생성합니다. 기존 설정은 덮어쓰지 않습니다."""
import json
import os
from pathlib import Path
import secrets
import shlex

os.umask(0o077)
runtime = Path(__file__).resolve().parent / "runtime"
runtime.mkdir(exist_ok=True)
access_path = runtime / "access.json"
if access_path.exists():
    access = json.loads(access_path.read_text())
else:
    access = {key: secrets.token_hex(24) for key in
              ["database", "admin_client", "receiver", "buyer", "seller", "operator"]}
    access_path.write_text(json.dumps(access, indent=2) + "\n")

if "customer_client" not in access:
    access["customer_client"] = secrets.token_hex(24)
    access_path.write_text(json.dumps(access, indent=2) + "\n")

issuer = "https://localhost:18444/realms/titan-demo"
users = []
for name, subject in [("buyer", 1), ("seller", 2), ("operator", 3)]:
    users.append({"id": f"10000000-0000-0000-0000-{subject:012d}", "username": name,
                  "enabled": True, "emailVerified": True,
                  "firstName": name, "lastName": "Demo", "email": name + "@example.test",
                  "credentials": [{"type": "password", "value": access[name], "temporary": False}]})
scopes = [{"name": name, "protocol": "openid-connect", "attributes": {"include.in.token.scope": "true"}}
          for name in ["orders:read", "orders:write", "balances:read", "withdrawals:read", "withdrawals:write", "deposits:read", "deposits:write"]]
realm = {
    "realm": "titan-demo", "enabled": True, "sslRequired": "all", "registrationAllowed": False,
    "resetPasswordAllowed": False, "accessTokenLifespan": 300,
    "users": users, "clientScopes": scopes,
    "clients": [
        {"clientId": "titan-admin", "secret": access["admin_client"], "enabled": True,
         "attributes": {"login_theme": "titan-admin"},
         "protocol": "openid-connect", "publicClient": False, "standardFlowEnabled": True,
         "directAccessGrantsEnabled": False,
         "redirectUris": ["https://localhost:18443/login/oauth2/code/admin"],
         "webOrigins": ["https://localhost:18443"]},
        {"clientId": "titan-customer", "secret": access["customer_client"], "enabled": True,
         "attributes": {"login_theme": "titan-customer"},
         "protocol": "openid-connect", "publicClient": False, "standardFlowEnabled": True,
         "directAccessGrantsEnabled": False,
         "redirectUris": ["https://localhost:18443/login/oauth2/code/customer"],
         "webOrigins": ["https://localhost:18443"],
         "defaultClientScopes": [s["name"] for s in scopes],
         "protocolMappers": [{"name": "subject", "protocol": "openid-connect",
             "protocolMapper": "oidc-sub-mapper", "config": {"access.token.claim": "true"}},
             # 실제 비밀번호 인증 시각을 전달합니다. 토큰 발급 시각(iat)으로 대신하지 않습니다.
             {"name": "auth-time", "protocol": "openid-connect",
              "protocolMapper": "oidc-usersessionmodel-note-mapper",
              "config": {"user.session.note": "AUTH_TIME", "claim.name": "auth_time",
                         "jsonType.label": "long", "id.token.claim": "true",
                         "access.token.claim": "false", "userinfo.token.claim": "false"}},
             {"name": "titan-audience", "protocol": "openid-connect",
              "protocolMapper": "oidc-audience-mapper", "config": {"included.custom.audience": "titan-api",
              "access.token.claim": "true", "id.token.claim": "false"}}]},
        # Password grant는 개발 스크립트 전용입니다. 운영 고객 로그인 설계와 분리합니다.
        {"clientId": "titan-demo-cli", "enabled": True, "protocol": "openid-connect",
         "publicClient": True, "standardFlowEnabled": False, "directAccessGrantsEnabled": True,
         "defaultClientScopes": [s["name"] for s in scopes],
         "protocolMappers": [{"name": "subject", "protocol": "openid-connect",
                               "protocolMapper": "oidc-sub-mapper", "config": {"access.token.claim": "true"}},
                             {"name": "titan-audience", "protocol": "openid-connect",
                               "protocolMapper": "oidc-audience-mapper",
                               "config": {"included.custom.audience": "titan-api",
                                          "access.token.claim": "true", "id.token.claim": "false"}}]}
    ]}
(runtime / "titan-demo-realm.json").write_text(json.dumps(realm, indent=2) + "\n")
(runtime / "compose.env").write_text("DEMO_DB_PASSWORD=" + access["database"] + "\n")
settings = {
    "DB_URL": "jdbc:postgresql://127.0.0.1:55439/titan_demo", "DB_USER": "titan_demo",
    "DB_PASSWORD": access["database"], "SERVER_PORT": "18443", "SERVER_ADDRESS": "127.0.0.1",
    "SPRING_SSL_BUNDLE_JKS_DEMO_KEYSTORE_LOCATION": "file:" + str(runtime / "certs/server.p12"),
    "SPRING_SSL_BUNDLE_JKS_DEMO_KEYSTORE_PASSWORD": "local-demo-only",
    "SERVER_SSL_BUNDLE": "demo", "SERVER_SSL_ENABLED": "true",
    "ADMIN_ENABLED": "true", "ADMIN_OIDC_ISSUER": issuer,
    "ADMIN_OIDC_CLIENT_ID": "titan-admin", "ADMIN_OIDC_CLIENT_SECRET": access["admin_client"],
    "CUSTOMER_WEB_ENABLED": "true", "CUSTOMER_WEB_ISSUER": issuer,
    "CUSTOMER_WEB_CLIENT_ID": "titan-customer", "CUSTOMER_WEB_CLIENT_SECRET": access["customer_client"],
    "CUSTOMER_API_ENABLED": "true", "JWT_ISSUER": issuer,
    "JWT_JWK_SET_URI": issuer + "/protocol/openid-connect/certs", "JWT_AUDIENCE": "titan-api",
    "TRADING_ENGINE_ENABLED": "true", "TITAN_TRADING_FEE_ACCOUNT_ID": "00000000-0000-0000-0000-00000000000d",
    "OUTBOX_ENABLED": "true", "OUTBOX_ORDER_RESULT_URL": "https://localhost:18445/notifications",
    "OUTBOX_BEARER_TOKEN": access["receiver"],
}
# 값은 이 파일에서 생성한 값만 사용합니다. 외부 입력을 셸로 평가하지 않습니다.
(runtime / "app.env").write_text("\n".join(f"export {key}={shlex.quote(value)}" for key, value in settings.items()) + "\n")
print("개발 설정 준비 완료. 계정 비밀번호: dev/runtime/access.json (Git 제외)")
