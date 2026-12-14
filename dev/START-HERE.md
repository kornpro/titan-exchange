# 처음 켜는 Titan: 설치 → 로그인 → 거래 확인

이 문서는 **새 Mac에서 처음 실행하는 사람**을 위한 안내입니다.
중간에 막히면 아래 단계에서 멈추고 해당 오류를 해결한 뒤 같은 명령을 다시 실행하세요.
지금 PC에서 쓰던 비밀번호나 DB를 새 PC로 복사할 필요는 없습니다. 새 PC에는 새 실습 데이터가 생깁니다.

## 1. 무엇이 자동이고, 무엇을 직접 하나요?

| 준비할 것 | 어떻게 준비하나요? |
|---|---|
| Homebrew·Git·Python·OpenSSL·curl·Java 25·Docker Desktop | `dev/setup.sh --install`이 없는 도구를 설치 |
| IntelliJ IDEA | `--ide`를 추가하면 설치 시도. 기존 설치는 사용 |
| Gradle·Spring Boot·MyBatis 등 Java 라이브러리 | 프로젝트 빌드가 다운로드 |
| PostgreSQL·인증 서버·Redis·Kafka·로그 서버·ClickHouse·조회용 DB | `full` 시작이 Docker 이미지 다운로드·실행 |
| DB 테이블·5년치 파티션·실습 계정·초기 잔고·개발 인증서 | 앱 시작 과정에서 자동 준비 |
| OS 설치 승인·Docker 최초 안내/약관·GitHub 로그인 | 화면에서 직접 완료 |
| Docker 메모리·브라우저 인증서 신뢰·IDE 프로젝트 선택 | 아래 설명대로 처음 한 번 확인 |

자동 도구 설치는 현재 **macOS 대상**입니다. Homebrew가 지원하는 macOS/CPU여야 합니다.
Windows 기본 터미널에서는 이 스크립트를 실행하지 않습니다. WSL/Linux의 전체 설치를 검증했다고 안내하지 않습니다.
특히 Bitcoin 별도 실습은 기존 Apple Silicon 전용 안내를 따릅니다.

전체 구성은 Docker 엔진에 **14GiB 이상**이 필요합니다. Docker Desktop에서 16GB 이상 배정을 권장합니다.
PC 전체 메모리가 16GB라면 OS와 IDE까지 함께 쓰기 빠듯할 수 있습니다. 그때는 `base`부터 시작하세요.
최초 다운로드와 빌드에 네트워크와 디스크 여유가 필요합니다. 보관 데이터가 늘면 디스크도 추가로 필요합니다.

## 2. 소스부터 받기

Git도 아직 없다면 브라우저를 사용하면 됩니다.

1. GitHub에 로그인하고 `kornpro/titan-exchange` 비공개 저장소를 엽니다.
2. 브랜치를 **`codex/low-latency-ha`**로 선택합니다. main은 이번 최신 작업 브랜치가 아닙니다.
3. **Code → Download ZIP**으로 내려받고 압축을 풉니다.
4. 폴더를 작업하기 쉬운 위치(예: 홈 아래 `Projects/titan-exchange`)로 옮깁니다.
5. 터미널에서 그 폴더로 이동합니다. Finder에서 폴더를 터미널로 끌어 놓으면 경로를 쉽게 입력할 수 있습니다.

```sh
cd ~/Projects/titan-exchange
ls
```

위 경로는 예시입니다. 자신이 실제로 압축을 푼 경로로 바꾸세요.
`gradlew`, `build.gradle`, `dev`가 보이면 맞는 폴더입니다.
ZIP에는 Git 기록이 없습니다. 실행 체험은 가능하지만 개발 후 커밋/푸시하려면 아래처럼 clone한 폴더를 쓰세요.

Git이 있다면 다음 방법을 권합니다. GitHub 인증은 본인 계정의 설정을 사용합니다.
일반 계정 비밀번호를 Git HTTPS 비밀번호로 넣는 방식은 사용하지 않습니다.
인증이 어려우면 IntelliJ의 **Get from VCS → GitHub 로그인**을 사용할 수 있습니다.

