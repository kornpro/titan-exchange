#!/usr/bin/env python3
"""현재 프로세스의 환경 변수만 검사합니다. 서버 시작·네트워크 요청은 하지 않습니다."""
import json
import os
import re
import sys
from ipaddress import IPv6Address
from urllib.parse import parse_qsl, urlsplit
from uuid import UUID

FLAGS = (
    "CUSTOMER_API_ENABLED", "ADMIN_ENABLED", "TRADING_ENGINE_ENABLED",
    "OUTBOX_ENABLED", "OPERATIONAL_ALERTS_ENABLED", "RECONCILIATION_ENABLED",
    "TRANSFER_RECONCILIATION_ENABLED", "DEPOSIT_SIMULATOR_ENABLED",
    "WITHDRAWAL_SIMULATOR_ENABLED",
)
PLACEHOLDERS = {"미정", "todo", "tbd", "changeme", "change-me", "<required>"}


def valid_address(value, scheme, issuer=False):
    # 파서가 공백을 제거하기 전에 거절합니다. 예외 원문에는 입력값이 담길 수 있습니다.
    if re.search(r"\s|[\\]", value) or re.search(r"%(?![0-9a-fA-F]{2})", value):
        return False
    try:
        address = urlsplit(value)
        port = address.port
        if (address.scheme != scheme or not address.hostname
                or address.username is not None or address.password is not None
                or "#" in value or (port is not None and not 1 <= port <= 65535)
                or address.netloc.endswith(":")):
            return False
        host = address.hostname
        if ":" in host:
            IPv6Address(host)
        else:
            labels = host.rstrip(".").split(".")
            if len(host) > 253 or any(not re.fullmatch(
                    r"[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?", label)
                    for label in labels):
                return False
        if issuer and "?" in value:
            return False
        return True
    except ValueError:
        return False


def check_settings(env):
    errors = []

    def fail(name, reason):
        # name과 reason은 코드에 정의한 문자열만 사용합니다. 값은 절대로 출력하지 않습니다.
        errors.append({"setting": name, "reason": reason})

    def required(name):
        value = env.get(name, "")
        if not value.strip() or value.strip().lower() in PLACEHOLDERS:
            fail(name, "필수 설정이 없거나 미정입니다.")
            return ""
        return value

    def https(name, issuer=False):
        value = required(name)
        if value and not valid_address(value, "https", issuer):
            fail(name, "HTTPS 호스트·포트 형식이 잘못됐습니다. 사용자 정보·fragment, issuer query는 허용하지 않습니다.")

    def number(name, default, minimum, maximum):
        value = env.get(name, str(default))
        if not re.fullmatch(r"[0-9]{1,10}", value) or not minimum <= int(value) <= maximum:
            fail(name, f"정수 {minimum}~{maximum} 범위가 필요합니다.")

    enabled = {}
    for name in FLAGS:
        value = env.get(name, "")
        if value not in ("true", "false"):
            fail(name, "true 또는 false를 명시해야 합니다.")
        enabled[name] = value == "true"

    for name in ("DEPOSIT_SIMULATOR_ENABLED", "WITHDRAWAL_SIMULATOR_ENABLED"):
        if enabled[name]:
            fail(name, "스테이징 연결 검사에서는 모의 입출금을 비활성화해야 합니다.")

    # 다른 Spring 환경 변수로 위 설정을 덮어쓰는 실행 방식은 이 도구의 계약 밖입니다.
    if any(name.startswith("SPRING_") or
           (name.startswith("TITAN_") and name != "TITAN_TRADING_FEE_ACCOUNT_ID")
           for name in env):
        fail("CONFIGURATION_SOURCE", "SPRING_* 및 별도 TITAN_* 덮어쓰기는 지원하지 않습니다.")

    required("DB_USER")
    required("DB_PASSWORD")
    jdbc = required("DB_URL")
    if jdbc:
        url = jdbc.removeprefix("jdbc:")
        valid = jdbc.startswith("jdbc:postgresql://") and valid_address(url, "postgresql")
        if valid:
            address = urlsplit(url)
            options = parse_qsl(address.query, keep_blank_values=True)
            valid = (address.path not in ("", "/") and "," not in address.netloc
                     and len([key for key, _ in options if key == "sslmode"]) == 1
                     and ("sslmode", "verify-full") in options
                     and all(key in ("sslmode", "sslrootcert") for key, _ in options))
        if not valid:
            fail("DB_URL", "단일 호스트 PostgreSQL JDBC URL·DB 이름·sslmode=verify-full이 필요합니다. 허용 query는 sslmode·sslrootcert입니다.")

    required("SERVER_ADDRESS")
    if required("SERVER_PORT"):
        number("SERVER_PORT", 8080, 1, 65535)

    if enabled["CUSTOMER_API_ENABLED"]:
        https("JWT_ISSUER", issuer=True)
        https("JWT_JWK_SET_URI")
        required("JWT_AUDIENCE")
    if enabled["ADMIN_ENABLED"]:
        https("ADMIN_OIDC_ISSUER", issuer=True)
        required("ADMIN_OIDC_CLIENT_ID")
        required("ADMIN_OIDC_CLIENT_SECRET")
    if enabled["TRADING_ENGINE_ENABLED"]:
        fee = required("TITAN_TRADING_FEE_ACCOUNT_ID")
        if fee:
            try:
                if str(UUID(fee)) != fee.lower():
                    raise ValueError()
            except ValueError:
                fail("TITAN_TRADING_FEE_ACCOUNT_ID", "하이픈으로 구분한 UUID가 필요합니다.")
        number("TRADING_QUEUE_CAPACITY", 1000, 1, 2147483647)
        number("TRADING_RESPONSE_WAIT_MILLIS", 2000, 1, 2147483647)
    if enabled["OUTBOX_ENABLED"]:
        https("OUTBOX_ORDER_RESULT_URL")
        required("OUTBOX_BEARER_TOKEN")
        number("OUTBOX_WORKERS", 2, 1, 8)
    if enabled["OPERATIONAL_ALERTS_ENABLED"]:
        https("OPERATIONAL_ALERTS_URL")
        required("OPERATIONAL_ALERTS_BEARER_TOKEN")
        number("RECONCILIATION_STALE_SECONDS", 300, 60, 2147483647)
    if enabled["RECONCILIATION_ENABLED"]:
        number("RECONCILIATION_INTERVAL_SECONDS", 3600, 60, 2147483647)
        number("RECONCILIATION_ITEMS_PER_TICK", 50, 1, 1000)

    return {
        "settings_status": "FAIL" if errors else "PASS",
        "scope": "PROCESS_ENVIRONMENT_ONLY",
        "connection_status": "NOT_TESTED",
        "deployment_approval": "NOT_ASSESSED",
        "errors": errors,
    }


def main():
    if len(sys.argv) != 1:
        # 잘못 넘긴 인수에도 비밀값이 있을 수 있으므로 argparse의 원문 출력을 쓰지 않습니다.
        print("인수는 지원하지 않습니다. 설정은 환경 변수로 전달하세요.", file=sys.stderr)
        return 2
    result = check_settings(os.environ)
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0 if result["settings_status"] == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main())
