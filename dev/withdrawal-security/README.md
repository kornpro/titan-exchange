# 출금 주소·OTP 개발 실습

JDK25와 Docker, 기존 로컬 인증 환경을 사용합니다. 추가 오픈소스 설치는 없습니다.

1. 소스 루트에서 `python3 dev/withdrawal-security/configure.py` 실행: Git 제외 경로 dev/runtime/withdrawal-security.env에 키를 한 번 생성합니다. 키 값은 출력하지 않고 기존 파일을 덮어쓰지 않습니다.
2. 기존 앱을 정상 종료한 뒤 `dev/start.sh` 시작. IntelliJ는 같은 환경 변수 값을 실행 설정에 넣습니다.
3. https://localhost:18443/trade/security 에서 다시 로그인 → OTP설정 → 코드 확인 → 다음 코드로 주소 등록 → 사용 가능 시각 이후 출금.
4. 중지는 기존 Ctrl+C 절차입니다. 단순히 기능을 끄면 주소 검사가 사라지므로 운영 복구 수단으로 사용하지 않습니다.

`python3 dev/withdrawal-security/verify.py`는 별도 PostgreSQL18.1에서 새 기능과 기존 출금·준법 검증을 수행하고 생성한 컨테이너만 제거합니다. `./gradlew test bootJar`는 표준 OTP 벡터와 빌드를 확인합니다.

기본 주소 대기는24시간입니다. WITHDRAWAL_ADDRESS_WAIT_SECONDS를 폐쇄 로컬 시험에서60으로 선택할 수 있지만 이미 등록한 주소의 시각은 바뀌지 않습니다. 키를 삭제·변경하면 기존 OTP를 복호화할 수 없으므로 별도 안전한 백업이 필요합니다. 휴대전화 분실 시 우회·자동 재설정 기능은 없습니다.

설명/교육: 문서 저장소 development/performance-ha/withdrawal-address-security.md, learning/modules/withdrawalsecurity.md.

## 실제 실행 앱에서 확인하기

기존 인증 서버를 쓰면 먼저 `python3 dev/customer_web_setup.py`를 실행합니다. 고객 로그인 설정에 `auth_time`(실제로 비밀번호 인증을 한 시각)을 전달하는 매퍼가 추가됩니다. 인증 서버는 잠시 재시작되며 기존 계정과 DB는 유지됩니다. 새 환경은 `prepare.py`에 이미 포함됩니다. 설정 후에는 다시 로그인하세요. 오래된 세션이나 인증 시각이 없는 세션으로 OTP를 등록하지 않습니다.

앱을 켠 상태에서 `python3 dev/withdrawal-security/live_smoke.py`를 실행하면 로컬 모의 seller 계정으로 실제 HTTPS 로그인 → OTP 등록 확인 → 잘못된 여섯 자리 번호 거절 → 주소 등록 → 같은 번호 재사용 거절 → 24시간 대기 중 출금 거절 → 다음 번호로 시험 주소 삭제를 확인합니다. 번호가 바뀔 때까지 잠깐 기다리므로 약1분 걸립니다.

seller의 OTP 등록은 유지됩니다. 검증용 설정 키는 Git 제외 `dev/runtime/seller-otp-smoke-secret.json`에 권한600으로 보관하고 출력하지 않습니다. 이 파일을 잃어버리면 검증 스크립트는 기존 OTP를 자동 초기화하지 않습니다. 테스트 주소만 삭제하며 실제 자산은 전송하지 않습니다. 결과는 `dev/runtime/withdrawal-security-live-smoke.json`입니다. 휴대전화 인증 앱을 직접 조작한 검증과는 구분합니다. 직접 체험은 별도 buyer 모의 계정으로 하세요.

보안 화면 로그인 연결만 확인하려면 `python3 dev/withdrawal-security/login_smoke.py`를 실행합니다. 미로그인 보안 화면은 고객 로그인으로 안내하고 로그인 후 보안 화면으로 돌아옵니다. JSON API는 계속401입니다. OTP 등록과 자산 변경은 하지 않습니다.
