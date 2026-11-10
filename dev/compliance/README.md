# 모의 심사 검증

JDK 25와 Docker가 필요합니다. 저장소 루트에서 `python3 dev/compliance/verify.py`를 실행합니다. 전용 PostgreSQL 18.1 컨테이너를 만들고 종료 시 해당 컨테이너만 지웁니다. 기존 개발 DB를 변경하지 않습니다.

신원 미확인 → 보류 → 자료 준비 → 다른 관리자 승인 → 원래 금융 요청 재전송을 확인합니다. 출금·정산·Ramp 승인, 변경 요청·만료 거절, 감사 실패 시 롤백, 관리자 화면 권한과 CSRF도 확인합니다. 실제 개인정보·사업자 키는 필요 없습니다. 실제 규제기관/트래블룰 연동 검증이 아닙니다.

설명: 문서 저장소 development/performance-ha/vasp-security.md 및 learning/modules/compliance.md.
