# Titan Exchange

읽기 쉬운 Java 기반 현물 거래 시스템의 소스 저장소입니다. 상세 업무·설계 문서는 별도의 [titan-exchange-docs](https://github.com/kornpro/titan-exchange-docs) 저장소에서 관리합니다.

## 현재 구현 상태

- PostgreSQL 스키마 초안: 26개 테이블, 185개 컬럼.
- 월별 파티션 생성, 커서 검색 예시, 스키마 제약 테스트.
- Java 애플리케이션과 Gradle 빌드, MyBatis Mapper, 어드민은 아직 구현하지 않았습니다.
- PostgreSQL 16.14에서 스키마 검증 완료. 목표 PostgreSQL 18 및 성능 검증은 미완료입니다.

## 파일

| 경로 | 역할 |
|---|---|
| `src/main/resources/db/migration/V1__initial_schema.sql` | 생성 SQL과 한국어 컬럼 설명 |
| `db/operations/create_partitions.sql` | UTC 월별 파티션 생성 |
| `db/operations/read_queries.sql` | MyBatis용 검색·작업 확보 SQL 예시 |
| `db/tests/schema_checks.sql` | 독립 테스트 DB의 제약 검증 |

## 스키마 실행

빈 전용 개발 DB에서 PGHOST/PGPORT/PGUSER/PGDATABASE를 환경에 맞게 설정한 뒤 실행합니다. 운영 DB에 테스트를 실행하지 않습니다.

```sh
psql -v ON_ERROR_STOP=1 -f src/main/resources/db/migration/V1__initial_schema.sql
psql -v ON_ERROR_STOP=1 -v start_month=2026-10-01 -v month_count=4 -f db/operations/create_partitions.sql
psql -v ON_ERROR_STOP=1 -f db/tests/schema_checks.sql
```

read_queries.sql의 `:변수`는 설명용이며 실제 Mapper에서는 `#{변수}`로 바인딩합니다. 테스트 데이터는 ROLLBACK합니다. 파티션 운영 기간은 실제 환경에 맞춰 조정합니다.

## 개발 원칙

검증 → 계산 → 저장 → 주문장 반영 순서를 명시합니다. MyBatis XML, TransactionTemplate, RestClient, 작업별 UUID/MDC를 사용합니다. 의존성 버전과 운영 구성은 구현 시 검증합니다. 비밀값과 기존 프로젝트의 사적 자료는 커밋하지 않습니다.
