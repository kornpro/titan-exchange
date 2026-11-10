#!/usr/bin/env python3
"""로컬 전용 암호화 키를 한 번 만들고 보존합니다. 키 값은 출력하지 않습니다."""
import base64
import os
from pathlib import Path
import secrets

ROOT = Path(__file__).resolve().parents[2]


def prepare(target):
    target.parent.mkdir(parents=True, exist_ok=True)
    try:
        descriptor = os.open(target, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except FileExistsError:
        # 기존 키를 바꾸면 등록된 OTP 비밀을 복호화할 수 없습니다.
        print("기존 주소 보안 설정을 유지합니다. 키를 새로 만들지 않았습니다.")
        return
    with os.fdopen(descriptor, "w") as output:
        key = base64.b64encode(secrets.token_bytes(32)).decode("ascii")
        output.write("export WITHDRAWAL_SECURITY_ENABLED=true\n")
        output.write("export WITHDRAWAL_ADDRESS_WAIT_SECONDS=86400\n")
        output.write("export WITHDRAWAL_SECURITY_KEY='" + key + "'\n")
    print("로컬 주소 보안 설정 생성 완료. 다음 dev/start.sh 실행부터 적용됩니다.")
    print("설정 파일은 백업하되 Git·채팅에 공유하지 마세요. 기존 실행 중 앱은 변경하지 않았습니다.")


if __name__ == "__main__":
    prepare(ROOT / "dev/runtime/withdrawal-security.env")
