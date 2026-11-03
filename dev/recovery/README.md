# 격리된 DB 서버 복구 검증

JDK 25, JAVA_HOME, 실행 중인 Docker와 Python 3가 필요합니다.

```sh
python3 dev/recovery/database_restart.py
```

도구가 PostgreSQL 18.1 임시 컨테이너를 만들고 테스트용 거래를 수행합니다. 정산 커밋 직전에 해당 컨테이너만 SIGKILL로 종료한 뒤 같은 저장소·포트로 재시작합니다. 기존 컨테이너 이름이나 외부 DB 주소를 인자로 받지 않습니다. 현재 실행의 이름과 소유 라벨을 확인한 후에만 종료·재시작·삭제합니다.

일반 `databaseTest`는 이 테스트를 제외합니다. 별도 `databaseRestartTest`는 위 도구가 준비한 DB와 신호 디렉터리를 사용합니다. 같은 소스의 Gradle 검증과 동시에 실행하지 마세요.

완료 시 `dev/runtime/recovery/<실행 이름>/`에 다음이 남습니다.

- `gradle.log`: Java 검증 결과.
- `postgres.log`: DB 시작·강제 종료·복구 로그.
- `result.json`: 성공한 실행의 결과 요약.

임시 컨테이너와 익명 볼륨은 종료 시 삭제합니다. 로그는 Git에 올리지 않습니다. 실패하면 해당 실행의 로그를 확인하세요.

자세한 흐름과 잔고 설명: [문서 저장소의 DB 서버 복구 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/database-server-restart-guide.md).

## 새 DB에 백업 복원하기

```sh
python3 dev/recovery/backup_restore.py
```

원본·복원 대상 PostgreSQL 18.1을 각각 새 컨테이너와 새 볼륨으로 만듭니다. 기존 DB 주소·컨테이너·백업 파일을 입력받지 않습니다. 원본에 부분 체결과 예약 잔고를 만든 뒤 애플리케이션을 종료하고 `pg_dump -Fc`로 백업합니다. 원본 DB를 중지한 다음 새 대상 DB에 `pg_restore --single-transaction --exit-on-error --no-owner --no-privileges`로 복원합니다.

전체 업무·마이그레이션 테이블의 행 수·내용 해시와 시퀀스 값을 비교합니다. 파티션의 행은 부모 테이블을 통해 포함합니다. 새 JVM에서 같은 요청의 기존 결과, 주문장 재구성, 잔여 체결, 잔고·원장·Outbox를 검증합니다. 별도 `backupRestoreTest`를 seed·verify 단계로 두 번 실행하며 일반 DB 테스트에서는 제외합니다.

`dev/runtime/recovery/titan-backup-<무작위 값>/`에 다음을 보존합니다.

- `database.dump`: 합성 테스트 데이터의 실제 백업 파일.
- `source-manifest.json`, `restored-manifest.json`: 테이블별 행 수·SHA-256과 시퀀스 값.
- `seed.log`, `verify.log`, `*-test.xml`: 거래 준비·복원 후 검증 로그.
- `checkpoint.properties`: 원본 요청·주문·로그 UUID 및 엔진 epoch의 비교 값.
- `result.json`: 백업 파일 크기·해시·단계 시간·성공 결과.

각 컨테이너는 CPU 2개·메모리 512MiB로 제한하고 실행이 만든 소유 라벨을 확인한 뒤 제거합니다. 백업 파일과 로그는 로컬 무시 목록에 남으며 자동 업로드하지 않습니다. 일반 테스트와 동시에 실행하지 마세요.

이는 쓰기를 멈춘 작은 합성 DB의 논리 백업 실습입니다. 운영 DB의 지속 쓰기, WAL/PITR, 역할·권한 복원, 외부 지갑·인증 서비스의 복구, 암호화·외부 보관·보존 정책, 실제 RPO/RTO는 별도 범위입니다. 복원 대상에서 외부 알림을 발송하지 않습니다.

## 동일 스키마의 두 버전 배포·복귀 리허설

