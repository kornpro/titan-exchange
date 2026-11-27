"""로컬 로그인 안내. 비밀번호는 --password와 실제 터미널에서만 표시합니다."""
import argparse
import json
from pathlib import Path
import sys

USERS = {"buyer": "고객 (매수 실습)", "seller": "고객 (매도 실습)", "operator": "관리자"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--user", choices=USERS)
    parser.add_argument("--password", action="store_true", help="선택한 계정의 로컬 비밀번호 표시")
    args = parser.parse_args()
    if args.password and (not args.user or not sys.stdout.isatty()):
        parser.error("비밀번호는 --user를 지정하고 직접 연 터미널에서만 확인할 수 있습니다. 파일로 리다이렉트하지 마세요.")
    path = Path(__file__).resolve().parent / "runtime/access.json"
    if not path.exists():
        parser.error("아직 로컬 계정이 준비되지 않았습니다. dev/env.sh up을 먼저 실행하세요.")
    for user in ([args.user] if args.user else USERS):
        route = "admin" if user == "operator" else "customer"
        print(f"{USERS[user]} / 아이디: {user}")
        print(f"로그인: https://localhost:18443/oauth2/authorization/{route}")
        if args.password:
            access = json.loads(path.read_text())
            print("이 PC의 비밀번호: " + access[user])
    if not args.password:
        print("비밀번호 확인 예: python3 dev/accounts.py --user buyer --password")
    print("이 정보는 개발용입니다. 비밀번호를 Git이나 채팅에 올리지 마세요.")


if __name__ == "__main__":
    main()