```sh
git clone --branch codex/low-latency-ha https://github.com/kornpro/titan-exchange.git
cd titan-exchange
git clone --branch codex/low-latency-ha https://github.com/kornpro/titan-exchange-docs.git titan-exchange-docs
```

두 저장소 모두 접근 권한이 필요합니다. 404가 보이면 로그인 계정과 비공개 저장소 권한을 먼저 확인하세요.
인증 토큰을 URL이나 문서에 붙여 저장하지 않습니다.

## 3. 한 번 설치하고 실행하기

먼저 무엇을 할지 읽어 봅니다. 이 명령은 설치하지 않습니다.

```sh
bash dev/setup.sh --plan
```

그다음 설치하고 전체 환경을 시작합니다.

```sh
bash dev/setup.sh --install --start
```

IntelliJ도 설치하려면:

```sh
bash dev/setup.sh --install --ide --start
```

설치 프로그램이 Mac 로그인 비밀번호나 승인 화면을 요청할 수 있습니다.
본인 터미널/OS 화면에서만 입력하세요. 설치 스크립트가 이를 파일에 기록하지 않습니다.
Homebrew/Xcode 명령줄 도구 설치 화면이 뜨면 완료하고 같은 명령을 다시 실행합니다.
IntelliJ의 유료 기능/라이선스 활성화는 설치 명령과 별개입니다.

Docker Desktop이 처음 열리면 초기 안내를 완료합니다.
**Settings → Resources → Memory**에서 메모리를 배정하고 적용하세요.
Docker 재시작은 다른 프로젝트의 컨테이너도 잠시 중단할 수 있어 스크립트가 임의로 설정을 바꾸지 않습니다.
엔진 준비가 늦어 중단됐다면 준비 완료 후 같은 명령을 다시 실행합니다.
이미 설치된 도구를 일괄 업그레이드하거나 기존 DB 볼륨을 삭제하지 않습니다.

가벼운 구성부터 확인하려면:

```sh
bash dev/setup.sh --install --start --profile base
```

base는 DB·인증·거래 앱·알림 수신기를 준비합니다. Redis/Kafka/Kibana/분석/조회용 DB는 포함하지 않습니다.
나중에 `./dev/env.sh stop --profile full` 후 `./dev/env.sh up --profile full`로 전환합니다.

`Permission denied`가 나오면 내려받은 파일의 실행 권한을 확인합니다.
ZIP에서 실행 권한이 사라진 경우, 프로젝트 루트에서 `chmod +x gradlew dev/*.sh dev/*/*.sh` 후 재시도합니다.

## 4. 준비 완료인지 먼저 확인하기

처음에는 이미지 다운로드·빌드·DB 준비로 시간이 걸립니다.
터미널에 **개발 환경 준비 완료**가 나오면 브라우저를 엽니다.
시작 명령이 끝나서 입력창이 돌아와도 앱은 백그라운드에서 계속 실행됩니다.
터미널을 닫는 것과 앱 종료는 다릅니다.

```sh
./dev/env.sh status --profile full
```

확인할 것은 다음입니다.

- `앱 준비 상태: UP`
- 로컬 프로세스의 `app: running`
- full이면 `streams`, `sink`, `data-maintenance`도 `running`
- Docker 서비스가 실행 중이며 healthcheck가 있는 서비스는 `healthy`

브라우저에서 `https://localhost:18443/actuator/health/readiness`를 열어 `UP`도 확인할 수 있습니다.
`localhost`는 **지금 브라우저를 실행한 PC 자신**입니다. 다른 PC나 휴대폰에서 같은 주소를 입력하면 원래 PC로 연결되지 않습니다.

## 5. HTTPS 인증서 안내는 무엇인가요?

이 실습은 `http://`가 아니라 **`https://`**를 사용합니다.
새 PC에서 만든 로컬 인증서는 공개 인증기관의 인증서가 아니므로 브라우저가 신뢰를 묻습니다.
앱은 18443, 로그인 서버는 18444 포트입니다. 로그인 과정에서 두 주소를 방문합니다.

