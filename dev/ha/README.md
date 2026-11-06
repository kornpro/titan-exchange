# 로컬 담당·대기 엔진

앱 두 개가 같은 DB를 사용하고 한 개만 거래를 처리합니다. HAProxy는 준비된 앱에만 연결합니다.
앱은 JDK 25, 프록시는 Docker의 `haproxy:3.2-alpine`입니다.

- [쉬운 원리와 코드](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/performance-ha/engine-failover.md)
- [설치·IntelliJ 두 앱·시작·종료](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/environment/03-services.md#담당대기-엔진-실습)

자동 검증: 소스 루트에서 `python3 dev/recovery/order_replay.py`.
JDK 25와 실행 중인 Docker, `postgres:18.1`과 `haproxy:3.2-alpine` 이미지가 필요합니다.
격리 DB, 별도 JVM, 프록시를 만들고 종료 시 정리합니다. 결과는 `build/reports/tests/databaseTest/index.html`입니다.

수동 프록시는 앱을 18481/18482 HTTP로 켠 다음 시작합니다.

```sh
docker compose -p titan-ha-local -f dev/ha/compose.yml up -d
curl -i http://localhost:18480/v1/markets
docker compose -p titan-ha-local -f dev/ha/compose.yml down
```

앱 두 개 모두 TRADING_ENGINE_ENABLED=true, TRADING_HA_ENABLED=true여야 합니다.
기본 HA=false입니다. 별도 실습 DB·수수료 계정과 동일 인증 설정을 사용합니다.
기존 사용자 앱/DB를 자동으로 재설정하지 않습니다. DB 복구 정비 전에는 두 앱을 모두 종료합니다.
프록시는 18480/18483의 두 주소입니다. 하나의 URL 자동 전환은 별도 로드밸런서가 필요합니다.
인프라 장애 전환 실습은 [전체 안내](infrastructure/README.md)를 따릅니다. 운영 전체 고가용성 완료를 의미하지 않습니다.
