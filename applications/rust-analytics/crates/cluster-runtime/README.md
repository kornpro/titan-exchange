# cluster-runtime

Ballista의 scheduler/executor 라이브러리를 실행하는 작은 부트스트랩입니다. src/bin/scheduler.rs, executor.rs를 읽습니다. CLI 옵션은 upstream Config가 파싱합니다. 자체 분산 알고리즘을 복제하지 않습니다. 새 저장소 연결은 클라이언트·scheduler·executor가 같은 설정을 가져야 하므로 이 파일 하나만 바꾸지 않습니다.

[전체 실행·장애·재사용 설명](../../README.md)
