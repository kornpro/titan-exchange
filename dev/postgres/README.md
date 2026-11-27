# 외래 키 없는 업무 DB와 로컬 조회 튜닝

주문은 존재하는 계정·시장·규칙을 읽어 처리하고 원장은 명령·실행 주체·계정·자산을 확인한 후 기록합니다.
참조하는 테이블의 물리 삭제와 참조 식별자 변경은 앱 계정에서 막습니다. 삭제 대신 상태 변경을 사용합니다.
DB 관리자가 직접 잘못된 SQL을 실행하는 경우까지 저장 시점에 막는 외래 키를 다시 만든 것은 아닙니다.
별도 점검기가 147개 관계를 PK 커서로 나눠 읽어 누락을 보고합니다. 문제가 있으면 자동으로 돈이나 행을 수정하지 않습니다.

## 시작

기존처럼 `./dev/env.sh up --profile full`입니다. 최초 시작 시 Flyway V46이 관계 정의를 보존하고 외래 키를 제거합니다.
과거 migration 파일의 REFERENCES는 이미 배포된 이력이므로 수정하지 않습니다. 최종 카탈로그의 외래 키가0인지 검사합니다.
PK/UNIQUE/CHECK는 유지합니다. 테스트는 외래 키 CASCADE 대신 명시한 자료 범위를 정리합니다.

`dev/compose.yml`의 PostgreSQL은2GiB/CPU2개, 공유 버퍼512MiB, work_mem8MiB, 연결60개로 제한합니다.
`settings.conf`는 로컬 컨테이너와 동일 자원에서의 비교 측정이 공유합니다.
자동 VACUUM/ANALYZE 기준, 체크포인트와 WAL 압축, pg_stat_statements와 I/O 관측도 적용합니다.
fsync/synchronous_commit/full_page_writes는 켭니다. 정합성을 희생해 측정 숫자를 올리지 않습니다.
`effective_cache_size`는 실행 계획 가정이며 실제 메모리 예약이 아닙니다. work_mem은 연산별이므로 동시 복잡한 쿼리를 무제한 허용하지 않습니다.

## 앱 권한

개발 시작 도구가 migration/seed에는 기존 관리 계정을 쓰고, 실제 앱에는 titan_local_app을 사용합니다.
비밀번호는 dev/runtime/postgres-app.json에600권한으로 보존하며 Git에 넣지 않습니다.
앱은 schema 변경/관계정의 수정/참조 대상 삭제/참조 식별자 변경/하위 파티션 직접 쓰기 권한이 없습니다.
INSERT/UPDATE는 부모 테이블을 통합니다. 운영 분리 역할은 db/operations/grant_application_access.sql을 따릅니다.
새 운영 테이블에는 기본 SELECT만 부여하며 migration 뒤 명시적 권한 적용을 다시 실행합니다.
보관/분리/복원은 관리 권한으로 별도 점검 후 수행합니다.

## 점검 상태

관리자 `/admin/capacity` 또는 `/admin/capacity/references`에서 각 관계의 상태와 마지막 완료 시각을 확인합니다.
PENDING 미점검, SCANNING 순회 중, OK 마지막 전체 순회 정상, BROKEN 누락, ERROR 점검 실패입니다.
ERROR를 정상으로 숨기지 않으며 커서를 진행하지 않아 같은 페이지를 재시도합니다. 여러 앱은 상태 행 잠금을 나누어 처리합니다.
로그 UUID로 REFERENCE_AUDIT_BROKEN/FAILED/UNAVAILABLE를 검색할 수 있습니다.
기본5초마다 한 관계1000행을 점검합니다. REFERENCE_AUDIT_PAGE_SIZE(1~5000), REFERENCE_AUDIT_DELAY_MS로 조절합니다.
지연 점검이므로 모든 임의 SQL의 부정합을 커밋 전에 거절하는 장치는 아닙니다. 새로 들어온 과거 키는 다음 순회에서 확인합니다.
소요 시간은 관계 수·행 수·간격에 따라 달라지므로 완료 시각 없이 OK 문구만 보고 최신 전체 보장을 주장하면 안 됩니다.

## 유지관리와 관측

`bash dev/postgres/maintain.sh`는6종 파티션 부모의 ANALYZE와 상위 SQL의 queryid/시간/읽기 통계를 확인합니다.
SQL 본문과 바인드 값은 이 보고서에 포함하지 않습니다. 느린 SQL 서버 로그에는 SQL 문장이 있으므로 접근을 제한합니다.
대량 적재 뒤 수행하고 운영 유지관리 스케줄에 등록합니다. 이번 도구가 운영 cron을 임의 설치하지는 않습니다.
일반 VACUUM 자동 기능은 켜져 있으며 VACUUM FULL을 매일 실행하지 않습니다.

## 재현 비교

다른 부하 검사를 멈춘 뒤 각각 실행합니다. 동일 PostgreSQL18.1, CPU2개/2GiB, 동일 데이터와 실제 Mapper를 비교합니다.

python3 dev/performance/trades.py --rows 1000000 --samples 5
python3 dev/performance/trades.py --rows 1000000 --samples 5 --tuned

주문/감사/알림 도구에도 --tuned를 사용할 수 있습니다. 결과는 dev/runtime/performance/<실행명>/report.json입니다.
워밍업된 단일 SQL의 읽기 성능이며 HTTP 동시 거래, 콜드 캐시, 실제 운영5년 물량의 성능 보장이 아닙니다.
측정이 느려지면 그 결과도 그대로 기록하고 무조건 개선이라고 부르지 않습니다.