```sh
python3 dev/recovery/deployment_rehearsal.py
```

현재 HEAD와 고정 기준 커밋 `1181d53`을 별도 임시 경로에서 `bootJar --offline`으로 빌드합니다. JDK 25·Docker·기존 Gradle 의존성 캐시가 필요합니다. 운영 소스·빌드 설정의 미커밋 변경은 거절하며, 전체 migration 파일의 이름과 SHA-256이 같은 경우에만 진행합니다. 새 임시 PostgreSQL만 생성하고 외부 DB 주소는 받지 않습니다.

기존 백업 시험의 합성 부분 체결 데이터를 준비한 뒤 이전 → 현재 → 이전 버전으로 실행합니다. 보관한 JAR의 BOOT-INF/classes·lib를 풀어 쓰고 테스트 전용 Java 진입점 하나만 추가합니다. 거래는 내부 엔진 명령이며 HTTP는 readiness만 확인합니다. `java -jar` 실행·원격 인증·프록시 배포의 검증은 아닙니다.

`dev/runtime/recovery/titan-release-<실행 ID>/`에 두 JAR·SHA-256·커밋·migration 해시, 빌드 로그, 단계별 거래/상태 결과, `execution-record.txt`, `result.json`을 남깁니다. 프로세스는 순차 실행하며 Spring context를 닫은 뒤 다음 버전을 시작합니다. 실행이 만든 라벨을 확인한 컨테이너·볼륨만 삭제하고 결과 파일은 보관합니다. 같은 소스의 Gradle 검증과 동시에 실행하지 마세요.

기준 커밋은 HTTP 종료 phase 수정 전 버전입니다. 이전 버전 복귀는 해당 수정까지 되돌립니다. 이 기준은 리허설 사례이며 운영 롤백 권장 버전이 아닙니다. 자세한 범위는 [문서 저장소의 배포 리허설 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/deployment-rehearsal-guide.md)를 확인하세요.

## 배포 커밋의 migration 변경 분류

```sh
python3 dev/recovery/migration_review.py --base 1181d53 --target HEAD
python3 -m unittest discover -s dev/recovery -p test_migration_review.py
```

DB에 연결하지 않고 두 Git 커밋의 migration 이름·버전·내용 SHA-256을 비교합니다. 작업 디렉터리의 미커밋 변경은 포함하지 않습니다. 출력은 JSON이며 종료 코드는 SAME_FILES=0, APPENDED_REVIEW_REQUIRED=2, BLOCKED=3, 입력·Git 오류=4입니다. 0도 DB 호환성이나 배포 승인 결과는 아닙니다.

