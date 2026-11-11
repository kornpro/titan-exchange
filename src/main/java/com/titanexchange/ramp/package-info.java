/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>돈과 코인을 고정 견적으로 교환하는 파트너 창구.
 *
 * <p>예: 돈 1,001을 받으면 가격 100과 수수료 1로 코인 10을 지급합니다. 수락 시 공급자 코인을 먼저 예약하고, 입금이 확정된 뒤 교환합니다. 일부만 입금되면
 * 교환하지 않고 원래 입금처로 환불합니다.
 *
 * <p>읽는 순서: RampController → RampService → trading.RampTask → trading.RampProcessor. RampWorker와
 * RampHttpGateway는 외부 연락을 맡고 결과를 엔진에 보고합니다. HTTP 대기 중 금융 트랜잭션을 유지하지 않습니다.
 *
 * <p>엔진 순서·원장·추적은 공통 기능을 사용합니다. 견적·환불·부분 지급 규칙은 Ramp 업무에 남깁니다. 응답 유실 시 같은 Ramp 번호와 단계로 조회하며, 누적
 * 지급액의 차이만 반영합니다. 불명확한 결과는 예약금을 유지합니다.
 *
 * <p>현재 외부 입금과 지급 모두 모의 기관입니다. 기존 Bitcoin regtest 지갑 또는 실제 은행 연결이 아닙니다. 클래스 역할·변경 위치·장애 예시는 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/ramp.md">모듈
 * 설명서</a>를 읽으세요.
 */
package com.titanexchange.ramp;
