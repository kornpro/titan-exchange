#!/usr/bin/env python3
"""두 큐를 같은 조건의 새 JVM에서 교대로 실행합니다. 로컬 서비스는 건드리지 않습니다."""
import argparse
import csv
import datetime
import hashlib
import json
import platform
from pathlib import Path
import statistics
import subprocess

ROOT = Path(__file__).resolve().parents[2]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--seconds', type=int, default=5)
    parser.add_argument('--warmup', type=int, default=2)
    parser.add_argument('--trials', type=int, default=3)
    args = parser.parse_args()
    if not (1 <= args.seconds <= 30 and 1 <= args.warmup <= 30 and 1 <= args.trials <= 10):
        parser.error('seconds/warmup: 1..30, trials: 1..10')
    directory = ROOT / 'build/reports/queue-comparison' / datetime.datetime.now(datetime.timezone.utc).strftime('%Y%m%dT%H%M%S%fZ')
    directory.mkdir(parents=True)
    metadata = {'platform': platform.platform(), 'seconds': args.seconds,
                'warmup': args.warmup, 'trials': args.trials,
                'capacity': 1024, 'rates': [2000, 20000], 'heap': '512MiB', 'gc': 'G1',
                'scope': 'one producer, one consumer; no DB, HTTP, matching, MDC or tickets'}
    metadata['sourceSha256'] = {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
                                for path in [ROOT / 'src/test/java/com/titanexchange/trading/QueueComparison.java',
                                             *sorted((ROOT / 'src/main/java/com/titanexchange/trading').glob('*CommandQueue.java'))]}
    (directory / 'environment.json').write_text(json.dumps(metadata, indent=2))
    for rate in metadata['rates']:
        for trial in range(1, args.trials + 1):
            types = ['array', 'disruptor'] if trial % 2 else ['disruptor', 'array']
            for kind in types:
                label = f'{kind}-{rate}-{trial}'
                print(f'Running {label}', flush=True)
                with (directory / f'{label}.log').open('w') as log:
                    subprocess.run([str(ROOT / 'gradlew'), 'queueComparison', '--console=plain',
                                    f'-PqueueType={kind}', f'-PqueueRate={rate}',
                                    f'-PqueueSeconds={args.seconds}', f'-PqueueWarmup={args.warmup}',
                                    f'-PqueueTrial={trial}', f'-PqueueReportDirectory={directory}'],
                                   cwd=ROOT, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=120)
    fields = ['queue', 'targetPerSecond', 'acceptedPerSecond', 'skipped', 'rejected',
              'p50Micros', 'p99Micros', 'maxMicros', 'processCpuCorePercent',
              'allocationBytesPerAttempt', 'gcCount', 'gcMillis']
    rows = []
    for rate in metadata['rates']:
        for kind in ['array', 'disruptor']:
            results = [json.loads(p.read_text())['result'] for p in sorted(directory.glob(f'{kind}-{rate}-*.json'))]
            row = {'queue': kind, 'targetPerSecond': rate}
            for field in fields[2:]:
                row[field] = statistics.median(result[field] for result in results)
            rows.append(row)
    with (directory / 'median.csv').open('w', newline='') as output:
        writer = csv.DictWriter(output, fields)
        writer.writeheader()
        writer.writerows(rows)
    print(f'REPORT_DIRECTORY={directory}', flush=True)


if __name__ == '__main__':
    main()
