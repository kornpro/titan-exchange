#!/usr/bin/env python3
"""7단계 전체 실행: Rust 검증·빌드 → Java 계약 검증 → 별도 JVM 성능 비교."""
import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
env = os.environ.copy()
local = ROOT / "dev/runtime/rust"
if (local / "cargo/bin/cargo").exists():
    env["CARGO_HOME"] = str(local / "cargo")
    env["RUSTUP_HOME"] = str(local / "rustup")
    env["PATH"] = str(local / "cargo/bin") + os.pathsep + env.get("PATH", "")
if not shutil.which("cargo", path=env.get("PATH")):
    raise SystemExit("Rust 1.90.0을 먼저 설치하세요. dev/rust/README.md를 참고하세요.")
if not env.get("JAVA_HOME"):
    raise SystemExit("JAVA_HOME을 JDK 25 디렉터리로 설정하세요.")
gradle = "gradlew.bat" if os.name == "nt" else "./gradlew"
subprocess.run([gradle, "rustVerify", "--no-daemon"], cwd=ROOT, env=env, check=True)
subprocess.run([sys.executable, "dev/rust/compare.py"], cwd=ROOT, env=env, check=True)
