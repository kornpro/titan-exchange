# 독립 Rust 분석 앱 — 대용량 입력과 작업·결과 보관

이 앱은 기존 Java 거래소·Kafka Streams 없이 실행합니다. Cargo workspace 전체를 복사해 다른 프로젝트에서도 쓸 수 있습니다.
Rust 1.94.1 / Ballista 54.0.0 / DataFusion 54.2.0, 세부 버전은 Cargo.lock으로 고정합니다.

## 처음 실행과 종료

```bash
cd applications/rust-analytics
./dev.sh up
./dev.sh verify-jobs
./dev.sh stop
```

Mac은 필요하면 공식 Homebrew 설치기를 실행하고 Docker Desktop/Python을 설치합니다.
설치기 관리자 승인·OS 요구사항·Docker 최초 안내는 직접 완료합니다. Linux는 Docker/Compose v2/Python3을 먼저 준비합니다.
호스트에 Rust나 Spark를 설치하지 않습니다. Rust 빌드 도구는 Docker 안에서 설치됩니다.
첫 빌드에는 인터넷·시간·디스크 여유가 필요합니다. 첫 새 PC의 모든 승인 화면을 자동으로 처리하는 것은 아닙니다.

up은 백그라운드 실행입니다. 터미널을 닫아도 유지됩니다. stop은 이 Compose 프로젝트만 종료하며 저장 볼륨은 보존합니다.
API 주소 http://localhost:18080/health 는 프로세스 생존 확인입니다. 관리자 웹 화면/로그인은 없습니다.
외부 공개용 인증이 없으므로 localhost 바인딩을 유지합니다.
소스 변경 후 `./dev.sh setup` → `./dev.sh restart` 순서로 새 이미지를 적용합니다.

## 작은 업무부터 보기

BTC 거래대금 100.10과 50.20을 합치면 150.30입니다.
이제 계산 요청을 접수하면 작업 ID를 저장합니다. 기다렸다가 상태를 조회하고 완료 후 결과를 읽습니다.

```bash
python3 examples/async_client.py
```

입력은 CSV 또는 Parquet입니다. Parquet는 필요한 열만 읽고 압축해 저장하기 좋은 분석용 파일입니다.
금액은 DECIMAL(30,8), JSON 결과는 문자열입니다. Java에서는 BigDecimal로 읽으세요.

## 1,000만 건 실습

```bash
./dev.sh generate generated-tenmillion 10000000 parquet
python3 scripts/verify_jobs.py --dataset generated-tenmillion --rows 10000000 --format parquet
```

생성기는 10만 건씩 파일을 나눕니다. Parquet 작성은 1만 건 묶음/최대 5만 건 row group을 사용합니다.
모든 파일을 닫은 뒤 데이터셋 디렉터리를 공개합니다. 이미 있는 이름을 덮어쓰지 않습니다. 다시 실습하려면 새 이름을 사용하세요.
생성 파일은 Git에서 제외됩니다. 숫자를 바꾸면 1~2,000만 건까지 생성할 수 있습니다.
API가 원본 전체를 메모리에 올리지 않습니다. 파일 복사는 1MiB 버퍼이고, executor가 데이터를 나눠 읽습니다.
중복 거래 검사는 ID별 GROUP BY로 분산하며, 모든 ID를 한 COUNT DISTINCT 결과 상태로 모으지 않습니다.
API에는 최대 1000개 시장의 집계 결과만 돌아옵니다. 전체 거래 데이터 다운로드 API는 아닙니다.

## 요청부터 저장까지

1. POST /v1/jobs: request_id, dataset, format을 전달합니다.
2. 입력을 작업별 스냅샷으로 복사하고 파일별 SHA-256·크기를 기록합니다.
3. 스냅샷 파일을 디스크에 확정한 뒤 QUEUED 작업을 SQLite에 저장하고 HTTP 202를 반환합니다.
4. 작업자가 FIFO로 하나를 RUNNING으로 바꿉니다.
5. 스냅샷 해시 검사 → 값 검증 → 중복 검증 → 시장 집계를 실행합니다.
6. 결과 JSON과 SUCCEEDED 상태를 하나의 DB 변경으로 저장합니다.
7. GET으로 상태와 결과를 언제든 다시 읽습니다. API 재시작 후에도 남습니다.

입력 복사가 끝나기 전에는 202가 반환되지 않습니다. 큰 입력은 접수 자체도 시간이 걸립니다.
HTTP가 끊기면 같은 request_id로 다시 접수하세요. 작업이 저장됐다면 같은 ID를 반환합니다.
같은 키로 데이터셋/형식을 바꾸면 409입니다. 원본이 바뀐 새 분석은 반드시 새 키를 씁니다.
원본은 복사 중에도 닫힌 불변 데이터셋이어야 합니다. 실행 중 쓰는 원본을 트랜잭션 스냅샷처럼 보장하지 않습니다.
접수 이후 원본을 변경/삭제해도 보관 스냅샷은 유지됩니다. 실패 재실행도 그 스냅샷을 읽습니다.

## HTTP 계약

```bash
curl -H 'Content-Type: application/json' \
  -d '{"request_id":"my-first-job","dataset":"demo","format":"csv"}' \
  http://localhost:18080/v1/jobs
```

