"""공통 라이브러리를 발행하고 저장소 밖의 소비자 예제를 실행합니다."""
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from environment import ROOT, java_environment


def main():
    output = ROOT / 'dev/runtime/full-audit/reuse'
    output.mkdir(parents=True, exist_ok=True)
    env = java_environment()
    commands = [
        [sys.executable, str(ROOT / 'dev/check_module_boundaries.py')],
        [str(ROOT / 'gradlew'), '-p', str(ROOT), 'test', 'publishAllPublicationsToReuseRepository', '--console=plain'],
    ]
    with tempfile.TemporaryDirectory(prefix='titan-library-consumer-') as folder:
        consumer = Path(folder) / 'consumer'
        shutil.copytree(ROOT / 'examples/reuse', consumer,
                        ignore=shutil.ignore_patterns('build', '.gradle'))
        commands.append([str(ROOT / 'gradlew'), '-p', str(consumer), 'check',
                         '-PlibraryRepository=' + str(ROOT / 'build/reuse-repository'),
                         '--console=plain'])
        results = []
        for number, command in enumerate(commands, 1):
            with (output / f'{number}.log').open('w') as log:
                result = subprocess.run(command, cwd=consumer, env=env,
                                        stdout=log, stderr=subprocess.STDOUT)
            results.append({'step': number, 'exit': result.returncode})
            (output / 'result.json').write_text(json.dumps(results, indent=2) + '\n')
            if result.returncode:
                raise SystemExit(f'실패: {output / f"{number}.log"}')
    print(f'PASS: 라이브러리 경계·단위 검사·외부 소비자 9개. 결과: {output}')


if __name__ == '__main__':
    main()