macOS에서 지속적으로 사용하려면:

1. `dev/runtime/certs/localhost.crt`를 Finder에서 엽니다. `.key` 파일을 열거나 가져오지 않습니다.
2. 키체인 접근에서 로그인 키체인에 인증서를 추가합니다.
3. 방금 추가한 `localhost` 인증서를 열어 신뢰 항목을 확인하고, 이 로컬 인증서를 신뢰하도록 설정합니다.
4. 브라우저를 완전히 종료했다가 다시 엽니다.
5. `https://localhost:18443/trade`와 `https://localhost:18444/realms/titan-demo/.well-known/openid-configuration`을 확인합니다.

브라우저 전체의 인증서 검사 기능을 끄지 않습니다. 이 PC에서 생성한 개발 인증서만 대상으로 합니다.
Firefox처럼 별도 인증서 저장소를 쓰는 브라우저는 자체 인증서 설정이 추가로 필요할 수 있습니다.
인증서가 갱신되면 이전에 신뢰했던 인증서와 달라지므로 새 인증서를 다시 확인합니다.

## 6. 고객으로 처음 로그인하기

**고객 로그인 시작 주소:** https://localhost:18443/trade/login

1. 로그인 주소를 엽니다. Keycloak이라는 로그인 화면으로 이동하는 것이 정상입니다.
2. 아이디는 **`buyer`**입니다.
3. 비밀번호는 그 PC의 터미널에서 다음 명령으로 확인합니다.

```sh
python3 dev/accounts.py --user buyer --password
```

4. 표시된 비밀번호를 로그인 화면에 입력합니다.
5. 로그인 후 거래 화면으로 이동하지 않으면 https://localhost:18443/trade 를 엽니다.

새 PC의 비밀번호는 기존 PC와 다릅니다. 공통 기본 비밀번호를 문서에 적어 두지 않습니다.
이 명령은 비밀번호를 터미널에서만 표시하며 파일 리다이렉트를 거부합니다.
계정 이름과 로그인 주소만 보려면 `python3 dev/accounts.py`를 실행합니다.
기존 DB를 복원했다면 인증 서버의 실제 비밀번호와 로컬 파일이 다를 수 있으니 초기화로 해결하지 마세요.

고객 화면에서 처음 확인할 것:

- 거래 가능한 시장 목록과 선택된 시장이 보이는가?
- 내 사용 가능/예약 잔고를 조회할 수 있는가?
- 내 주문·체결 목록이 열리는가? 처음에는 비어 있어도 정상입니다.
- 주문장이나 차트가 비어 있는가? 실제 시장 가격을 자동으로 채우는 구성이 아니므로 체결 전에는 비어 있을 수 있습니다.

## 7. 관리자로 처음 로그인하기

**관리자 로그인 시작 주소:** https://localhost:18443/admin/login

1. 고객 브라우저와 **다른 브라우저 프로필**이나 다른 브라우저를 엽니다.
2. 관리자 로그인 주소로 이동합니다.
3. 아이디는 **`operator`**입니다.
4. 비밀번호를 로컬 터미널에서 확인합니다.

```sh
python3 dev/accounts.py --user operator --password
```

5. 로그인 후 https://localhost:18443/admin 를 엽니다.

고객과 관리자는 같은 인증 서버를 사용합니다. 같은 브라우저 세션에서는 기존 로그인 계정이 재사용될 수 있습니다.
관리자 화면에서 403이 나오면 먼저 고객 `buyer`로 접속한 것은 아닌지 확인하세요.
`buyer`에게 관리자 권한을 추가해서 해결하지 않습니다.

처음에는 시장·주문·잔고/원장 대사·감사 기록 같은 **조회 화면부터** 확인합니다.
시장 중지나 주문 취소는 실제 실습 상태를 변경하므로 용도를 이해한 다음 사용하세요.
기능 스위치가 꺼진 메뉴는 보이지 않을 수 있습니다. 모든 별도 실습 기능이 full에 포함되는 것은 아닙니다.

