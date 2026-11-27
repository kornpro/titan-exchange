/**
 * 고객 인증과 공통 통신 제한.
 *
 * <p>주문 요청에 토큰이 붙어 있어도 서명·발급자·대상이 틀리면 받으면 안 됩니다. 외부 통신 주소도 허용한 HTTPS 형식인지 확인해야 합니다.
 *
 * <p>ReferenceAudit는 외래 키 없이 남긴 관계 정의를 PK 커서로 점검합니다. 누락/실패를 관리자 화면과 UUID 로그로 알리며 금융 행을 자동 수정하지 않습니다.
 *
 * <p>읽는 순서: SecurityConfiguration → CustomerJwtConfiguration → JwksRequestLoggingInterceptor →
 * HttpsEndpoint.
 *
 * <p>HTTPS 주소 검사처럼 여러 모듈에서 같은 규칙인 부분은 공통화합니다. 관리자 OIDC, 고객 브라우저, 파트너 키의 정책은 각각 해당 모듈의
 * SecurityConfiguration에 있습니다.
 *
 * <p>장애 시: 공개키 조회가 실패해도 인증을 건너뛰지 않습니다. 대기 시간을 제한하고 장애를 관찰합니다. 주소 형식 검사가 외부 금융기관의 업무 신뢰나 모든 네트워크 보안을
 * 대신하지 않습니다.
 *
 * <p>업무 예시·클래스 역할·변경 위치는 별도 문서 저장소의 <a
 * href="https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/learning/modules/config.md">모듈
 * 설명서</a>를 참고하세요.
 */
package com.titanexchange.config;
