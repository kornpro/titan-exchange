# 한 명령으로 개발 환경 실행하기

서비스를 PC에 하나씩 설치하지 않습니다. Docker가 정해진 버전의 이미지를 내려받고 컨테이너를 만듭니다.
거래 앱과 분석 작업자는 PC의 Java로 실행하므로 IntelliJ에서도 같은 코드를 디버깅할 수 있습니다.

## 처음 한 번

Docker Desktop(실행 상태), JDK 25, Python 3, OpenSSL, curl이 필요합니다.
Gradle은 프로젝트의 Wrapper가 다운로드합니다. 별도 Gradle 설치는 필요 없습니다.
호스트 도구 설치 방법은 문서 저장소 development/environment/01-install.md를 봅니다.
이 스크립트가 Docker Desktop/JDK를 몰래 설치하거나 OS 인증서 신뢰 설정을 변경하지는 않습니다.
JAVA_HOME이 없으면 macOS에 등록된 JDK 25를 찾습니다. 찾지 못하면 설치한 JDK 25 경로를 JAVA_HOME으로 지정하세요.
전체 구성은 Docker에 최소 12GB 메모리를 배정해야 합니다. 다른 컨테이너를 많이 쓰면 더 필요합니다.

## 매일 쓰는 명령

저장소 최상위에서 실행합니다.

```sh
./dev/env.sh doctor
./dev/env.sh up --profile full
```

처음에는 이미지 다운로드와 빌드로 시간이 걸립니다. 터미널의 '개발 환경 준비 완료'를 기다립니다.
명령은 계속 실행된 상태로 유지됩니다. 터미널을 닫으면 개발 앱도 종료됩니다.

- 거래 화면: https://localhost:18443/trade
- 고객 로그인: https://localhost:18443/oauth2/authorization/customer
- 관리자: https://localhost:18443/admin
- 분석: https://localhost:18443/admin/analytics
- Kibana: http://localhost:15601/app/discover
- 개발 계정 비밀번호: dev/runtime/access.json (공유하거나 커밋하지 않음)

브라우저의 개발용 자체 서명 인증서 안내는 기존 환경 문서의 인증서 절차를 따릅니다.

## 기능 선택

```sh
./dev/env.sh up                         # 기본: DB, 인증 서버, 거래 앱, 알림 수신기
./dev/env.sh up --with redis,kafka      # 기본 + 캐시 + 주문 결과 메시지
./dev/env.sh up --with logs            # 기본 + 전체 로그 시스템
./dev/env.sh up --with analytics       # 기본 + Kafka, ClickHouse, 분석 작업자
./dev/env.sh up --profile full         # 위 기능 모두
./dev/env.sh up --profile full --dry-run  # 실제 실행 없이 순서만 확인
```

full은 위의 일반 개발 구성 전체를 뜻합니다. Bitcoin regtest, Rust 비교 빌드, HA 다중 인스턴스와 은행/VASP 모의 실습은 별도 시나리오입니다. 운영 자산 연결은 포함하지 않습니다.
일반 실행에서 임의로 입출금 규칙이나 지갑을 생성하지 않습니다. 각 시나리오의 기존 안내를 따릅니다.

## IntelliJ에서 앱만 직접 실행하려면

```sh
./dev/env.sh infra --profile full
```

컨테이너와 분석 스키마·토픽만 준비합니다. 앱과 streams/sink 프로세스는 시작하지 않습니다.
IntelliJ의 환경변수와 분석 작업자 실행은 기존 문서대로 지정해야 합니다. 자동 연결까지 원하면 up을 사용합니다.

## 상태·로그·종료

다른 터미널에서:

```sh
./dev/env.sh status --profile full
./dev/env.sh logs --profile full
```

status는 컨테이너 상태를 보여줍니다. 앱 준비 여부는 https://localhost:18443/actuator/health/readiness로 확인합니다.
앱 로그는 dev/runtime/app.log, 분석 작업자 로그는 dev/runtime/analytics-logs/에 있습니다.
logs는 선택한 컨테이너별 최근 80줄입니다. 비밀이나 개인정보가 없는지 확인한 뒤 공유하세요.

종료 순서:
1. up을 실행한 터미널에서 Ctrl+C: 그 명령이 만든 앱·분석 작업자만 종료합니다.
2. ./dev/env.sh stop --profile full: 개발 컨테이너를 중지합니다. 볼륨은 삭제하지 않습니다.
3. 다음에 같은 up 명령으로 시작합니다. 기존 비밀번호·DB·Kafka·ClickHouse 데이터는 유지됩니다.

기존 앱이 18443/18445 포트를 사용하면 새 실행은 중단합니다. 기존 프로세스를 임의로 죽이거나 실행 중인 JAR를 덮어쓰지 않습니다.
전체 자동 재시작/백그라운드 서비스 관리 명령은 제공하지 않습니다. 위 종료·시작 순서를 사용합니다.

## 분석 설정은 왜 보존하나요?

고객을 분석용 가명으로 바꾸는 키가 매번 바뀌면 같은 고객을 다른 사람으로 보게 됩니다.
처음 실행 때 로컬 비밀번호와 가명 키를 dev/runtime/environment-secrets.json에 생성하고 이후 재사용합니다.
이 파일은 Git에서 제외되며 생성 권한은 소유자만 읽고 쓸 수 있는 600입니다.
이미 직접 만든 ClickHouse가 있다면 첫 실행 전에 기존 ANALYTICS_PASSWORD와 ANALYTICS_SUBJECT_KEY를 환경변수로 전달하세요. 기존 비밀번호를 알 수 없다고 볼륨을 지우면 안 됩니다.

up에서 분석 선택 시 DB의 앞으로 발생하는 업무 수집을 켭니다. 기본 구성으로 시작하면 해당 수집을 끕니다.
이미 저장된 과거 거래를 자동으로 복사하지 않습니다. infra만 실행하면 업무 수집 스위치는 바꾸지 않습니다.
작업자 하나가 종료되면 함께 실행한 앱도 정상 종료를 요청합니다. 저장소 장애를 정상 실행처럼 숨기지 않습니다.
인프라 준비 도중 실패해도 기존 볼륨이나 이미 준비된 컨테이너를 지우지 않습니다. 원인을 해결하고 같은 명령을 다시 실행하세요.

## 현재 구현의 한계

Docker/JDK 등 호스트 필수 도구의 설치는 최초 1회 필요합니다. 컨테이너 안 서비스는 개별 수동 설치가 필요 없습니다.
인증서 만료, 포트 충돌, 잘못된 비밀번호는 원인을 알려주고 중단합니다. 인증서 자동 갱신은 기존 수동 절차를 따릅니다.
로컬 full 구성이 실제 운영 고가용성, 보안 또는 처리량을 보장하지 않습니다.
