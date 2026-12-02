# 독립 Rust 분석 애플리케이션

거래소를 실행하지 않아도 샘플 거래 4건을 Ballista 클러스터에서 시장별로 합산합니다.
Java 앱·Kafka Streams·기존 DB를 변경하지 않습니다. 이 폴더 전체를 다른 저장소로 복사해도 실행됩니다.

## 처음 실행

```bash
cd applications/rust-analytics
./dev.sh up
```

Mac은 필요한 경우 공식 Homebrew 설치기를 실행한 뒤 빠진 Docker Desktop/Python을 설치하고 Docker를 시작합니다.
OS 권한·관리자 승인·개발 도구 설치 안내·Docker 최초 약관/안내는 직접 완료해야 합니다.
Linux는 Docker Engine, Compose v2, Python 3을 먼저 설치합니다. Windows 네이티브는 지원하지 않습니다.
Rust·Java·Spark를 호스트에 설치할 필요가 없습니다. Rust 1.94.1, C/C++ 도구, protobuf 컴파일러를 빌드 컨테이너 안에 설치합니다.
첫 실행은 라이브러리 다운로드/컴파일 때문에 오래 걸릴 수 있습니다. 이후 실행은 이미지를 재사용합니다.
인터넷·이미지 저장 공간(빌드 캐시 포함 수십 GB 여유 권장)이 필요합니다.
빌드는 CPU 2개/메모리 6GiB, 실행은 컨테이너 합계 메모리 상한 6GiB입니다. 다른 앱의 메모리도 별도로 필요합니다.
Docker 메모리 설정은 자동으로 바꾸지 않습니다.

up이 성공하면 `PASS: actual Ballista report`가 출력됩니다.
API 주소: http://localhost:18080/health (HTTP 프로세스 생존 검사).
GET으로 열리는 관리자 화면은 없습니다. 분석은 아래 POST 요청으로 실행합니다.

```bash
curl -H 'Content-Type: application/json' \
  -d '{"dataset":"demo"}' \
  http://localhost:18080/v1/reports/market-summary
```

기대 결과: BTC-KRW 2건/150.30000000/수수료 0.15000000, ETH-KRW 2건/500.00000000/수수료 0.50000000.
금액 JSON은 문자열입니다. 다른 언어에서 float로 바꾸지 말고 Decimal/BigDecimal로 읽습니다.
Python 호출 예제: `python3 examples/client.py`.

## 실행과 종료

```bash
./dev.sh doctor     # Docker와 설정 확인
./dev.sh status
./dev.sh logs       # Ctrl-C는 로그 보기만 종료
./dev.sh verify     # 실제 분산 계산 결과 확인
./dev.sh stop       # 이 앱의 컨테이너/네트워크만 제거, 파일/빌드 캐시는 보존
./dev.sh up         # 다시 실행
./dev.sh setup      # 소스 변경 후 재빌드
./dev.sh restart    # 재빌드된 이미지로 재시작
./dev.sh test
./dev.sh reuse      # 거래소 모듈 없이 10+20 집계
```

up은 백그라운드 실행입니다. 터미널을 닫아도 서비스는 유지됩니다.
기본 프로젝트명은 titan-rust-analytics, 기존 titan/다른 프로젝트 컨테이너를 건드리지 않습니다.
포트 변경은 `ANALYTICS_PORT=18081 ./dev.sh up`; 다른 명령에도 같은 값을 지정합니다.
호스트에는 localhost API 포트만 공개합니다. 클러스터 내부 통신은 Docker 네트워크입니다.
현재 인증 없는 로컬 개발 API이므로 외부 공개 주소로 바꾸지 마세요.

## 폴더를 읽는 순서

| 모듈 | 책임 | 다른 프로젝트 사용 |
|---|---|---|
| compute-ballista | 원격 연결 → 파일 테이블 등록 → SQL → 제한된 결과 수신 | 이 crate만 의존, 거래/HTTP 의존 없음 |
| market-analysis | 거래 스키마·입력 검증·시장별 SQL | 거래 분석을 원하는 프로젝트만 사용 |
| analytics-api | HTTP 입력, 실행 수 제한, UUID 로그, 응답 | 독립 실행 파일 |
| cluster-runtime | upstream Ballista scheduler/executor 시작 | 동일 버전 실행 환경 |

Cargo는 Rust의 빌드 도구, crate는 라이브러리/실행 프로그램 단위입니다.
Gradle 하위 프로젝트처럼 Cargo workspace에서 버전과 의존성을 함께 관리합니다.

