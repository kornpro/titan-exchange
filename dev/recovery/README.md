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