## 8. 실제로 주문과 체결이 되는지 쉽게 확인하기

처음에는 자동 실습을 권합니다. 직접 호가/수량을 맞추는 실수를 줄일 수 있습니다.

```sh
python3 dev/smoke.py
```

이 명령은 개발용 가상 잔고로 주문을 넣고 체결·잔고·원장·알림·관리자 대사를 확인합니다.
**조회 전용 검사가 아닙니다.** 주문·체결·감사 기록이 남으며 실습 잔고 상태가 바뀝니다.
운영 자산을 사용하는 검사가 아닙니다.

터미널에 항목별 `PASS`와 마지막 `검증 완료`가 보이면 됩니다.
이후 고객 화면을 새로고침하여 내 주문·체결을 보고, 관리자에서 같은 거래의 처리 결과를 확인합니다.
직접 두 사람을 시험하려면 다른 브라우저 프로필에서 `seller`로 로그인합니다.
비밀번호 확인은 `python3 dev/accounts.py --user seller --password`입니다.

## 9. 서버들이 서로 제대로 연결됐는지 확인하기

full로 실행했다면:

```sh
./dev/env.sh verify --profile full
```

HTTPS, 로그인 서버, Redis, Kafka, ClickHouse 실제 저장, 로그 전달, 복제본/샤드를 점검합니다.
각 항목이 `PASS`여야 합니다. 결과 파일은 `dev/runtime/environment-verification.json`입니다.
분석 확인용 가상 사건 한 건과 요청 로그가 추가됩니다. 금융 주문을 넣는 검사는 8절의 smoke입니다.
base로 시작했다면 `./dev/env.sh verify --profile base`를 사용합니다.

## 10. Kibana에서 처음 로그 찾기

주소: http://localhost:15601/app/discover

1. full 또는 logs 기능으로 시작했는지 확인합니다.
2. 데이터 보기는 `titan-local-logs`로 준비됩니다. 선택 목록에서 이 보기를 고릅니다.
3. 시간 범위를 최근 15분 또는 실제 요청 시각이 포함된 범위로 바꿉니다.
4. UUID를 알고 있다면 `uuid : "해당 UUID"`로 검색합니다.
5. 같은 실행의 로그는 `sequence`를 오름차순으로 정렬해서 읽습니다.
6. 비동기까지 연결해 보려면 `root_uuid : "루트 UUID"`로 검색하고 각각의 `uuid`/`parent_uuid`를 봅니다.

서로 다른 실행 UUID의 sequence는 각각 1부터 시작합니다. root 전체를 sequence만으로 정렬하면 전체 실행 순서가 되지는 않습니다.
HTTP 응답의 `X-Header-Token` 또는 앱 로그/실습 결과에서 UUID를 확인할 수 있습니다.
로그가 없다면 시간 범위와 데이터 보기를 확인한 뒤 verify의 Logstash 전달 결과를 확인하세요.

## 11. OTP·입출금·Bitcoin은 어디 있나요?

- 고객 거래: https://localhost:18443/trade
- 고객 입출금 화면: https://localhost:18443/trade/transfers
- OTP/출금 주소 보안 설정: https://localhost:18443/trade/security
- Bitcoin 실습 화면: https://localhost:18443/trade/bitcoin

**OTP 보안 화면은 별도 로그인 페이지가 아닙니다.** 먼저 고객으로 로그인한 뒤 들어갑니다.
주소 보안은 별도 활성화가 필요합니다. 소스의 `dev/withdrawal-security/README.md`와 문서 저장소의
`development/performance-ha/withdrawal-address-security.md`를 따릅니다.
Bitcoin regtest·Rust·독립 서버 HA·모의 은행/VASP도 별도 설정/실습입니다.
full을 켰다고 실제 코인 지갑이나 은행과 자동 연결되는 것은 아닙니다.

## 12. IntelliJ에서는 어떻게 열까요?

