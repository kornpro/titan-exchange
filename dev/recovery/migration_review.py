#!/usr/bin/env python3
"""두 Git 커밋의 migration 파일만 비교합니다. DB 호환성을 자동 승인하지 않습니다."""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DIRECTORY = "src/main/resources/db/migration/"
VERSION = re.compile(r"V([1-9][0-9]*)__[^/]+\.sql\Z")


def git(repo, *args):
    return subprocess.run(["git", "-C", str(repo), *args], check=True,
                          capture_output=True, timeout=30).stdout


def snapshot(repo, reference):
    commit = git(repo, "rev-parse", "--verify", "--end-of-options",
                 reference + "^{commit}").decode().strip()
    entries = git(repo, "ls-tree", "-rz", commit, "--", DIRECTORY)
    files = {}
    invalid = []
    versions = set()
    for entry in entries.split(b"\0"):
        if not entry:
            continue
        metadata, raw_path = entry.split(b"\t", 1)
        mode, kind, object_id = metadata.decode().split()
        name = raw_path.decode()[len(DIRECTORY):]
        match = VERSION.fullmatch(name)
        if kind != "blob" or mode not in ("100644", "100755") or not match:
            invalid.append(name)
            continue
        version = int(match.group(1))
        if version in versions:
            invalid.append(name)
        versions.add(version)
        content = git(repo, "cat-file", "blob", object_id)
        files[name] = {"version": version, "sha256": hashlib.sha256(content).hexdigest()}
    return {"commit": commit, "files": files, "invalid": sorted(invalid)}


def compare(base, target):
    old, new = base["files"], target["files"]
    added = sorted(set(new) - set(old))
    removed = sorted(set(old) - set(new))
    modified = sorted(name for name in set(old) & set(new)
                      if old[name]["sha256"] != new[name]["sha256"])
    highest = max((item["version"] for item in old.values()), default=0)
    non_append = [name for name in added if new[name]["version"] <= highest]
    blocked = (not old or not new or base["invalid"] or target["invalid"]
               or removed or modified or non_append)
    if blocked:
        status, exit_code = "BLOCKED", 3
    elif added:
        status, exit_code = "APPENDED_REVIEW_REQUIRED", 2
    else:
        status, exit_code = "SAME_FILES", 0
    return {"status": status, "exit_code": exit_code,
            "compatibility": "NOT_ASSESSED",
            "base_commit": base["commit"], "target_commit": target["commit"],
            "added": added, "removed": removed, "modified": modified,
            "non_append": non_append,
            "invalid_base": base["invalid"], "invalid_target": target["invalid"],
            "base_files": old, "target_files": new}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", required=True, help="기존 배포 커밋 또는 ref")
    parser.add_argument("--target", default="HEAD", help="새 배포 커밋 또는 ref; 기본 HEAD")
    args = parser.parse_args()
    try:
        report = compare(snapshot(ROOT, args.base), snapshot(ROOT, args.target))
    except (subprocess.SubprocessError, ValueError, OSError) as error:
        # Git 오류 원문이나 환경 접속 정보를 출력하지 않습니다.
        print(json.dumps({"status": "ERROR", "error_type": type(error).__name__}))
        return 4
    print(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True))
    return report["exit_code"]


if __name__ == "__main__":
    raise SystemExit(main())
