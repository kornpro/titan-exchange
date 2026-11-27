# 대용량 이력 저장과 조회

일반 시작 명령 `./dev/env.sh up --profile full`에 포함됩니다. DB만 선택하려면
`./dev/env.sh up --with data`를 사용합니다. 터미널을 닫아도 실행은 유지됩니다.
종료는 `./dev/env.sh stop --profile full`입니다. 볼륨은 삭제하지 않습니다.

- 원본: 금융 거래를 확정하는 기존 PostgreSQL, 55439.
- 복제본: 주문·체결 조회 보조 PostgreSQL, 55440. WAL 위치를 확인해 늦으면 원본 조회.
- 샤드 0/1: 고객별 체결 이력 복사본, 55441/55442. 잔고는 저장하지 않음.
- 오래된 월: 원본과 다른 Docker 볼륨의 tablespace로 이동. 부모 테이블에 연결을 유지.
- 유지 관리: 한 시간마다 부모 통계/BRIN 요약, 기존 완료 기록 최대 1만 건 정리.
  가장 최근 12개월을 제외한 월은 하루 최대 한 달씩 백업·복원 검증 후 이동.
  금융 체결·원장 자료 자체를 자동 삭제하지 않습니다.

```sh
python3 dev/data/control.py status
python3 dev/data/maintenance.py
python3 dev/data/control.py rebuild
python3 dev/data/control.py replica-rebuild
python3 dev/data/archive.py archive --month 2026-10
python3 dev/data/archive.py restore --directory dev/runtime/data/archives/2026-10/실제폴더
python3 dev/data/archive.py warm --month 2026-10
```

`rebuild`는 원본 체결을 다시 읽어 샤드 전달을 예약합니다. 다시 전달하는 동안 원본 조회로
돌아갑니다. `replica-rebuild`는 복제본을 중지하고 기존 파일을 `.saved-시각` 이름으로
보존한 다음 원본에서 다시 복사합니다. WAL 보관 한도 2GB를 넘어 복제가 끊긴 경우 사용합니다.
새 복사본과 기존 보존본을 함께 저장할 디스크 여유를 먼저 확보하세요. 자동 삭제는 없습니다.
샤드 URL 순서·개수를 임의로 바꾸지 마세요. DB의 topology/번호 검사가 잘못된 연결을 거부합니다.
현재 실행 도구는 2개 샤드를 준비하며 온라인 재분배를 제공하지 않습니다.

`archive`는 6종 이력의 한 달을 동일 스냅샷으로 백업합니다. 별도 PostgreSQL에 복원하고
PK 순서의 전체 행 해시를 비교한 뒤 테이블과 인덱스를 옮깁니다. 완료된 UTC 월만 가능합니다.
`restore`는 원본을 덮어쓰지 않고 독립 컨테이너를 남깁니다. 출력된 이름으로 검토합니다.
`warm`은 연결된 파티션을 원래 tablespace로 되돌립니다. 이동 중 짧은 잠금이 필요하며
3초 안에 잠금을 얻지 못하거나 문장 60초 제한을 넘으면 실패합니다. 유지보수 시간에 재시도합니다.
복제본은 별도 cold 볼륨에 같은 tablespace 변경을 적용합니다.
백업 파일은 로컬 runtime에 있으므로 운영에서는 별도 호스트/스토리지에 복사·접근 통제해야 합니다.

검사:
```sh
python3 dev/data/verify.py
python3 dev/data/benchmark.py
./dev/env.sh verify --profile full
```
첫 두 명령은 전용 임시 DB만 사용합니다. 결과는 `dev/runtime/data-tests`와
`dev/runtime/data-benchmark`에 보존합니다. 같은 Mac의 컨테이너 분리는 독립 서버 HA가 아닙니다.
읽기 DB로 장애가 전파되지 않아도 원본 DB 자체가 고장 나면 금융 처리는 별도 HA 절차를 따릅니다.

자세한 교육: `titan-exchange-docs/learning/modules/history.md`,
`learning/database-large-data.txt`. 운영 성능 보장은 실제 목표 물량을 측정한 뒤 판단합니다.

`data`를 끄면 이력 전달 작업자도 멈춰 대기표가 쌓이고 원본에서 조회합니다. 장기 중단 시 대기표와 디스크 크기를 확인하세요. 복제 슬롯 WAL 한도는 체크포인트에 따라 적용되므로 디스크 사용량의 정확한 절대 상한은 아닙니다.
