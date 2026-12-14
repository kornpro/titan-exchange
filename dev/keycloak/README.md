# 고객·관리자 로그인 테마

고객은 `titan-customer`, 운영자는 `titan-admin` 테마를 사용합니다.
계정 입력 화면의 제목·버튼·색상과 계정 변경 안내를 구분합니다.
Keycloak `keycloak` 테마를 상속하며 비밀번호 검증과 로그인 폼은 직접 구현하지 않습니다.

새 환경: `dev/prepare.py`가 클라이언트의 `attributes.login_theme`를 설정하고
`dev/compose.yml`이 `themes` 디렉터리를 인증 서버에 읽기 전용으로 연결합니다.

기존 환경: 프로젝트 루트에서 아래 명령을 한 번 실행합니다.

```sh
./dev/services.sh up -d --wait keycloak
python3 dev/customer_web_setup.py --login-theme-only
```

인증 서버를 잠시 멈추므로 로그인 중인 사용자는 다시 시작해야 합니다.
기존 계정과 권한은 유지합니다. 설정용 임시 관리자는 작업 후 제거합니다.
테마의 메시지/CSS 수정 후 캐시가 남으면 `./dev/services.sh restart keycloak`로 반영합니다.

문구: 각 `login/messages/messages_en.properties`, `messages_ko.properties`.
로컬 기본 언어가 영어여도 한글 안내가 나오도록 두 파일을 함께 유지합니다.
색상·여백·계정 변경 링크: 각 `login/resources/css/titan.css`.
고객/관리자 계정으로의 동시 로그인 세션을 분리하는 기능은 아닙니다.

검사: `python3 dev/login_navigation_smoke.py`.
운영 인증 서버에는 별도 배포·클라이언트 테마 설정이 필요합니다.
기준: [Keycloak 공식 테마 안내](https://www.keycloak.org/ui-customization/themes).