현재 저장소의 `V정수__이름.sql` 형식만 지원합니다. 기존 수정·삭제·이름 변경·과거 번호 삽입·중복 번호·빈 migration 집합·지원하지 않는 형식은 차단합니다. Repeatable이나 소수 버전은 Flyway 자체가 잘못된 것이 아니라 이 도구에서 지원하지 않는 것입니다. SQL 의미·실제 적용 이력·애플리케이션 호환성은 별도 검증합니다. [스키마 변경 배포 기준](https://github.com/kornpro/titan-exchange-docs/blob/main/development/schema-compatibility-guide.md)을 함께 확인하세요.

## 테스트 전용 확장 스키마에서 이전 앱 실행

```sh
python3 dev/recovery/deployment_rehearsal.py --expand-schema
```

기본 모드의 동일 migration 제한을 유지하면서, 이 명시적 모드에서만 새 버전의 임시 소스에 `fixtures/V21__rehearsal_order_note.sql`을 복사합니다. 두 원본 커밋의 migration은 같아야 하고 V21 이상이 이미 있으면 거절합니다. 운영 migration에는 추가하지 않습니다.

테스트 V21은 orders에 nullable rehearsal_note 컬럼 하나를 추가합니다. upgrade 단계 후 SQL로 합성 메모를 저장하고 이전 앱 복귀 후 기존 메모 3건 보존·추가 주문의 NULL 1건을 확인합니다. 메모 쓰기는 검증 도구의 SQL이며 새 앱 기능이 아닙니다. 새 JAR은 커밋 그대로가 아닌 테스트 migration 추가 빌드임을 result.json에 표시합니다.

기존 거래·readiness·재시도·잔고·원장 검증은 그대로 수행하며 Flyway 검증을 끄거나 이력을 고치지 않습니다. 이 nullable 컬럼 사례의 성공을 모든 스키마 변경의 호환성으로 해석하지 않습니다. [확장 스키마 리허설 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/expanded-schema-rehearsal-guide.md)를 참고하세요.

## 시작은 되지만 주문이 실패하는 부정 사례

```sh
python3 dev/recovery/deployment_rehearsal.py --incompatible-schema
```

이 모드는 --expand-schema와 함께 사용할 수 없습니다. 새 임시 JAR에만 테스트 V21 CHECK(original_quantity >= 0.4)를 넣습니다. 기존 합성 주문은 통과하지만 이전 앱의 0.2 주문이 실제 23514·rehearsal_min_quantity 오류로 실패해야 합니다. 준비 단계의 새 앱은 migration만 적용하고 추가 주문은 보내지 않습니다.

이전 앱의 readiness 200 → 주문 실패·엔진 FAILED → readiness 503, 8개 금융 테이블 전체 내용과 명령 순번 불변을 확인합니다. 예상한 거절이 확인되어야 결과가 PASS_EXPECTED_REJECTION이며 compatibility는 INCOMPATIBLE입니다. 종료 코드 0은 부정 시험 통과이지 배포 가능 판정이 아닙니다. 거래 도중 일반 오류·시간 초과·예상 밖 성공이면 실패합니다. [부정 사례 안내](https://github.com/kornpro/titan-exchange-docs/blob/main/development/incompatible-schema-guide.md)를 참고하세요.

## 세 사례를 한 번에 실행하기

```sh
python3 dev/recovery/deployment_suite.py
```

동일 스키마 → nullable 컬럼 추가 → 비호환 제약 순서로 실행합니다. 각 사례는 별도 임시 DB·JAR·증거 디렉터리를 사용하며 병렬 실행하지 않습니다. 어느 단계든 오류나 예상 밖 결과가 나오면 중단하고 나머지는 NOT_RUN으로 표시합니다.

`titan-suite-<ID>/summary.json`과 `summary.txt`에 시험 결과와 사례별 호환성, 하위 증거 경로를 기록합니다. checks_status=PASS는 세 시험이 의도대로 동작했다는 뜻이고 deployment_approval은 항상 NOT_ASSESSED입니다. 비호환 사례의 compatibility는 INCOMPATIBLE 그대로입니다. 종료 코드 0을 배포 허가로 사용하지 마세요.

판정 규칙·실패 중단은 `python3 -m unittest discover -s dev/recovery -p 'test_*.py'`로 확인하며 CI에도 연결되어 있습니다. 무거운 세 리허설 묶음은 이 명령으로 직접 실행하고 일반 CI에 자동 추가하지 않았습니다.

## 주문 상태 Snapshot·Journal 비교

`python3 dev/recovery/order_replay.py`는 임시 PostgreSQL에서 최초 기준점과 확정 주문 변경 기록을 재생합니다.
부분 체결·취소·중복 요청, 빈 변경의 커서 조회, 손상·누락·불일치, 저장 실패 롤백,
기존 두 큐의 거래·복구와 관리자 조회 권한을 검사합니다. 기존 개발 DB는 사용하지 않습니다.
JDK25 JAVA_HOME과 Docker가 필요하며 다른 Gradle 실행과 겹치지 마세요.
이는 DB 기준의 주문 상태 비교이며 전체 금융 상태 복구나 파일 Journal 검증은 아닙니다.

Snapshot 교체 검증에는 이전 기준점·Journal 보존, 새 주문과의 경합, 동일 요청 재조회, 교체 실패 롤백과 전용 쓰기 권한·CSRF 검사도 포함됩니다.
