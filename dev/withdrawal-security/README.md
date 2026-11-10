# 출금 주소·OTP 개발 실습

JDK25와 Docker, 기존 로컬 인증 환경을 사용합니다. 추가 오픈소스 설치는 없습니다.

1. 소스 루트에서 `python3 dev/withdrawal-security/configure.py` 실행: Git 제외 경로 dev/runtime/withdrawal-security.env에 키를 한 번 생성합니다. 키 값은 출력하지 않고 기존 파일을 덮어쓰지 않습니다.
2. 기존 앱을 정상 종료한 뒤 `dev/start.sh` 시작. IntelliJ는 같은 환경 변수 값을 실행 설정에 넣습니다.
3. https://localhost:18443/trade/security 에서 다시 로그인 → OTP설정 → 코드 확인 → 다음 코드로 주소 등록 → 사용 가능 시각 이후 출금.
4. 중지는 기존 Ctrl+C 절차입니다. 단순히 기능을 끄면 주소 검사가 사라지므로 운영 복구 수단으로 사용하지 않습니다.

`python3 dev/withdrawal-security/verify.py`는 별도 PostgreSQL18.1에서 새 기능과 기존 출금·준법 검증을 수행하고 생성한 컨테이너만 제거합니다. `./gradlew test bootJar`는 표준 OTP 벡터와 빌드를 확인합니다.

기본 주소 대기는24시간입니다. WITHDRAWAL_ADDRESS_WAIT_SECONDS를 폐쇄 로컬 시험에서60으로 선택할 수 있지만 이미 등록한 주소의 시각은 바뀌지 않습니다. 키를 삭제·변경하면 기존 OTP를 복호화할 수 없으므로 별도 안전한 백업이 필요합니다. 휴대전화 분실 시 우회·자동 재설정 기능은 없습니다.

설명/교육: 문서 저장소 development/performance-ha/withdrawal-address-security.md, learning/modules/withdrawalsecurity.md.