1. IntelliJ → Open → `build.gradle`이 있는 소스 폴더를 선택합니다.
2. Project SDK와 Gradle JVM을 **JDK 25**로 맞춥니다.
3. Gradle을 Wrapper로 사용하고 동기화가 끝나기를 기다립니다.
4. 처음에는 IDE에서 Java 앱을 또 실행하지 말고 터미널의 통합 실행으로 정상 동작을 먼저 봅니다.
5. 중단점 디버깅은 문서 저장소 `development/environment/02-intellij.md`에 따라 환경변수를 준비합니다.

이미 통합 앱이 18443 포트에서 실행 중이면 IDE가 같은 포트를 동시에 쓸 수 없습니다.
`infra --profile full`은 Java 앱·분석 작업자를 대신 실행하지 않으며, 이력 DB의 앱 마이그레이션 후 준비까지 끝내는 명령도 아닙니다.
처음 전체 연결 확인에는 반드시 `up` 경로를 사용하세요.

## 13. 내일 다시 켜기와 종료

설치가 끝났다면 매일 설치 명령을 반복하지 않아도 됩니다.

```sh
./dev/env.sh up --profile full       # 켜기
./dev/env.sh status --profile full   # 상태 확인
./dev/env.sh stop --profile full     # 끄기
```

종료해도 DB·비밀번호·실습 데이터는 보존됩니다. 재시작은 stop 후 up입니다.
PC를 재부팅하면 다시 up을 실행합니다. OS 부팅 시 자동 실행 등록은 하지 않습니다.
기존 PC의 runtime 폴더를 Git으로 옮기지 않습니다. 그 안에는 비밀번호·키·백업·실행 데이터가 있습니다.

## 14. 막혔을 때 보는 순서

| 증상 | 먼저 할 일 |
|---|---|
| 명령이 안 됨 | `gradlew`, `dev`가 있는 폴더인지 확인 |
| Java 없음 | `bash dev/setup.sh --install` 후 재시도 |
| Docker 연결 안 됨 | Docker Desktop 초기 안내 완료·엔진 준비 확인 |
| 메모리 부족 | Docker 메모리 설정 또는 base 선택 |
| 페이지가 열리지 않음 | status의 앱 UP 확인. 주소는 HTTPS 18443 |
| 로그인 이동 후 멈춤 | 18444 인증 서버와 그 인증서 신뢰 확인 |
| 비밀번호 오류 | 현재 PC의 accounts.py로 선택 계정 확인 |
| 관리자 403 | 별도 브라우저 프로필에서 operator 로그인 |
| 주문장/차트가 비어 있음 | 체결 이력이 있는지 확인. 초기에는 정상일 수 있음 |
| OTP/Bitcoin 메뉴 없음 | 별도 기능 활성화 안내 확인 |
| 시작 도중 종료 | `dev/runtime/environment.log`, 그다음 `dev/runtime/app.log` 확인 |

```sh
tail -n 80 dev/runtime/environment.log
```

오류를 해결한다고 볼륨·access.json·개인키를 삭제하지 마세요. 기존 DB와 비밀번호가 어긋날 수 있습니다.
로그를 공유할 때 비밀값이나 개인정보가 포함됐는지 확인하세요.

## 지원과 검증의 범위

설치 스크립트는 공식 Homebrew 패키지 `temurin@25`, `docker-desktop`, 선택 `intellij-idea`를 사용합니다.
Homebrew 공식 설치 절차: https://docs.brew.sh/Installation
새 Mac에서의 OS 승인/최초 Docker 설치 전체를 이번 작업 환경에서 직접 재현한 것은 아닙니다.
현재 Mac의 변경 없는 도구 점검과 설치 계획/인자/비밀번호 출력 경계 검사를 수행했습니다.
실제 설치 프로그램은 실행 시 공식 배포처에서 받으므로 지원 OS·도구 패치 버전은 달라질 수 있습니다.


## Docker 업데이트 후 로그 수집 (2026-11-30)

