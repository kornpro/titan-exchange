# analytics-api

실행 파일입니다. main은 환경변수를 읽고 HTTP 서버를 시작합니다. report는 이름 확인 → 실행 슬롯 확보 → summarize → JSON 반환 순서입니다. 공통/업무 모듈은 HTTP에 의존하지 않습니다. DATA_ROOT와 BALLISTA_ENDPOINT가 필수이며 설정 누락 시 시작하지 않습니다. 요청별 UUID 로그와 120초 응답 제한이 있습니다. 영구 작업 대장이나 취소 API는 없습니다.

[전체 실행·장애·재사용 설명](../../README.md)
