/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>신규 금융 접수 전에 모의 신원·거래 승인을 확인합니다. 읽는 순서: ComplianceGate → ComplianceCases →
 * ComplianceReviewService → ComplianceMapper. 심사 생성은 별도 트랜잭션, 접수 승인은 금융 트랜잭션에 참여합니다. 이미 접수된 거래를 자동
 * 동결하거나 외부 규제기관 확인을 수행하지 않습니다. 설명: titan-exchange-docs/learning/modules/compliance.md
 */
package com.titanexchange.compliance;
