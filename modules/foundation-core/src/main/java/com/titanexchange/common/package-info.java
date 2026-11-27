/**
 * JSON·Redis·Kafka·HTTP·작업자·재시도·오류·조회 결과의 기술 공통 처리입니다. 업무 서비스 → 필요한 공통 클래스 → 기존 라이브러리 순서로 읽습니다. 기존
 * logging 패키지가 UUID/MDC/비동기 실행을 소유하고 TraceHeaders가 HTTP 전달을 공유합니다. 금액/권한/순서/DB 커밋/송금 재시도 판단은 업무 코드에
 * 남습니다. foundation-core/json/http/redis/kafka/workers 라이브러리로 선택해서 사용하며
 * 최소 실행 예제는 examples/reuse에 있습니다. 설명과 적용표: titan-exchange-docs/learning/modules/common.md
 */
package com.titanexchange.common;
