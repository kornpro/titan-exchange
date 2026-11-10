/**
 * OTP로 등록한 주소만 신규 코인 출금에 사용하도록 합니다. 읽는 순서: WithdrawalSecurityController → CustomerOtpService →
 * WithdrawalAddressService → Mapper. Totp는 숫자 계산, OtpSecretCipher는 DB 밖의 키를 이용한 비밀 보호를 담당합니다. OTP
 * 최초 OTP 등록은 인증 서버 ID 토큰의 auth_time으로 최근 로그인을 확인합니다. 소비를 먼저 확정하고 주소 변경/감사를 함께 저장합니다. 금융 관문은 기존 출금
 * 트랜잭션에 참여합니다. 주소 삭제는 이미 접수된 출금 취소가 아닙니다. 설명:
 * titan-exchange-docs/learning/modules/withdrawalsecurity.md
 */
package com.titanexchange.withdrawalsecurity;
