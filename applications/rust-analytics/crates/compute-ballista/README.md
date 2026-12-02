# compute-ballista

거래소를 모르는 공통 모듈입니다. ComputeSession::connect → register_csv → query 순서로 사용합니다. SQL은 개발자가 관리하는 신뢰된 SQL만 전달합니다. query는 결과를 메모리에 모으므로 집계/제한된 결과만 반환해야 합니다. 원본 전체를 collect하지 마세요. 파일은 모든 executor에서 동일한 경로로 접근해야 합니다. 실패는 anyhow::Result로 호출자에게 전달하고 자동 재시도하지 않습니다. 최소 사용 예제는 examples/reuse.rs입니다.

[전체 실행·장애·재사용 설명](../../README.md)
