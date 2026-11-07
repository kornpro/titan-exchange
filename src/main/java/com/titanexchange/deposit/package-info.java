/**
 * 모의 입금 관찰.
 *
 * <p>실습용 수신 기록에 입금 한 건을 넣으면 수집자가 이를 발견합니다. 고객이 HTTP로 “입금했습니다”라고 말하는 것만으로 잔고를 늘리지 않습니다.
 *
 * <p>읽는 순서: SimulatedDepositConfiguration → SimulatedDepositMapper → SimulatedDepositWorker.
 *
 * <p>입금 금액 반영 규칙은 trading.DepositProcessor를 공유합니다. 모의 자료를 읽는 부분은 이 패키지, 실제 regtest 노드를 읽는 부분은
 * bitcoin입니다.
 *
 * <p>장애 시: 결과가 불명확하면 처리 위치를 성급히 완료로 넘기지 않고 동일 관찰을 다시 확인합니다. 고객 입력과 외부 관찰 자료를 같은 신뢰 수준으로 취급하지 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/deposit.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.deposit;
