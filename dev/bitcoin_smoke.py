#!/usr/bin/env python3
"""실제 regtest RPC + 새 PostgreSQL에서 주소 발급·복구·온체인 수신을 검증합니다."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET
from decimal import Decimal
from bitcoin_regtest import cli, DATA

ROOT = Path(__file__).resolve().parents[1]


def run(args):
    return subprocess.run(args, check=True, text=True, capture_output=True, timeout=90).stdout.strip()


def main():
    docker = shutil.which('docker') or '/usr/local/bin/docker'
    token = uuid.uuid4().hex
    name = 'titan-bitcoin-' + token
    output = ROOT / 'dev/runtime' / name
    output.mkdir(parents=True)
    created = False
    try:
        run([docker, 'run', '-d', '--name', name, '--label', 'titan.bitcoin-test=' + token,
             '-p', '127.0.0.1::5432', '-e', 'POSTGRES_USER=titan', '-e', 'POSTGRES_DB=titan_test',
             '-e', 'POSTGRES_PASSWORD=isolated-bitcoin-test', 'postgres:18.1'])
        created = True
        port = run([docker, 'port', name, '5432/tcp']).rsplit(':', 1)[1]
        for _ in range(45):
            try:
                run([docker, 'exec', name, 'pg_isready', '-U', 'titan', '-d', 'titan_test'])
                break
            except subprocess.CalledProcessError:
                time.sleep(1)
        else: raise RuntimeError('전용 DB 시작 실패')
        env = os.environ.copy()
        env.update(TEST_DB_URL=f'jdbc:postgresql://127.0.0.1:{port}/titan_test',
                   TEST_DB_USER='titan', TEST_DB_PASSWORD='isolated-bitcoin-test',
                   TEST_BITCOIN_COOKIE=str(DATA / 'regtest/.cookie'),
                   TEST_BITCOIN_ADDRESS_OUTPUT=str(output / 'address.txt'))
        with (output / 'gradle.log').open('w') as log:
            subprocess.run([str(ROOT / 'gradlew'), 'databaseTest', '--tests',
                            '*BitcoinAddressDatabaseTest', '--offline'], cwd=ROOT, env=env,
                           stdout=log, stderr=subprocess.STDOUT, check=True, timeout=180)
        report = ET.parse(ROOT / 'build/test-results/databaseTest/TEST-com.titanexchange.trading.BitcoinAddressDatabaseTest.xml').getroot()
        if report.get('tests') != '1' or any(int(report.get(k, '0')) for k in ('skipped','errors','failures')):
            raise RuntimeError('주소 발급 통합 테스트가 실행되지 않았거나 실패했습니다.')
        address = (output / 'address.txt').read_text()
        def wallet(*args): return cli('-rpcwallet=titan-regtest', *args)
        miner = wallet('getnewaddress', 'regtest-smoke-miner', 'bech32')
        cli('generatetoaddress', '101', miner)
        before = Decimal(wallet('getreceivedbyaddress', address, '1'))
        txid = wallet('sendtoaddress', address, '0.125')
        cli('generatetoaddress', '1', miner)
        after = Decimal(wallet('getreceivedbyaddress', address, '1'))
        if after - before != Decimal('0.125'):
            raise RuntimeError('실제 regtest 수신량 불일치')
        result = {'status':'PASS', 'addressReuseAndRollback':'PASS', 'concurrentIssuance':'PASS',
                  'customerIsolation':'PASS', 'regtestTransaction':txid,
                  'receivedDelta':'0.125', 'exchangeBalanceCredit':'NOT_TESTED_BY_THIS_CHECK'}
        (output / 'result.json').write_text(json.dumps(result, indent=2) + '\n')
        print('실제 regtest 주소 발급·DB 롤백 복구·동시 요청·0.125 RBTC 온체인 수신: PASS')
        print('검증 기록: ' + str(output / 'result.json'))
    finally:
        if created:
            owner = run([docker, 'inspect', '--format', '{{index .Config.Labels "titan.bitcoin-test"}}', name])
            if owner != token: raise RuntimeError('소유권이 다른 컨테이너는 삭제하지 않습니다.')
            run([docker, 'rm', '-f', '-v', name])


if __name__ == '__main__':
    main()
