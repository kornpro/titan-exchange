# 고객 포털 예제로 배우는 API, 저장소, 파일 처리

## 작은 업무에서 시작하기

고객 포털에서 프로젝트를 등록하고, 작업 메모를 한 번에 올립니다. 첫 화면은 전체 페이지 수가 필요하고, 보고서 내보내기 작업은 뒤로 가는 버튼 없이 수천 건을 순서대로 읽습니다. 작업 사진은 업로드할 때 512px 이하 썸네일을 만듭니다.

## 용어와 호출 순서

- DTO는 API 입출력 모양입니다. 컨트롤러는 요청을 검증하고, `ApiResponse`로 동일한 응답 모양을 돌려줍니다. `GlobalExceptionHandler`는 업무·검증·MVC 오류를 HTTP 상태와 오류 코드로 변환합니다.
- JPA Repository는 엔티티 중심의 저장·조회에 쓸 수 있습니다. `ProjectController` → `ProjectRepository` → `Project` 순서입니다. `BaseTimeEntity`는 JPA 삽입·갱신 콜백에서 UTC 기준 `Instant`를 기록합니다. 네이티브 SQL·JPQL 벌크 갱신·MyBatis로 같은 테이블을 바꿀 경우 시간 열도 직접 갱신합니다.
- MyBatis Mapper는 SQL의 위치입니다. `WorkNoteController` → `WorkNoteDao` → `WorkNoteMapper` → `WorkNoteMapper.xml` 순서입니다. XML의 `#{...}`가 값을 바인딩합니다. 런타임 정렬이 필요하면 코드에서 정렬 후보를 허용 목록으로 제한한 후 각 SQL 절을 명시합니다.
- 세션은 로그인 상태를 서버에 보관하고 쿠키로 찾는 방식입니다. 브라우저는 쿠키와 CSRF 토큰을 보내고 Spring Security가 먼저 검사합니다. 토큰·헤더 인증을 추가할 때에는 경로를 한정한 상위 우선순위의 `SecurityFilterChain`을 별도로 등록하고, 실제 인증 제공자와 세션 정책을 지정합니다.

## 페이지 번호와 커서

**페이지 번호 실습.** `GET /api/projects?page=1&size=2`는 ID 오름차순으로 처음 두 건을 건너뛰고 최대 두 건을 반환합니다. 페이지 번호는 0부터 시작합니다. `PageRequestDto`는 최대 100건과 오프셋 범위를 검사하고, `PageResponseDto`는 `items`, `page`, `size`, `totalElements`, `totalPages`를 제공합니다.

```java
var request = new PageRequestDto(1, 20);
var page = repository.findAll(JpaPages.toPageable(request, Sort.by("id")));
return JpaPages.from(page);
```

MyBatis는 `dao.findPage(request)`가 도메인 매퍼의 `count`와 `findPage(offset, limit)`를 호출합니다. 검색 결과를 페이지로 만들려면 필터 객체를 받고 동일 조건을 공유하는 `countByFilter`·`findByFilter`를 도메인 매퍼에 둡니다. 페이지 일관성이 필요한 보고서는 DB의 읽기 격리 수준이나 스냅샷 범위를 직접 정합니다. 동시에 삽입·삭제가 일어나면 기본 격리 수준에서 두 조회의 시점이 달라질 수 있습니다.

**커서 실습.** `GET /api/projects/scroll?size=2`가 IDs 10·11·12를 읽으면 10·11을 반환하고 `nextCursor`는 11이 됩니다. 두 번째 요청의 `after=11`부터는 그보다 큰 ID를 조회합니다. `CursorRequestDto.fetchSize()`가 한 건을 더 요청하고, `CursorResponseDto.of`가 남은 페이지 여부를 판단합니다. `nextCursor`가 `null`이면 조회를 마칩니다. SQL에서 `WHERE id > ? ORDER BY id LIMIT ?`만으로 구현할 수 있으며 전체 건수 집계가 없습니다.

날짜로 정렬할 때는 고유 ID를 두 번째 정렬 열에 넣고 두 값을 함께 커서에 저장합니다. 예를 들어 PostgreSQL에서는 `WHERE (created_at, id) > (?, ?) ORDER BY created_at, id`와 같은 방향의 인덱스를 씁니다. 커서를 사용자·검색 조건 사이에서 재사용할 수 없도록 계약을 정하고, 조회할 때마다 서버에서 권한과 필터를 적용합니다. 연속 페이지 조회는 현재 데이터에 대한 순회입니다. 고정 보고서가 필요하면 시작 시점의 상한이나 스냅샷을 추가합니다.

