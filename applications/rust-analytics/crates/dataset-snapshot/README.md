# dataset-snapshot

capture는 닫힌 입력 파일을 1MiB씩 복사해 manifest와 해시를 기록한 뒤 rename으로 공개합니다. verify는 재시도 전 사본을 검사합니다. 원본이 쓰이는 도중의 트랜잭션 스냅샷은 아니며 입력은 불변이어야 합니다. 크기/개수/디스크 한도를 지켜야 합니다.

[전체 실행·실패·재사용 설명](../../README.md)
