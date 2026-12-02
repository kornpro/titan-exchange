# job-store

JobStore는 거래소를 모르는 SQLite 작업 저장소입니다. enqueue→claim→succeed/fail 순서입니다. result와 SUCCEEDED는 같은 UPDATE로 확정합니다. list는 sequence 커서로 조회합니다. API가 파일 잠금을 가진 뒤에만 recover_interrupted를 호출해야 합니다. 여러 API의 임대/리더 선출은 제공하지 않습니다.

[전체 실행·실패·재사용 설명](../../README.md)
