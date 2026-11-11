/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>신규 금융 접수의 모의 심사는 compliance 패키지와 연결합니다. 기존 접수 건을 자동 동결하지 않습니다.
 *
 * <p>회사 API와 서명 콜백.
 *
 * <p>다른 회사가 자기 계정으로 주문하고 결과를 자기 서버에서 받고 싶습니다. 고객 개인의 로그인과 구분되는 회사 식별·API 키·권한이 필요합니다.
 *
 * <p>읽는 순서: PartnerApiFilter → PartnerSecurityConfiguration → PartnerController →
 * PartnerManagementService.
 *
 * <p>주문 접수는 고객 API와 OrderGateway를 공유합니다. 키 인증·회사별 제한·콜백 주소와 서명 계약은 파트너 업무입니다. 정산 권한은 기존 주문 키에 자동으로
 * 추가하지 않습니다.
 *
 * <p>장애 시: 콜백 응답 유실은 같은 이벤트 번호로 재시도합니다. 수신기는 번호를 영속 보관해 중복을 처리해야 합니다. 키 폐기·권한 변경은 업무 접근에 영향을 주며 키
 * 원문을 로그/DB에 그대로 보관하지 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/partner.md">모듈
 * 설명서</a>를 참고하세요.
 *
 * <p>PARTNER_RAMP 권한은 주문·정산 권한과 별개이며 자기 회사의 Ramp만 처리합니다.
 */
package com.titanexchange.partner;
