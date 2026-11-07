# 프로젝트 작업 원칙

- 코드의 가독성과 유지보수를 우선한다. 업무 흐름을 따라 읽을 수 있도록 명확하게 작성한다.
- 변경한 기능의 설명과 교육자료를 별도 `titan-exchange-docs` 저장소에 함께 갱신한다.
- 사용자의 지속적인 요청: 개발 완료 후 필요한 검증을 마치고 소스와 문서 변경을 각각 커밋해 Git 원격 저장소에 반영한다. 불필요하게 재승인을 묻지 않는다.
- 비밀값·개인키·로컬 실행 데이터는 커밋하지 않는다. 다른 사람의 변경을 덮어쓰거나 강제 푸시하지 않는다.
- 구현 범위와 실제 검증 범위를 구분한다. 모의 환경·regtest를 운영 자산 연동 완료로 표현하지 않는다.

## 초저지연·고가용성 개발

- 소스와 문서 모두 `codex/low-latency-ha`에서 진행한다. 사용자 변경 지시 전에는 main에 합치거나 main으로 푸시하지 않는다.
- 기준 문서는 `titan-exchange-docs/development/performance-ha/README.md`이다. 작업 시작 시 `progress.md`에서 현재 단계를 확인한다.
- 기능 개발마다 같은 폴더의 `plan.md`, `architecture.md`를 현재 구조에 맞게 검토·갱신하고, `progress.md`의 구현/검증 상태 및 `learning/low-latency-ha.txt` 교육자료를 함께 갱신한다.
- `development/performance-ha/change-template.md`의 설명 순서를 따른다. 초보자가 읽을 수 있도록 업무 예시 → 용어 → 실제 동작 → 코드 순서로 설명한다.
- 계획·구현·실제 검증을 구분한다. 성능 개선이나 고가용성 달성을 측정 없이 완료로 표시하지 않는다. 금융 정확성과 사람이 읽을 수 있는 코드를 우선한다.

- 공고 범위는 `titan-exchange-docs/development/performance-ha/requirements-map.md`를 따른다. 대규모 시스템 설계는 필수 범위에 포함하고 운영 경험 평가는 제외한다. 나머지 기술·업무는 개발·비교 실습·교육으로 추적한다. Rust 연동 비교 실습은 필수이며 기본 엔진 적용은 측정 후 결정한다. B2B·T+0·Ramp는 우선 모의 금융 연결로 구현한다.

- 대규모 시스템 설계의 구체 범위는 `titan-exchange-docs/development/performance-ha/scale-design.md`를 따른다. 용량·상태 소유권·분할·과부하·데이터 증가·증설과 장애 영역을 개발 단계에 포함하고 설계/실습/기본 적용 상태를 구분한다.

- 모듈 설명은 문서 저장소 `learning/modules/README.md`의 공통 형식을 따른다. 업무 예시·호출 순서·클래스 역할·공통/업무 경계·장애 처리·변경 위치를 설명하고, 소스 `package-info.java`와 모듈 교육 텍스트를 함께 갱신한다. 새 클래스/패키지는 모듈 범위 목록도 갱신한다.
