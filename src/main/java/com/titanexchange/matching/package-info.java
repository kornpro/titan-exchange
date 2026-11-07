/**
 * 순수 Java 매칭 계산.
 *
 * <p>먼저 들어온 매도 주문이 100에 2개 있고, 새 매수 주문이 100에 1개 들어오면 1개를 체결할 수 있습니다. 이 모듈은 그 계산 결과를 만듭니다.
 *
 * <p>읽는 순서: MatchingEngine → IndexedOrderBook → OrderBookView → LimitOrder.
 *
 * <p>금액 단위 검사는 보조 코드로 모으고 체결 규칙은 MatchingEngine에 남깁니다. Kafka는 주문장 계산기가 아니며 이 계산 코드에 의존하지 않습니다.
 *
 * <p>장애 시: 자기 체결 방지 시 앞서 다른 상대와 체결한 부분은 유지하고 신규 주문의 남은 부분을 취소합니다. 계산 예외를 성공 거래로 저장하지 않습니다. 계산 결과만
 * 보고 고객에게 지급 완료라고 하지 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/matching.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.matching;
