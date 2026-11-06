# 실제 앱을 연결한 6단계 통합 구성

제품 bootJar 두 개, 동기 복제 PostgreSQL, Redis+Sentinel, Kafka 3개,
HAProxy+Keepalived 두 개와 HTTPS JWT 공개키 서버를 하나의 격리 네트워크에 만듭니다.
모의 엔진으로 대체하지 않습니다. 실제 고객 주문 API에 서명된 JWT를 보내고 금융 원장을 대조합니다.

## 준비

JDK 25의 JAVA_HOME, Docker, Python 3, OpenSSL이 필요합니다. 기존 개발 환경은 그대로 둡니다.
Docker 메모리는 8GiB 이상과 기존 실행 서비스의 여유가 필요합니다. 데이터는 합성 자금입니다.

```sh
./gradlew bootJar
docker pull mirror.gcr.io/library/eclipse-temurin:25-jre
docker build -t titan-ha-router:local dev/ha/cluster/router
```

PostgreSQL/Redis/Kafka/HAProxy 이미지는 [기존 인프라 안내](../infrastructure/README.md)의 버전을 사용합니다.
Keepalived 설치는 위 이미지 빌드 안에서만 실행합니다. Mac 호스트의 네트워크 설정을 바꾸지 않습니다.
가상 IP는 Docker 내부 네트워크에서만 이동합니다. 컨테이너 두 개에만 NET_ADMIN 권한을 추가합니다.

## 전체 장애 검증

```sh
python3 dev/ha/cluster/verify.py
```

1. 제품 Flyway와 기존 개발용 개시 원장으로 실제 DB를 준비합니다.
2. PostgreSQL 동기 복제, Redis Sentinel, Kafka를 연결한 제품 앱 두 개를 켭니다.
3. JWT 인증 주문을 하나의 VIP 주소로 보내고 Kafka 수신을 확인합니다.
4. VIP를 가진 프록시 종료 후 **같은 주소**로 재요청하여 같은 명령 ID인지 확인합니다.
5. 담당 앱 종료 후 대기 앱의 후속 체결을 확인합니다.
6. Redis 주 노드를 종료하고 실행 중인 앱이 새 주 노드에 캐시를 기록하는지 확인합니다.
7. Kafka 두 브로커를 중단하고 DB Outbox가 보존되는지 확인한 뒤, 복귀 후 실제 수신을 확인합니다.
8. 이전 주 DB를 통신 분리·차단하고 대기 DB를 승격합니다. 새 동기 복제본을 준비합니다.
9. 앱을 재시작하지 않고 JDBC 재접속·엔진 복구·동일 요청·후속 체결·Kafka 전달을 확인합니다.
10. 최종 명령·체결·원장·잔고·복제본을 대조합니다.

실행 결과는 `dev/runtime/ha-infrastructure/integrated.json`에 저장합니다.
실패하면 각 컨테이너의 마지막 로그도 같은 폴더에 남깁니다. 만든 컨테이너와 네트워크만 정리합니다.
JWT 개인키와 임시 인증서는 실행별 `dev/runtime/titan-ha-integrated-.../auth`에만 저장하며 Git에 넣지 않습니다.

## 직접 켜 두고 보기

```sh
python3 dev/ha/cluster/manage.py up
```

끝에 출력되는 `cluster.json` 경로를 아래 명령에 넣습니다.

```sh
python3 dev/ha/cluster/manage.py status /출력된/cluster.json
python3 dev/ha/cluster/manage.py markets /출력된/cluster.json
python3 dev/ha/cluster/manage.py order /출력된/cluster.json --request-id my-buy-1 --side BUY
python3 dev/ha/cluster/manage.py order /출력된/cluster.json --request-id my-sell-1 --side SELL
python3 dev/ha/cluster/manage.py down /출력된/cluster.json
```

재요청할 때 요청 ID를 바꾸지 않습니다. `order`는 실제 인증 API를 호출합니다.
가상 IP는 Docker 내부에서만 접근하므로 Mac 브라우저에 그대로 넣지 않습니다.
위 명령은 내부 클라이언트에서 그 주소에 연결합니다. 운영에서는 같은 원리를 실제 라우팅되는 네트워크에 배치합니다.
`down`은 실행 ID와 모든 컨테이너의 소유 표시를 검사한 뒤 그 실행만 정리합니다.
다른 실행의 컨테이너를 수동으로 섞거나 이름을 바꾸지 않습니다.

## 범위

이 구성은 개발용 내부망입니다. DB는 격리망의 trust 인증, Kafka/주문 진입점은 내부 평문 연결입니다.
JWT 공개키는 HTTPS 인증서를 실제 검증합니다. 운영용 TLS·서비스 계정·비밀값은 별도 적용합니다.
별도 물리 서버가 제공되지 않았으므로 한 호스트 전체의 전원 장애·독립 장애 영역 검증은 수행할 수 없습니다.
그 제약과 앱/인프라 통합 구현 완료는 구분해서 기록합니다.

프록시 간 상태 알림은 Docker 내부의 명시적 상대 IP로 직접 전송합니다(VRRP unicast).
장애 전 VIP 소유자가 정확히 한 대인지 확인하여 두 대가 동시에 주소를 갖는 상태를 성공으로 처리하지 않습니다.

실습 인증서는 2일간 유효합니다. 만료 후에는 종료하고 새로 시작합니다.
이 격리 구성의 앱 로그는 컨테이너 로그이며, 기존 로컬 Filebeat 수집 경로에 자동 등록하지 않습니다.
장애 검증 실패 시 마지막 로그를 runtime에 보관합니다.
