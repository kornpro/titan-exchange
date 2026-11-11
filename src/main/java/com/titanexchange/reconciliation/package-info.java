/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>주문·잔고·입출금 대사.
 *
 * <p>화면 잔고가 900인데 원장을 처음부터 더하면 899라면 누군가 확인해야 합니다. 이 모듈은 차이를 찾고 기록합니다. 발견 즉시 임의로 1을 넣어 맞추지 않습니다.
 *
 * <p>읽는 순서: OrderCheckService → BalanceCheckService → TransferCheckService → BalanceBatchService.
 *
 * <p>같은 시점을 읽는 패턴과 페이지 순회는 공유 개념입니다. 주문 수수료 계산, 잔고 합계, 입출금 상태는 서로 달라 업무별 검사기를 둡니다. 파트너 T+0 대사는
 * settlement에도 있습니다.
 *
 * <p>장애 시: 잔고 행이 없는 것과 금액이 0인 정상 잔고를 구분합니다. 점검 자체의 실패를 일치로 표시하지 않습니다. 오래 걸리는 전체 대상을 한 번에 메모리에 쌓지
 * 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/reconciliation.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.reconciliation;