앱이 새 로그를 써도 수집기가 예전 내용만 읽으면 Kibana에 새 요청이 나타나지 않습니다. 로컬 재시작 확인 중 단일 파일 공유에서 이 현상을 확인했습니다. Docker에는 비밀값이 없는 `dev/runtime/app-logs` 디렉터리만 읽기 전용으로 연결하고 Filebeat는 `/logs/app/app.log`를 읽습니다.

`dev/prepare-app-log.sh`가 기존 app.log를 이 폴더로 보존 이동하고, 기존 `dev/runtime/app.log`는 호환 심볼릭 링크로 유지합니다. 앱 시작/로그 환경 시작에서 자동 호출합니다. 원본과 대상 파일이 동시에 있으면 덮어쓰지 않고 중단합니다. 다른 경로를 가리키는 링크도 자동 수정하지 않습니다.

Docker Desktop 4.31.0에서 4.100.1로 실제 업데이트했습니다. 기존 볼륨을 보존했고 거래소 readiness UP, 다른 프로젝트 MySQL의 테이블 행 수 보존을 확인했습니다. Docker 앱 CPU 관측은 약 100%에서 1% 미만으로 감소했습니다. 첫 30초 새 EPIPE는 0건이었으며 장기 무재발을 보장하는 측정은 아닙니다.

이 Mac에서는 디렉터리 공유만으로 실행 중인 파일의 캐시 문제가 해결되지 않아 Docker 파일 공유 방식을 gRPC FUSE로 전환합니다. 파일 시각 갱신으로 캐시가 일시 해제되는 현상을 확인했으며 이를 주기적으로 실행하는 우회 코드는 넣지 않습니다. 재현 시 Docker 설정의 파일 공유 방식과 새 요청 로그 전달을 함께 확인하세요.

검증 한계: 디렉터리 공유 및 gRPC FUSE 전환 후에도 파일을 연 채 flush만 하는 추가 기록은 컨테이너에서 지연되는 현상이 남았습니다. 격리 검사에서 fsync를 한 경우는 반영됐지만 이를 기본 로그 경로에 강제하지 않았습니다. 따라서 이 변경은 로그 폴더 분리/기존 경로 호환 보완이며 Docker 파일 공유 문제의 완전한 해결로 표시하지 않습니다. 새 요청 로그 자동 수집 검사는 미완료입니다.


기존 PC의 DB·지갑·분석 결과를 살려 옮기려면 [데이터 이사 안내](../titan-exchange-docs/development/environment/06-move-computer.md)를 먼저 읽으세요. 복원 전에 새 앱을 시작하지 않습니다.


## 고객·관리자 로그인 화면 구분

고객은 `/trade/login`, 운영자는 `/admin/login`을 북마크하세요. 안내 화면에서 본인 계정용 버튼을 누르면 아이디·비밀번호 입력 화면으로 이동합니다. 입력 화면에도 고객 전용/관리자 전용을 표시합니다. 비밀번호와 인증 코드는 주소에 넣지 않습니다. 인증 중 긴 주소는 보안 절차에 필요한 임시 주소이며 로그인 후 거래/관리자 화면으로 돌아옵니다.

새 환경은 `dev/prepare.py`와 Compose가 테마 파일과 클라이언트별 테마를 준비합니다. 기존 인증 DB는 다시 가져오지 않으므로 최초 테마 적용 시 다음 명령을 실행합니다.

```sh
./dev/services.sh up -d --wait keycloak
python3 dev/customer_web_setup.py --login-theme-only
```

이 작업은 Titan 인증 서버만 잠시 중지하고 임시 설정 관리자 계정을 만든 뒤 제거합니다. 기존 고객·관리자 계정과 권한은 유지합니다. 로그인 중인 사용자는 작업 후 시작 주소에서 다시 시도하세요. 두 계정을 동시에 쓰려면 다른 브라우저 프로필을 사용합니다.

확인: `python3 dev/login_navigation_smoke.py`, `python3 dev/withdrawal-security/login_smoke.py`. 주문·자산·OTP 설정은 변경하지 않습니다.
