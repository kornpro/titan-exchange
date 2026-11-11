/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>신규 코인 출금은 withdrawalsecurity 모듈의 허용 주소 검사를 거칩니다.
 *
 * <p>고객 API와 페이징.
 *
 * <p>고객이 “100에 2개 사 주세요”라고 요청합니다. 이 모듈은 요청을 읽고 고객을 확인한 뒤 거래 담당자에게 전달합니다. 여기서 매칭하거나 잔고 SQL을 직접 실행하지
 * 않습니다.
 *
 * <p>읽는 순서: OrderController → OrderGateway → CustomerHistoryService → BalanceQueryService.
 *
 * <p>주문 접수는 OrderGateway를 공유합니다. 주문·체결·입출금 조회는 조건과 반환값이 달라 각 서비스/Mapper에 남깁니다. Spring Page가 자동으로
 * COUNT를 실행하는 구조가 아닙니다. SQL은 XML과 Mapper 애너테이션에 있습니다.
 *
 * <p>장애 시: 응답 대기 시간이 끝나도 주문이 취소된 것은 아닙니다. 같은 requestId로 결과를 확인합니다. 조회 범위·크기·소유자를 검사하며 다른 고객의 책갈피를
 * 권한 우회로 사용하지 못하게 합니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/api.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.api;
