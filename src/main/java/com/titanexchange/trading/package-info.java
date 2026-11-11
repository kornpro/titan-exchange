/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>신규 코인 출금은 withdrawalsecurity 모듈의 허용 주소 검사를 거칩니다.
 *
 * <p>신규 금융 접수의 모의 심사는 compliance 패키지와 연결합니다. 기존 접수 건을 자동 동결하지 않습니다.
 *
 * <p>거래 엔진·잔고·원장.
 *
 * <p>매수자가 100짜리 자산 2개를 주문하면 먼저 필요한 돈을 예약합니다. 실제 체결이 생기면 매수·매도 잔고와 수수료, 거래 결과를 함께 기록합니다. 한쪽만 저장되면 안
 * 됩니다.
 *
 * <p>읽는 순서: TradingEngine → OrderTransactionService → LedgerWriter → TradingRequest.
 *
 * <p>큐·소유권·순번·금액 기록은 공통입니다. 주문 매칭, 입금 조건, 출금 상태, 파트너 정산 정책은 업무별 Processor에 둡니다. 이 패키지의 클래스가 많다고 모든
 * 업무를 한 유틸로 합치지 않습니다.
 *
 * <p>장애 시: 같은 요청 번호의 재전송은 기존 결과로 처리하며 다른 내용이면 충돌입니다. 금융 저장 실패와 확정 여부가 불명확한 상황에서는 메모리만 계속 진행하지 않습니다.
 * 재시작 때 DB 상태와 예약금 일치를 확인합니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/trading.md">모듈
 * 설명서</a>를 참고하세요.
 *
 * <p>RampTask와 RampProcessor는 고정 견적 교환·환불·지급을 기존 엔진 순서와 원장으로 처리합니다.
 */
package com.titanexchange.trading;
