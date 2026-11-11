/**
 * 기술 공통 도구 적용 범위: titan-exchange-docs/learning/modules/common.md. 업무 규칙은 이 패키지에 남깁니다.
 *
 * <p>공개 시세와 Redis.
 *
 * <p>많은 사용자가 같은 시장 화면을 열면 같은 시세를 DB에서 반복해서 읽게 됩니다. 최근 조회 결과를 잠시 공유하면 DB 부담을 줄일 수 있습니다.
 *
 * <p>읽는 순서: MarketController → MarketQueryService → MarketSnapshotService → MarketSnapshotCache.
 *
 * <p>Redis 연결/직렬화/순번 비교와 “언제 DB를 읽을지” 정책을 나눴습니다. 고객 잔고·주문 가능 금액의 최종 판단에 이 캐시를 쓰지 않습니다.
 *
 * <p>장애 시: Redis가 고장 나면 DB 대체 조회를 제한합니다. 한도가 찼다고 무제한 대기열을 만들지 않습니다. 오래된 이벤트가 늦게 와도 더 최신 시세를 덮어쓰지
 * 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/market.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.market;
