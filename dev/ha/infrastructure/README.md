# 6단계 인프라 장애 실습

JDK 25, Python 3, 실행 중인 Docker가 필요합니다. 소스 루트에서 실행합니다.

```sh
python3 dev/ha/infrastructure/verify.py
```

기존 개발 DB/앱/지갑은 수정하지 않습니다. 매번 고유한 이름과 내부 네트워크를 만들고,
실행에서 만든 컨테이너만 제거합니다. 결과는 `dev/runtime/ha-infrastructure`에 남습니다.
시험 DB만 trust 인증을 사용하며 호스트 포트를 열지 않습니다. 운영에 그대로 복사하지 않습니다.

필요한 이미지를 먼저 준비합니다.

```sh
docker pull postgres:18.1
docker pull public.ecr.aws/docker/library/redis:8.2.3
docker pull mirror.gcr.io/apache/kafka:4.1.1
docker pull haproxy:3.2-alpine
```

Docker Hub 로그인 오류가 있으면 HAProxy는 기존 `dev/ha/README.md`가 연결하는 환경 안내의 공개 미러를 사용할 수 있습니다.
Mac은 필요한 경우 `DOCKER_HOST=unix:///Users/사용자이름/.docker/run/docker.sock`을 설정합니다.
`JAVA_HOME`은 IntelliJ Gradle JVM과 동일한 JDK 25 디렉터리입니다.

| 선택 실행 | 무엇을 확인하나요? |
|---|---|
| `--section postgres` | 동기 적용 대기, 옛 주 DB 네트워크 분리·차단, 승격, 새 복제본 이후 재개 |
| `--section redis` | 주 Redis 종료, Sentinel 선출, 새 주소에 쓰기 |
| `--section kafka` | 트랜잭션 확정/수신, 브로커 손실, 합의·복제 부족 거절, 복구 후 재개 |
| `--section exchange` | 실제 앱 JVM 인수, 두 프록시, 100개 주문 재요청, 공유 잔고 예약, 빌드 |

예: `python3 dev/ha/infrastructure/verify.py --section postgres`.
PostgreSQL·Redis·Kafka는 순차 실행합니다. 최대 메모리 구성은 Kafka 약 2.25GiB이며 Docker 자체·기존 서비스 여유가 추가로 필요합니다.
강제 종료로 정리가 안 됐다면 출력된 `titan-ha-종류-실행번호`를 확인해서 해당 실행만 정리합니다.
전체 Docker prune이나 기존 컨테이너 일괄 삭제를 사용하지 않습니다.

이 도구는 구성→장애→검증→정리를 수행하는 실습입니다. 종료 후 계속 켜져 있는 운영 클러스터 설치기가 아닙니다.
앱의 선택형 연결 구성은 `src/main/resources/application-ha-infrastructure.yml`에 있습니다.

[아주 쉬운 전체 설명·코드 순서·운영 전 조건](https://github.com/kornpro/titan-exchange-docs/blob/codex/low-latency-ha/development/performance-ha/stage6-completion.md)
