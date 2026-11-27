#!/usr/bin/env python3
"""새 Bitcoin regtest 노드와 새 DB에서 확인 횟수·원장·재처리·체인 재구성을 검증합니다."""
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET
from bitcoin_regtest import BIN

ROOT = Path(__file__).resolve().parents[1]


def run(args):
    return subprocess.run(args, check=True, text=True, capture_output=True, timeout=90).stdout.strip()


def main(test_names=None):
    test_names = test_names or ["BitcoinAddressDatabaseTest", "BitcoinDepositDatabaseTest", "DepositDatabaseTest"]
    token = uuid.uuid4().hex
    name = 'titan-bitcoin-deposit-' + token
    output = ROOT / 'dev/runtime' / name
    data = output / 'node'
    data.mkdir(parents=True, mode=0o700)
    docker = shutil.which('docker') or '/usr/local/bin/docker'
    created = False
    node = None
    with socket.socket() as port_socket:
        port_socket.bind(('127.0.0.1', 0))
        port = port_socket.getsockname()[1]
    cli = [str(BIN / 'bitcoin-cli'), '-regtest', '-datadir=' + str(data), '-rpcport=' + str(port)]
    try:
        with (output / 'node.log').open('w') as log:
            node = subprocess.Popen([str(BIN / 'bitcoind'), '-regtest', '-datadir=' + str(data),
                '-server', '-rpcport=' + str(port), '-rpcbind=127.0.0.1', '-rpcallowip=127.0.0.1',
                '-listen=0', '-connect=0', '-dnsseed=0', '-discover=0', '-fallbackfee=0.0002'], stdout=log, stderr=subprocess.STDOUT)
        for _ in range(30):
            try:
                if json.loads(run(cli + ['getblockchaininfo']))['chain'] != 'regtest':
                    raise RuntimeError('regtest expected')
                break
            except subprocess.CalledProcessError: time.sleep(1)
        else: raise RuntimeError('test node startup failed')
        run(cli + ['createwallet', 'titan-test'])
        run([docker, 'run', '-d', '--name', name, '--label', 'titan.bitcoin-test=' + token,
             '-p', '127.0.0.1::5432', '-e', 'POSTGRES_USER=titan', '-e', 'POSTGRES_DB=titan_test',
             '-e', 'POSTGRES_PASSWORD=isolated-bitcoin-test', 'postgres:18.1'])
        created = True
        db_port = run([docker, 'port', name, '5432/tcp']).rsplit(':', 1)[1]
        for _ in range(45):
            try:
                run([docker, 'exec', name, 'pg_isready', '-U', 'titan', '-d', 'titan_test']); break
            except subprocess.CalledProcessError: time.sleep(1)
        else: raise RuntimeError('test database startup failed')
        env = os.environ.copy()
        env.update(TEST_DB_URL=f'jdbc:postgresql://127.0.0.1:{db_port}/titan_test', TEST_DB_USER='titan',
            TEST_DB_PASSWORD='isolated-bitcoin-test', TEST_BITCOIN_CLI=str(BIN / 'bitcoin-cli'),
            TEST_BITCOIN_DEPOSIT_DIR=str(data), TEST_BITCOIN_DEPOSIT_PORT=str(port),
            TEST_BITCOIN_DEPOSIT_URL=f'http://127.0.0.1:{port}/wallet/titan-test',
            TEST_BITCOIN_COOKIE=str(data / 'regtest/.cookie'),
            TEST_BITCOIN_ADDRESS_URL=f'http://127.0.0.1:{port}/wallet/titan-test',
            TEST_BITCOIN_ADDRESS_OUTPUT=str(output / 'address.txt'))
        with (output / 'gradle.log').open('w') as log:
            subprocess.run([str(ROOT / 'gradlew'), 'databaseTest'] +
                [arg for test in test_names for arg in ['--tests', '*' + test]] + ['--offline'], cwd=ROOT, env=env,
                stdout=log, stderr=subprocess.STDOUT, check=True, timeout=180)
        reports = [ET.parse(ROOT / ('build/test-results/databaseTest/TEST-com.titanexchange.trading.' + test + '.xml')).getroot()
                   for test in test_names]
        if any(int(r.get(k, '0')) for r in reports for k in ['failures','errors','skipped']):
            raise RuntimeError('test failure or skipped test')
        (output / 'result.json').write_text(json.dumps({'status':'PASS', 'tests':sum(int(r.get('tests')) for r in reports),
            'test_classes':test_names}, indent=2)+'\n')
        print('실제 regtest 검증: PASS (' + ', '.join(test_names) + ')')
        print('검증 기록: ' + str(output / 'result.json'))
    finally:
        if node is not None:
            node.terminate()
            try: node.wait(timeout=20)
            except subprocess.TimeoutExpired: node.kill(); node.wait()
        if created:
            owner = run([docker,'inspect','--format','{{index .Config.Labels "titan.bitcoin-test"}}',name])
            if owner != token: raise RuntimeError('test container ownership mismatch')
            run([docker,'rm','-f','-v',name])


if __name__ == '__main__': main()
