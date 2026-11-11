/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>출금 실행과 지갑 경계.
 *
 * <p>출금 승인이 끝난 뒤 지갑이 돈을 보냈지만 응답만 끊길 수 있습니다. 예약금을 즉시 돌려주면 이미 나간 돈을 고객이 다시 쓸 수 있어 위험합니다.
 *
 * <p>읽는 순서: WalletGateway → NetworkWallet → WithdrawalWorker → WithdrawalTransferMapper.
 *
 * <p>지갑 선택/외부 실행과 금융 규칙을 분리합니다. 예약·승인 규칙은 trading.WithdrawalProcessor, 지급 결과 반영은
 * WithdrawalTransferProcessor에 있습니다.
 *
 * <p>장애 시: RPC/HTTP 실패는 미지급 증거가 아닙니다. 담당권 만료 후 다음 작업자가 조회로 복구합니다. 지원하지 않는 네트워크를 자동으로 모의 지갑에 보내지
 * 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/withdrawal.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.withdrawal;
