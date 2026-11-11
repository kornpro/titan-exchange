/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>파트너 T+0 정산.
 *
 * <p>회사 잔고 1,000에서 외부로 100을 보내고 수수료 1을 낸다고 합시다. 먼저 101을 예약합니다. 40만 지급되면 61을 계속 묶어 두고, 나머지를 거절하면 61을
 * 돌려줍니다.
 *
 * <p>읽는 순서: SettlementController → SettlementService → SettlementMapper → SettlementWorker.
 *
 * <p>금액 변경은 trading.SettlementProcessor, 명령은 trading.SettlementTask에 있습니다. 기존 엔진·원장·추적을 공유하고 정산의
 * 마감·수수료·부분 지급 규칙은 따로 유지합니다. 범용 송금 유틸의 성공/실패 두 값으로 줄이지 않습니다.
 *
 * <p>장애 시: 응답이 끊기면 새 번호로 지급하지 않고 같은 번호를 조회합니다. 불명확/불일치는 예약금을 유지하고 REVIEW에서 사람이 확인합니다. 한 번이라도 시도한
 * 지급은 단순 취소로 풀지 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/settlement.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.settlement;
