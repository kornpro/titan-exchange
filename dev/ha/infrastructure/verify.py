#!/usr/bin/env python3
"""6단계 격리 실습을 순서대로 실행합니다. 기존 개발 컨테이너는 수정하지 않습니다."""
import argparse
import subprocess
import postgres
import redis_sentinel
import kafka_cluster
from lab import OUTPUT, ROOT


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--section', choices=('all','postgres','redis','kafka','exchange'), default='all')
    args = parser.parse_args()
    checks = {'postgres': postgres.verify, 'redis': redis_sentinel.verify, 'kafka': kafka_cluster.verify}
    for section, check in checks.items():
        if args.section in ('all', section):
            print('Starting '+section, flush=True)
            check()
    if args.section in ('all', 'exchange'):
        OUTPUT.mkdir(parents=True, exist_ok=True)
        with (OUTPUT/'exchange.log').open('w') as log:
            subprocess.run(['python3', str(ROOT/'dev/recovery/order_replay.py')], cwd=ROOT,
                           stdout=log, stderr=subprocess.STDOUT, check=True, timeout=660)
        with (OUTPUT/'build.log').open('w') as log:
            subprocess.run([str(ROOT/'gradlew'),'test','bootJar','--console=plain'], cwd=ROOT,
                           stdout=log, stderr=subprocess.STDOUT, check=True, timeout=300)
        print('Exchange and build passed', flush=True)


if __name__ == '__main__':
    main()
