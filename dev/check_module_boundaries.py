"""라이브러리가 거래소 업무 코드에 의존하지 않는지 소스·Gradle 선언을 확인합니다."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parent.parent
errors = []
for module in sorted((ROOT / "modules").iterdir()):
    if not module.is_dir() or not (module / "build.gradle").exists():
        continue
    foundation = module.name.startswith("foundation-")
    for source in (module / "src/main/java").rglob("*.java"):
        for name in re.findall(r"com\.titanexchange\.([a-zA-Z_]+)", source.read_text()):
            if not foundation or name not in {"common", "logging"}:
                errors.append(f"{source.relative_to(ROOT)}: 거래소 의존 {name}")
        if module.name != "titan-analytics" and re.search(
                r"import\s+com\.titan\.analytics\.titan\.", source.read_text()):
            errors.append(f"{source.relative_to(ROOT)}: 거래소 분석 변환기 의존")
    dependencies = re.findall(r"project\(['\"]:([^'\"]+)['\"]\)",
                              (module / "build.gradle").read_text())
    if foundation and any(not name.startswith("foundation-") for name in dependencies):
        errors.append(f"{module.name}: 기술 공통 밖의 프로젝트 의존 {dependencies}")
    if module.name != "titan-analytics" and "titan-analytics" in dependencies:
        errors.append(f"{module.name}: 거래소 분석 변환기는 일반 예제/라이브러리에 필요하지 않습니다.")
if errors:
    raise SystemExit("\n".join(errors))
print("PASS: 기술 라이브러리의 거래소 업무 의존성 검사")
