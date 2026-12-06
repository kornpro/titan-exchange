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

## 잠자는 Mac과 executor 재시작 (2026-12-06)

### 업무 예시부터

밤에 분석 환경을 켜 두고 Mac이 잠들면 계산하는 작업자도 함께 멈춥니다.
아침에 깨웠을 때 scheduler는 “한동안 연락이 없던 작업자”를 장애로 판단할 수 있습니다.
이때 작업자가 종료되고 Docker가 새 작업자를 띄웁니다. 작업 DB가 삭제됐다는 뜻은 아닙니다.

heartbeat는 작업자가 주기적으로 보내는 “살아 있습니다” 신호입니다.
현재 간격은60초이고, scheduler의 장애 판정은180초입니다.
조사 시 두 executor의 재시작 횟수가 각각84였고, 로그에 heartbeat timed out after 180s와 종료 코드0이 있었습니다.
보존된 heartbeat 종료84건 모두 Mac Wake/DarkWake 기록과30초 이내였고, 마지막 건은 약12초 차이였습니다. 관찰한 재시작은 잠자기 복귀와 일치합니다. 이 기록 밖의 모든 장애 원인을 같은 것으로 일반화하지 않습니다.

### 평소 실행과 긴 작업을 구분합니다

```sh
./dev.sh up                  # 기본: 자동 잠자기 허용
./dev.sh up --keep-awake     # 선택: 자동 잠자기 방지
./dev.sh restart --keep-awake
./dev.sh status
./dev.sh stop
```

명령은 applications/rust-analytics 폴더에서 실행합니다.
--keep-awake는 macOS에서만 지원하고 다른 OS에서는 시작/종료 전에 오류로 안내합니다.
caffeinate -i를 사용하므로 화면 꺼짐은 허용합니다. 덮개 닫기·수동 잠자기·배터리 소진을 막거나 잠자는 동안 분석이 진행됨을 보장하지 않습니다.
Mac 전체 자동 잠자기에 영향을 주므로 장시간 사용 시 배터리·발열을 고려하세요. OS 전원 설정을 영구 변경하지 않습니다.

옵션 없이 up을 다시 실행하면 이 앱이 만들었던 잠자기 방지를 해제합니다.
restart도 옵션을 다시 지정해야 유지합니다. 터미널을 닫아도 백그라운드 앱과 방지 프로세스는 유지됩니다.
stop은 방지 프로세스를 먼저 해제하고 컨테이너를 종료합니다. up 실패 시에도 해제합니다.
API 컨테이너가 사라지면 주기 점검에서 해제하고, Docker 점검이 연속3회 실패해도 해제합니다.
API가 잠깐 재생성되어 방지가 해제됐다면 필요할 때 up --keep-awake로 다시 설정합니다.

### 상태를 읽는 법

status는 각 executor의 restart 횟수, 현재 상태, 마지막 종료 코드/OOM 여부, heartbeat 경과 시간을 보여 줍니다.
등록 목록에 이름이 두 개 있다고 정상으로 보지 않습니다. executor-1과 executor-2 각각 180초 미만의 신호가 있어야 정상입니다.
오래된 기록, 누락된 작업자, 잘못된 시각은 준비 안 됨으로 처리합니다. 현재 두 작업자가 정상이어도 과거 restart 횟수84는 남습니다.
API /health가 정상이라는 것만으로 분산 계산 환경이 정상이라고 판단하지 않습니다.

잠자기에서 돌아온 뒤 status → verify 순서로 확인합니다. 자동 재등록이 실패하면 로그를 확인하고 진행 중 작업을 정리한 뒤 restart를 사용합니다.
실행 중 분석이 영향을 받았다면 작업 상태를 확인합니다. 실패를 숨기려고 완료 결과를 지우거나 모든 작업을 자동 재실행하지 않습니다.

### 코드와 검증 위치

- applications/rust-analytics/scripts/keep_awake.py: 잠자기 방지 수명 관리. Unix socket으로 종료 요청을 전달하며 오래된 PID를 읽어 임의 프로세스를 죽이지 않습니다. 파일 잠금으로 중복을 막습니다.
- applications/rust-analytics/scripts/executor_health.py: 기대한 두 호스트와 마지막 신호 시각을 검사합니다.
- applications/rust-analytics/scripts/verify.py: 생존 신호 검사와 기존 정확한 금액 검사를 연결합니다.
- applications/rust-analytics/dev.sh: 옵션·시작 실패 정리·종료·상태 조회를 연결합니다.
- applications/rust-analytics/scripts/test_executor_health.py: 정상/오래된 신호/누락/잘못된 옵션/시작 실패 정리 검사.
- applications/rust-analytics/scripts/test_keep_awake_runtime.py: 임시 소켓·가짜 서비스 상태와 실제 caffeinate로 중복/서비스 종료 시 해제를 검사합니다.
- applications/rust-analytics/scripts/verify_executor_recovery.py: 별도 임시 클러스터에서만 작업자 정지→만료→재등록→SQL 합계30을 확인합니다. 일반 앱 볼륨·포트는 사용하지 않습니다.

```sh
python3 -m unittest discover -s scripts -p 'test_executor_health.py'
python3 -m unittest discover -s scripts -p 'test_keep_awake_runtime.py'
python3 scripts/verify_executor_recovery.py
```

마지막 명령은 격리된 장애 실습용으로 임시 컨테이너3개를 생성·삭제합니다. 시험에서는 대기 시간을 줄이기 위해 heartbeat2초/만료12초를 사용합니다. 일반 구성의60초/180초는 바꾸지 않습니다.
실제 Mac을 강제로 잠재우는 검증은 수행하지 않았습니다. 한 호스트의 로컬 시험이며 독립 서버 HA를 입증하지 않습니다.


Rust 분석 데이터는 이제 [백업·격리 복원 자동화](BACKUP-RESTORE.md)로 보관·비교할 수 있습니다. 거래 DB·지갑 통합 백업과는 별개입니다.
