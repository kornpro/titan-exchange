# 7단계: Java와 Rust를 같은 계산으로 비교하기

손님이 10,001 최소 단위를 거래하고 수수료가 1bp이면 1 최소 단위를 받습니다.
1bp는 1/10,000입니다. 남는 소수 최소 단위는 버립니다.
이 비교 모듈은 실제 계정의 돈을 변경하지 않습니다.

## 준비

- JDK 25와 JAVA_HOME, Python 3, Rust 1.90.0(Cargo 포함), 해당 OS의 네이티브 링커.
- macOS: Xcode Command Line Tools. Linux: C 링커/빌드 도구.
- Windows: Rust MSVC 도구체인과 Visual Studio C++ Build Tools.
- Rust 설치: https://www.rust-lang.org/tools/install
- 버전은 native/fee-kernel/rust-toolchain.toml로 고정합니다. 외부 Cargo 의존성은 없습니다.
- 기본 앱 실행과 ./gradlew build에는 Rust가 필요하지 않습니다.

이번 환경은 시스템 PATH를 바꾸지 않고 dev/runtime/rust/cargo, dev/runtime/rust/rustup에
설치했습니다. run.py가 이 경로가 있으면 사용하며, 없으면 PATH의 Cargo를 사용합니다.
새 환경에서는 공식 rustup 설치 후 rustup toolchain install 1.90.0 --profile minimal로 준비하세요.

## 한 번에 실행

소스 루트에서 실행합니다.

~~~sh
python3 dev/rust/run.py
~~~

Rust 단위 검증 → 최적화 라이브러리 빌드 → Java FFM 계약 검증 → G1/ZGC별 새 JVM 3개 비교입니다.
결과는 build/reports/rust-comparison/summary.json과 JVM별 CSV로 남습니다.
진행 중인 JVM과 평소 서비스의 부하에 영향을 받으므로 조용한 환경에서 비교하세요.

분리해서 실행하려면 Cargo가 PATH에 있는 상태에서:

~~~sh
./gradlew rustVerify
python3 dev/rust/compare.py
~~~

compare.py는 앞에서 만든 클래스와 라이브러리를 사용합니다. Windows의 Gradle 명령은 gradlew.bat입니다.
run.py는 OS에 따라 Gradle 실행 파일을 선택합니다.

## 계약과 오류

입력: 같은 자산의 정수 최소 단위 배열(0~4096개), 요율 0~10000bp.
금액은 0~Long.MAX_VALUE이고 환급·음수 수수료는 포함하지 않습니다.
출력: 각 원소에 대해 floor(amount × rate / 10000). 배치 합계를 먼저 반올림하지 않습니다.

| Rust 상태 | 뜻 |
|---|---|
| 0 | 성공 |
| -1 | 개수 범위 오류 |
| -2 | 요율 범위 오류 |
| -3 | null·정렬·주소 범위 오류 |
| -4 | 음수 금액 |
| -5 | 입력과 출력 메모리 겹침 |
| -6 | 경계 안에서 잡힌 unwind panic |

Java는 길이·금액·요율을 먼저 확인하고 두 네이티브 버퍼를 직접 소유합니다.
Rust는 입력을 모두 확인한 뒤 계산합니다. 업무 오류에서는 출력이 바뀌지 않습니다.
Java는 Rust 성공 이후에만 Java 결과 배열에 복사합니다.
panic 발생 시 네이티브 출력은 사용하지 않습니다. catch_unwind가 잘못된 주소나 abort까지 복구하는 것은 아닙니다.

## 메모리의 주인

RustFees 생성 스레드가 Arena와 두 버퍼, 라이브러리 수명을 소유합니다.
배열은 최대 4096개이고 네이티브 데이터 버퍼는 최대 65,536바이트입니다.
호출 간에 재사용하고 try 블록이 끝나면 닫습니다. 닫힌 뒤 호출·다른 스레드 사용을 거절합니다.
Rust는 전달받은 주소를 보관하지 않고 Java 메모리를 해제하지 않습니다.
원시 C 호출자는 유효한 할당 크기·독점 접근 계약을 지켜야 합니다. 포인터 숫자만으로 모든 안전성을 검사할 수 없습니다.

## 읽는 순서

1. JavaFees.reference: BigInteger로 명확한 기준 결과.
2. JavaFees.optimized: 몫과 나머지로 곱셈 넘침과 객체 할당을 피하는 계산.
3. native/fee-kernel/src/lib.rs: Rust i128 중간값 계산, C ABI, 오류 경계.
4. RustFees: Java 25 FFM의 라이브러리 연결·버퍼 복사·수명.
5. FeeVerification: 경곗값·무작위·오류·스레드 소유권 확인.
6. FeeComparison: 계산 구간 진단. compare.py: 새 JVM과 결과 집계.

Java 코드는 src/rustLab/java/com/titanexchange/rustlab에 있습니다.
Spring Bean이나 제품 bootJar에 포함하지 않습니다. 실제 금융 엔진의 수수료 정책을 교체하는 기능이 아닙니다.

## 측정 해석

Java BigInteger, Java long, Rust+FFM(검증·복사 포함)을 1/32/1024건으로 비교합니다.
계산 없는 FFM echo도 따로 측정합니다. 각 사례 0.5초 워밍업 + 1초 측정, GC별 새 JVM 3개, heap 256MiB입니다.
CPU 시간, 호출 수, 시간, Java 스레드 할당, GC 횟수/시간, 종료 시점 heap, 네이티브 데이터 버퍼를 기록합니다.
GC 시간은 수집기 통계이며 개별 STW pause와 동일하지 않습니다.
백분위는 16회 호출의 평균을 매 64블록마다 표본화한 값입니다. 주문 한 건의 p99가 아닙니다.
JVM 시작·라이브러리 로드·Arena 초기 할당과 HTTP·JSON·DB·큐 대기는 측정 밖입니다.
할당 0은 해당 스레드의 측정 구간 결과이며 앱 전체·네이티브 전체 할당 0을 뜻하지 않습니다.

## 플랫폼

Mac Apple Silicon에서 실제 빌드·검증·측정합니다. Linux/Windows는 절차를 제공하지만 실측 완료로 표시하지 않습니다.
OS·CPU가 바뀌면 그 환경에서 다시 Cargo 빌드합니다. dylib/so/dll을 서로 복사해 사용하지 않습니다.
macOS는 libtitan_fee_kernel.dylib, Linux는 libtitan_fee_kernel.so, Windows는 titan_fee_kernel.dll입니다.
FFM은 C ABI를 사용하며 JNI용 C 중간 코드를 따로 작성하지 않습니다.
