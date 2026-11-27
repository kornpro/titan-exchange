# 한 명령으로 개발 환경 실행하기

서비스를 PC에 하나씩 설치하지 않습니다. Docker가 정해진 버전의 이미지를 내려받고 컨테이너를 만듭니다.
거래 앱과 분석 작업자는 PC의 Java로 실행하므로 IntelliJ에서도 같은 코드를 디버깅할 수 있습니다.

## 처음 한 번

Docker Desktop(실행 상태), JDK 25, Python 3, OpenSSL, curl이 필요합니다.
Gradle은 프로젝트의 Wrapper가 다운로드합니다. 별도 Gradle 설치는 필요 없습니다.
호스트 도구 설치 방법은 문서 저장소 development/environment/01-install.md를 봅니다.
새 Mac의 기본 도구는 `bash dev/setup.sh --install --start`로 설치할 수 있습니다. `env.sh` 자체는 설치 대신 점검/실행을 맡습니다. OS 인증서 신뢰 설정은 직접 확인합니다. [처음 사용 안내](START-HERE.md)를 먼저 읽으세요.
JAVA_HOME, macOS 등록 JDK, Gradle이 설치한 JDK에서 Java 25를 자동 선택합니다. PC의 기본 Java가 17이어도 전역 설정을 바꾸지 않습니다. 설치된 JDK 25가 전혀 없으면 최초 설치가 필요합니다.
전체 구성은 Docker 엔진 가용 메모리 14GiB 이상이 필요하며 16GB 이상 배정을 권장합니다. 다른 컨테이너를 많이 쓰면 더 필요합니다.

## 매일 쓰는 명령

저장소 최상위에서 실행합니다.

```sh
./dev/env.sh doctor
./dev/env.sh up --profile full
```

처음에는 이미지 다운로드와 빌드로 시간이 걸립니다. 터미널의 '개발 환경 준비 완료'를 기다립니다.
준비가 끝나면 시작 명령은 종료되어 입력창이 돌아옵니다. 앱과 분석 작업자는 백그라운드에서 계속 실행되므로 터미널을 닫아도 종료되지 않습니다. 준비 중에 창을 닫아도 백그라운드 준비는 이어집니다.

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

status는 컨테이너, 이 실행기가 관리하는 앱·작업자, HTTPS 준비 상태를 함께 보여줍니다. 직접 확인할 주소는 https://localhost:18443/actuator/health/readiness입니다.
시작·빌드·감독 프로세스 로그는 dev/runtime/environment.log, 앱 로그는 dev/runtime/app.log, 분석 작업자 로그는 dev/runtime/analytics-logs/에 있습니다. 시작 실패 시 environment.log부터 확인하세요.
logs는 선택한 컨테이너별 최근 80줄입니다. 비밀이나 개인정보가 없는지 확인한 뒤 공유하세요.

종료 순서:
1. 다른 터미널에서 `./dev/env.sh stop --profile full`을 실행합니다.
2. 이 저장소의 앱·분석 작업자를 먼저 정상 종료한 뒤 선택한 컨테이너를 중지합니다. 볼륨은 삭제하지 않습니다.
3. 다음에 같은 up 명령으로 시작합니다. 기존 비밀번호·DB·Kafka·ClickHouse 데이터는 유지됩니다.

기존 앱이 18443/18445 포트를 사용하면 새 실행은 중단합니다. 기존 프로세스를 임의로 죽이거나 실행 중인 JAR를 덮어쓰지 않습니다.
시작 명령을 기다리는 도중 Ctrl+C를 눌러도 백그라운드 앱을 종료하지 않습니다. 앱을 끄려면 반드시 stop을 사용합니다. stop은 이 저장소의 접근 제한된 소켓으로 종료를 요청합니다. 임의 PID나 다른 프로젝트의 프로세스를 종료하지 않습니다. 같은 저장소에서 중복 실행하면 파일 잠금으로 차단합니다.
터미널과 분리된 감독 프로세스가 앱·작업자를 관리합니다. PC 부팅 시 자동 실행이나 프로세스 장애 시 자동 재시작을 제공하는 OS 서비스 등록은 아닙니다. 재시작은 stop 후 up입니다. 개별 실습용 ./dev/start.sh 직접 실행은 기존 전경 방식이며 Ctrl+C로 종료합니다.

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