공통 모듈만 사용하는 예제는 `crates/compute-ballista/examples/reuse.rs`입니다.
다른 Cargo 프로젝트에서 `compute-ballista = { path = "../rust-analytics/crates/compute-ballista" }`로 참조할 수 있습니다.
workspace를 통째로 보존해야 상위 Cargo.toml의 공통 의존성 설정을 읽을 수 있습니다.
crates.io 게시·독립 crate 배포는 아직 하지 않았습니다.
Java 등 다른 언어에서는 HTTP 계약만 연결하면 됩니다. JNI로 JVM 안에 Rust를 넣지 않습니다.

## 입력 데이터 계약

`data/<dataset>/` 아래 헤더가 있는 CSV를 둡니다. 모든 파일은 같은 컬럼을 사용합니다.

```text
trade_id,market,quote_amount,fee
sample-1,BTC-KRW,100.10000000,0.10000000
```

trade_id는 입력 전체에서 유일해야 합니다. 빈 ID/시장, 누락된 금액, 음수, 잘못된 소수는 거절합니다.
금액은 DECIMAL(30,8), 합산 결과는 엔진의 Decimal 집계 규칙을 따릅니다. 범위 초과는 실패이며 잘라내지 않습니다.
한 결과에 최대 1000개 시장만 허용합니다. 대용량 원본 전체를 HTTP 응답으로 가져오지 않습니다.
입력 파일은 실행 전에 확정하고 실행 중에는 수정하지 마세요. 검증과 집계는 별도 쿼리입니다.
로컬에서는 동일한 data 폴더를 모든 컨테이너에 읽기 전용으로 연결합니다.
실제 다중 서버는 공용 오브젝트 스토리지/동일 데이터 접근 경로가 필요합니다. 이 초기 구성에 S3 인증 연동은 없습니다.

## 실패와 상태

- 400: 데이터셋 이름 오류. 경로·SQL을 직접 받지 않습니다.
- 404: 데이터셋 디렉터리 없음.
- 422: 입력 검증/클러스터 계산 실패. uuid로 API 로그 확인.
- 429: 다른 분석 실행 중. 대기열을 무한히 늘리지 않습니다.
- 504: HTTP 120초 응답 제한. 계산 취소 완료를 의미하지 않습니다. 계산이 끝날 때까지 실행 슬롯을 유지합니다.
- HTTP 연결이 끊겨도 이미 시작한 계산은 계속될 수 있습니다. API 재시작은 완료 결과 복구가 아닙니다.
- 현재 보고서는 읽기 전용·동기 응답입니다. 영구 작업 대장, 결과 보관, 작업 취소 API, 자동 재시도는 없습니다.
- API JSON 로그는 uuid/sequence를 포함하지만 기존 ELK 수집기로 자동 연결하지는 않습니다.

## 환경 문제 해결

- Docker Hub 인증 오류: 도구/런타임 베이스는 공개 mirror.gcr.io를 사용합니다. 이 주소도 차단되면 조직 프록시/허용 목록을 확인하세요.
- 컴파일이 실패하면 `./dev.sh cargo build --locked --workspace --bins --examples`로 확인합니다. Cargo.lock을 지워 버전 문제를 숨기지 않습니다.
- executor 미등록: `./dev.sh logs`, `./dev.sh restart`. scheduler/executor 버전은 모두 54.0.0입니다.
- 포트 충돌: ANALYTICS_PORT를 변경합니다.
- 메모리 부족: 다른 무거운 서비스를 정리하거나 Docker 자원을 확보하세요. Rust도 메모리 부족이 발생합니다.
- 완전히 새 Mac/Linux에서 최초 설치 전 과정은 검증 상태 문서를 확인하세요. 스크립트 존재가 모든 OS에서 성공했다는 뜻은 아닙니다.

자세한 교육: 문서 저장소 learning/rust-analytics.txt, development/performance-ha/rust-analytics.md.

## 이번 실제 검증 (2026-12-02)

Apple Silicon Mac / Docker 29.9.3에서 빌드·4개 컨테이너 기동·두 executor 작업·정확한 금액 합계·공통 모듈 예제·재시작을 확인했습니다.
`python3 scripts/verify_http.py`로 경로/없는 파일/중복ID/음수 거절과 정상 복귀를 확인했습니다.
새 빈 PC 최초 설치, 다른 호스트 장애, 대규모 처리량은 아직 검증하지 않았습니다.
