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