macOS의 Docker/JDK 등 호스트 필수 도구는 `bash dev/setup.sh --install`로 최초 설치합니다. OS 승인·Docker 최초 안내·메모리 배정·브라우저 인증서 신뢰는 직접 확인합니다. Windows/Linux 최초 설치는 자동화·검증 범위에 포함하지 않습니다. 컨테이너 안 서비스는 개별 수동 설치가 필요 없습니다.
만료되거나 읽을 수 없는 개발 인증서는 기존 개인키를 보존하고 자동 갱신합니다. 앱 신뢰 저장소와 Keycloak 인증서도 맞춥니다. OS·브라우저의 전역 신뢰 설정은 변경하지 않습니다.
포트 충돌, 잘못된 비밀번호, Docker 무응답은 실패로 표시합니다. 오래 기다리기만 하지 않도록 외부 명령에 제한 시간을 둡니다.
로컬 full 구성이 실제 운영 고가용성, 보안 또는 처리량을 보장하지 않습니다.

## 실행 결과도 한 명령으로 확인

```sh
./dev/env.sh verify --profile full
```

앱 HTTPS 준비, 인증 서버, Redis, Kafka 토픽을 확인합니다. 분석에서는 가상 PURCHASE를 두 번 보내 실제 ClickHouse 집계가 한 건만 증가하는지 확인합니다. 이는 분석 예제이며 주문이나 실제 자산을 만들지 않습니다.
새 요청 로그가 Filebeat → Logstash → Elasticsearch에 도착하는지와 Kibana 응답도 확인합니다.
결과는 dev/runtime/environment-verification.json에 남습니다. 검사는 기존 데이터를 지우지 않으며 매 실행마다 분석 예제 한 건이 추가됩니다.
비밀은 출력하지 않습니다. 전체 거래 업무 검증은 별도로 python3 dev/smoke.py를 사용하며, 이 명령은 개발용 가상 잔고에 주문·체결 이력을 남깁니다.

## 문제가 생기면

- JAVA 25 없음: 최초 JDK 25 설치 후 재실행. 이미 설치한 PC는 자동 선택합니다.
- Docker 연결 오류: Docker Desktop이 완전히 준비된 뒤 doctor를 실행합니다.
- 메모리 부족: Docker Resources의 Memory를 늘립니다. 다른 프로젝트도 중단될 수 있으므로 전역 재시작을 스크립트가 임의로 하지는 않습니다.
- 포트 사용 중: 기존 up에 stop을 요청합니다. 다른 프로그램의 포트라면 해당 프로그램을 직접 확인합니다.
- 분석 저장 오류: 로그를 확인하고 연결을 복구한 뒤 stop → up → verify 순서로 확인합니다. 데이터 볼륨이나 비밀 파일을 삭제해서 해결하지 않습니다.
- 종료가 60초 이상 걸림: 컨테이너를 먼저 끄지 않고 오류로 알립니다. dev/runtime/environment.log를 확인합니다.

## 기능 전체를 따로 점검하려면

현재 개발 데이터를 장애 실험에 쓰지 않습니다. 다음 명령은 새 PostgreSQL을 만들어 검사하고 이번 실행의 컨테이너만 정리합니다.

```sh
python3 dev/audit_database.py databaseTest
# 지속 주문·실제 HTTP·고정 도착률·2분 반복 검사도 함께 실행
python3 dev/audit_database.py databaseTest sustainedTradingTest httpTradingLoadTest fixedRateHttpTradingTest soakTradingTest
```

결과와 실행 로그·검사 XML은 `dev/runtime/full-audit/<실행번호>`에 남습니다. 실패와 생략을 구분해서 읽으세요. Bitcoin·Redis·Kafka가 있어야 실행되는 조건부 검사는 각각의 전용 도구로 별도 확인합니다. 시간 초과/중단은 성공으로 처리하지 않습니다.