| 요청 | 용도 |
|---|---|
| POST /v1/jobs | 작업 접수, 최초202/같은 키200 |
| GET /v1/jobs/JOB_ID | 상태·시각·시도 횟수·오류 조회 |
| GET /v1/jobs/JOB_ID/result | 저장 결과; 미완료409 |
| GET /v1/jobs?limit=20 | 최근 작업 조회, 최대100개 |
| GET /v1/jobs?limit=20&before=NUMBER | 이전 응답 next_before로 다음 페이지 |
| POST /v1/jobs/JOB_ID/retry | FAILED/INTERRUPTED만 재실행, 총3회 시도 제한 |

페이징은 마지막 sequence보다 작은 행을 조회합니다. OFFSET으로 앞의 수백만 행을 건너뛰지 않습니다.
성공한 작업은 retry하지 않습니다. 새 분석은 새 request_id로 접수합니다.
이전 `/v1/reports/market-summary`는 작은 CSV 동기 미리보기로 유지하며 결과를 영구 저장하지 않습니다.

## 상태·재시작·제한

QUEUED(대기) → RUNNING(계산) → SUCCEEDED(저장 완료) 또는 FAILED(오류).
API가 끊기고 다시 시작하면 RUNNING은 INTERRUPTED(완료 기록을 확인하지 못함)가 됩니다.
대기 작업은 다시 소비하고, 완료 결과는 유지합니다. INTERRUPTED는 확인 후 retry합니다.
API 강제 종료 후 Ballista의 이전 계산은 잠시 남을 수 있습니다. 계산 자체의 exactly-once나 원격 취소 완료는 보장하지 않습니다.
같은 읽기 전용 계산이 반복될 수 있지만 결과와 성공 상태는 SQLite에서 함께 확정합니다.

- 작업 대기/실행 합계100개, 실제 계산1개, 스냅샷 접수1개.
- 파일4096개, 입력10GiB 기본 한도(MAX_INPUT_BYTES), 디스크 여유512MiB를 남기는 사전 검사.
- 저장 결과4MiB, 시장1000개 상한. 원본은 별도 파일로 보관합니다.
- SQLite WAL + synchronous FULL. API 프로세스 파일 잠금으로 같은 저장소에 두 API가 뜨는 것을 거절합니다.
- 로컬 단일 API용입니다. 다중 API 고가용성·분산 DB·S3는 이번 범위가 아닙니다.
- snapshot/결과 자동 보존 기간·삭제 정책은 아직 없습니다. 디스크 사용량을 관리해야 합니다.
- 접수 도중 중단된 .partial 디렉터리나 DB 저장 전 남은 스냅샷은 자동 삭제하지 않습니다. 작업 참조를 확인한 뒤 관리해야 합니다.
- 작업별 UUID와 시도별 execution_uuid/parent_uuid를 로그로 남깁니다. 기존 ELK 자동 연결은 아직 없습니다.

## 저장 위치

Docker named volume `titan-rust-analytics_state`: jobs.db, WAL, 프로세스 잠금.
Docker named volume `titan-rust-analytics_snapshots`: 작업별 manifest.json와 data 파일.
`./dev.sh stop`은 볼륨을 삭제하지 않습니다. `docker compose down -v`나 Docker 초기화는 보관 자료도 삭제하므로 사용하지 마세요.
이 저장 방식은 백업을 대신하지 않습니다. 이번 범위에 자동 외부 백업은 포함하지 않았습니다.

## 모듈과 재사용

| crate | 책임 |
|---|---|
| compute-ballista | 공통 CSV/Parquet 등록과 원격 SQL, 거래/HTTP 의존 없음 |
| dataset-snapshot | 공통 제한된 파일 복사, 해시와 불변 입력 보관 |
| job-store | 공통 작업 상태·커서 조회·결과 원자 저장, 거래 스키마 의존 없음 |
| market-analysis | 거래 스키마·검증·집계 SQL, 샘플 생성기 |
| analytics-api | HTTP 계약과 작업자 실행, 나머지 모듈을 연결 |
| cluster-runtime | upstream scheduler/executor 시작 |

공통 crate만 참조하려면 이 workspace를 보존하고 필요한 crate에 path dependency를 걸면 됩니다.
공통 계산 예제는 `./dev.sh reuse`, HTTP 독립 호출 예제는 examples/async_client.py입니다.
crates.io 게시나 독립 패키지 배포는 아직 하지 않았습니다.

## 확인 명령

```bash
./dev.sh doctor
./dev.sh status
./dev.sh logs
./dev.sh verify
./dev.sh verify-jobs
./dev.sh test
python3 scripts/verify_http.py
# 다른 분석 작업이 없을 때만: 이 앱의 API를 실제 강제 종료합니다.
python3 scripts/verify_recovery.py
```

복구 검사는 generated-million 데이터셋을 먼저 `./dev.sh generate generated-million 1000000 parquet`로 준비합니다.
빌드 제한2 CPU/6GiB, 실행 메모리 상한 합계6GiB. Rust라고 무제한 메모리 처리가 가능한 것은 아닙니다.
이번 실제 검증 결과/측정 조건은 문서 저장소 development/performance-ha/progress.md를 읽으세요.
