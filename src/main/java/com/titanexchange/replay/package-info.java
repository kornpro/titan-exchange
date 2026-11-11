/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>기록 재생·스냅샷·복구.
 *
 * <p>어제 잔고 사진이 1,000이고 이후 기록이 -100, +50이면 현재 기대 잔고는 950입니다. 재생은 이렇게 사진 뒤의 기록을 순서대로 적용하여 현재 상태를 다시
 * 확인하는 일입니다.
 *
 * <p>읽는 순서: MatchingReplayService → BalanceDecisionService → OrderReplayService →
 * FinancialStateReader.
 *
 * <p>해시·파일 형식 같은 보조와 주문/금융별 재생 규칙을 나눕니다. 원장 자체를 임의로 수정해 검사에 통과시키지 않습니다. 모든 상태를 되감는 만능 rollback 기능이
 * 아닙니다.
 *
 * <p>장애 시: 순번 누락·해시 불일치·원장 합계 오류면 중단합니다. 금융 복구는 엔진이 실행 중이면 거절합니다. 파트너 정산 상태가 다르면 잔고만 맞춰 복구하지 않습니다.
 * 파일 확정 전 DB 보관 완료로 표시하지 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/replay.md">모듈
 * 설명서</a>를 참고하세요.
 *
 * <p>Ramp의 예약금·단계·누적 지급도 금융 재생 상태에 포함합니다. 이전 기록의 없는 Ramp 배열은 빈 목록입니다.
 */
package com.titanexchange.replay;