켜진 앱의 관리자 조회 링크는 `python3 dev/admin_pages_smoke.py`로 확인합니다. 실제 로그인과 조회 요청을 사용하며, 주문 취소 같은 변경 버튼은 누르지 않습니다. 전체 점검 범위와 결과는 문서 저장소의 `development/full-feature-audit.md`에 설명합니다.

## 공통 라이브러리만 확인

`python3 dev/verify_reuse.py`는 기술 경계 검사·단위 검사·로컬 Maven 발행 후 저장소 밖의 독립 소비자9개를 실행합니다. JDK25/Python3와 최초 의존성 다운로드가 필요하며 Docker는 필요 없습니다. 결과: `dev/runtime/full-audit/reuse`. 사용 예제와 의존성은 `examples/reuse/README.md`를 보세요.

## 준비 중 창을 닫았거나 시작에 실패했을 때

`./dev/env.sh status --profile full`로 확인하고 `tail -n 80 dev/runtime/environment.log`를 읽습니다. 시작 명령은 최대15분 준비를 확인합니다. 시간이 지나도 백그라운드 준비를 강제로 끊지 않습니다. 아직 Docker 다운로드/빌드 중에는 종료용 소켓이 준비되지 않아 stop이 거절될 수 있습니다. 준비가 끝난 뒤 stop을 다시 실행하세요. 다른 프로그램을 임의로 종료하지 않습니다.

준비 완료는 실제 거래 앱과 알림 수신기가 올라온 뒤 기록합니다. 초기 DB 준비용 임시 앱을 보고 성공으로 표시하지 않습니다. 중복 up은 같은 저장소의 잠금으로 거절합니다. 프로세스 실패는 environment.log에 기록하고 함께 시작한 앱·작업자를 정리하며, 컨테이너 데이터는 삭제하지 않습니다.


## 5년치 월별 파티션 준비

11월 체결을 INSERT INTO exchange.trades로 저장하면 DB가 11월 하위 파티션에 넣습니다. SELECT FROM exchange.trades는 연결된 하위 파티션의 데이터를 함께 조회합니다. 이름 규칙 때문이 아니라 PARTITION OF로 DB에 연결했기 때문입니다. 애플리케이션은 월별 테이블 이름을 만들지 않습니다. 저장 시각의 밀리초는 그대로 남습니다.

개발 앱 시작 시 기준 연도 1월부터 5개 연도 전체, 60개월을 준비합니다. 기본 기준은 현재 UTC 연도이며 PARTITION_START_YEAR=2026처럼 실행 환경변수로 고정할 수 있습니다. 2026년 기준은 2026년 1월~2030년 12월이고 2031-01-01은 마지막 파티션의 제외 경계입니다. 6개 부모 각각 60개이므로 총 360개입니다. 기존 기간 밖의 파티션을 지우지는 않습니다.

처음 한 번 생성한 파티션은 앱을 꺼도 DB에 남습니다. 같은 기준으로 다시 실행하면 기존 것을 재사용합니다. 매달 사람이 DDL을 작성할 필요가 없습니다. 이 동작은 5년 자동 삭제나 운영 정기 스케줄러가 아닙니다. 준비 범위가 끝나기 전에 다음 기간을 관리 SQL로 추가하고, 과거 복구는 필요한 기간을 별도로 준비합니다.

수동 관리 SQL은 db/operations/create_partitions.sql이며 start_month=2026-01-01, month_count=60으로 실행합니다. 관리 연결에서 수행하며 잠금을 5초 넘게 기다리면 전체 생성 작업을 롤백합니다. 원인을 확인한 뒤 같은 명령으로 재시도합니다. 거래 데이터나 기존 파티션은 삭제하지 않습니다.


## 대용량 조회 DB 선택

`full`에는 읽기 복제본·고객 이력 샤드 2대와 백그라운드 유지 관리가 포함됩니다. `--with data`로 별도 선택할 수 있습니다. 포트는 55440/55441/55442이며, 실행·복구·보관 방법은 [대용량 안내](data/README.md)를 보세요. full은 Docker 가용 메모리 14GiB 이상을 요구합니다.