## 도메인 DAO 복사하기

1. `CrudMapper<T, ID>`를 상속한 Mapper를 만들고 `@Mapper`를 붙입니다.
2. XML을 Mapper와 같은 클래스 경로에 두고 namespace를 Mapper의 전체 이름으로 설정합니다. `findById`, `findAll`, `count`, `insert`, `update`, `deleteById`, `findPage` SQL을 선언합니다.
3. 도메인 DAO에서 `AbstractMyBatisDao<T, ID>` 생성자에 Mapper를 넘깁니다. 단순 메서드는 상속하고, 업무 검색·집계는 해당 Mapper에 메서드와 SQL을 명시합니다.
4. 배치는 `WorkNoteDao.insertBatch`처럼 한 트랜잭션에서 청크별 다중 행 INSERT를 호출합니다. 같은 요청의 중복이 허용되지 않는 업무에는 고객 요청 키와 DB 유일 제약을 추가합니다. 청크 사이 실패는 롤백 테스트로 확인합니다.

## 업로드와 이미지 처리

`UploadController`가 세션을 거쳐 multipart를 받으면, `LocalUploadStore`가 UUID 이름으로 임시 파일을 쓴 뒤 저장합니다. 일반 파일은 그대로 저장합니다. 썸네일은 `ImageUtils`가 PNG/JPEG를 확인하고 1,200만 픽셀을 넘는지 먼저 검사한 뒤 비율을 유지하며 PNG로 변환합니다. 요청 11MB, 파일 10MB 제한은 `application.yml`을 사용합니다.

새 프로젝트에서는 저장 경로를 웹 루트 밖으로 정하고, 다운로드를 제공할 경우 소유권과 사용 권한을 확인합니다. 공개 파일은 허용 형식, 악성코드 검사, 용량·보관 정책을 정합니다. 여러 인스턴스가 공유해야 한다면 파일 키와 메타데이터를 DB에 보관하고 `S3Objects`로 연결합니다. 이미지 회전은 EXIF 정책이 필요한 경우 명시적으로 처리합니다.

## 공통 유틸리티에서 골라 쓰기

| 필요할 때 | 복사할 클래스 |
| --- | --- |
| JSON 파싱과 제네릭 역직렬화 | `JsonUtils` |
| 명시적인 시간대, 문자열 정리, 마스킹 | `DateTimeUtils`, `StringUtils`, `MaskingUtils` |
| 정수 변환, 소수점·통화의 반올림 | `NumberUtils`, `MoneyUtils` |
| 체크섬, HMAC, UUID와 랜덤 토큰 | `CryptoUtils`, `IdUtils` |
| 제한된 텍스트 파일 읽기, ZIP 풀기, 썸네일 | `FileUtils`, `ZipUtils`, `ImageUtils` |
| 배치 나누기, 중복 제거, 순서 있는 Map | `CollectionUtils`, `MapBuilder` |
| 패턴 검사, HTTP 밖의 입력 검증 | `RegexUtils`, `ValidationUtils` |
| 제한 재시도, 경과 시간 측정 | `RetryUtils`, `StopWatchUtils` |

각 클래스 상단에 의존성과 사용 예가 있습니다. Jackson 3와 Jakarta Validation은 대상 프로젝트의 버전을 맞추세요. 돈을 이동하거나 알림을 재발송하는 재시도에서는 같은 작업 키를 사용하고, 재시도 전에 이전 요청이 성공했는지 확인하는 계약을 둡니다. 비밀번호 저장은 BCrypt 사용 예를 참고하세요.

## 독립 검증

`./gradlew clean test :sample-app:bootJar`는 실제 PostgreSQL에서 API·SQL·트랜잭션을 검증합니다. 백엔드의 `docker compose up -d --wait postgres`로 띄운 DB를 사용하거나, 테스트 전용 `STARTER_TEST_DB_URL`, `STARTER_TEST_DB_USERNAME`, `STARTER_TEST_DB_PASSWORD`를 지정할 수 있습니다. 검증용 계정에는 스키마 생성 권한이 필요합니다. 테스트는 고유 스키마를 생성하고 끝나면 그 스키마를 제거합니다. `STARTER_TEST_REDIS_PORT`를 지정하면 실제 Redis TTL·조회·삭제도 확인합니다.

저장소를 연결하기 전에 공통 유틸리티와 연동 계약만 확인하려면 `./gradlew :common-core:test :integration-support:test`를 사용합니다.
